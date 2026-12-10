#define _GNU_SOURCE

#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <jni.h>
#include <link.h>
#include <netinet/in.h>
#include <pthread.h>
#include <stdint.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <unistd.h>

#include "ghostwire.h"

/* В libc с Android 6. На более старых прошивках символа нет, указатель остаётся нулевым. */
int android_setsocknetwork(uint64_t network, int fd) __attribute__((weak));

#define LOG_TAG "GhostWire"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

typedef struct GwProxy GwProxy;

typedef GwProxy *(*create_fn)(const char *);
typedef void (*free_fn)(GwProxy *);
typedef int (*start_fn)(GwProxy *);
typedef void (*stop_fn)(GwProxy *);
typedef int (*state_fn)(const GwProxy *);
typedef void (*stats_fn)(const GwProxy *, GhostWireProxyStats *);

static void *g_lib;
static create_fn g_create;
static free_fn g_free;
static start_fn g_start;
static stop_fn g_stop;
static state_fn g_state;
static stats_fn g_stats;
static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static uint64_t g_net_handle;
static int g_hooked;
static int g_patched_slots;
static unsigned g_outbound_calls;
static unsigned g_mark_failures;
static int (*real_connect)(int, const struct sockaddr *, socklen_t);

static int is_loopback(const struct sockaddr *addr, socklen_t len) {
    if (!addr)
        return 0;
    if (addr->sa_family == AF_INET && len >= (socklen_t)sizeof(struct sockaddr_in)) {
        uint32_t ip = ntohl(((const struct sockaddr_in *)addr)->sin_addr.s_addr);
        return (ip >> 24) == 127;
    }
    if (addr->sa_family == AF_INET6 && len >= (socklen_t)sizeof(struct sockaddr_in6)) {
        const unsigned char *bytes = ((const struct sockaddr_in6 *)addr)->sin6_addr.s6_addr;
        int i;
        for (i = 0; i < 15; i++) {
            if (bytes[i] != 0)
                break;
        }
        if (i == 15 && bytes[15] == 1)
            return 1;
        for (i = 0; i < 10; i++) {
            if (bytes[i] != 0)
                return 0;
        }
        if (bytes[10] == 0xff && bytes[11] == 0xff)
            return bytes[12] == 127;
    }
    return 0;
}

static int hooked_connect(int fd, const struct sockaddr *addr, socklen_t len) {
    uint64_t network = __atomic_load_n(&g_net_handle, __ATOMIC_ACQUIRE);
    if (!is_loopback(addr, len)) {
        __atomic_fetch_add(&g_outbound_calls, 1, __ATOMIC_RELAXED);
        if (network != 0 && android_setsocknetwork != NULL
                && android_setsocknetwork(network, fd) != 0) {
            __atomic_fetch_add(&g_mark_failures, 1, __ATOMIC_RELAXED);
        }
    }
    return real_connect(fd, addr, len);
}

static uintptr_t absolute_addr(uintptr_t base, uintptr_t value) {
    if (value < base)
        return base + value;
    return value;
}

struct library_span {
    uintptr_t start;
    uintptr_t end;
    int found;
};

static int library_span_callback(struct dl_phdr_info *info, size_t size, void *data) {
    struct library_span *span = (struct library_span *)data;
    int i;

    (void)size;
    if (!info->dlpi_name || !strstr(info->dlpi_name, "libghostwire.so"))
        return 0;
    for (i = 0; i < info->dlpi_phnum; i++) {
        uintptr_t map_start;
        uintptr_t map_end;
        if (info->dlpi_phdr[i].p_type != PT_LOAD)
            continue;
        map_start = (uintptr_t)info->dlpi_addr + (uintptr_t)info->dlpi_phdr[i].p_vaddr;
        map_end = map_start + (uintptr_t)info->dlpi_phdr[i].p_memsz;
        if (!span->found || map_start < span->start)
            span->start = map_start;
        if (!span->found || map_end > span->end)
            span->end = map_end;
        span->found = 1;
    }
    return 0;
}

static int slot_in_library(uintptr_t addr) {
    struct library_span span;
    memset(&span, 0, sizeof(span));
    dl_iterate_phdr(library_span_callback, &span);
    return span.found && addr >= span.start && addr < span.end;
}

static int patch_slot(void **slot) {
    long page;
    uintptr_t start;
    if (!slot_in_library((uintptr_t)slot) || *slot != (void *)real_connect)
        return 0;
    page = sysconf(_SC_PAGESIZE);
    start = (uintptr_t)slot & ~((uintptr_t)page - 1);
    if (mprotect((void *)start, (size_t)page, PROT_READ | PROT_WRITE) != 0)
        return 0;
    *slot = (void *)hooked_connect;
    mprotect((void *)start, (size_t)page, PROT_READ);
    return 1;
}

static int patch_table(uintptr_t base, Elf64_Rela *rela, size_t bytes, Elf64_Sym *symtab, const char *strtab) {
    size_t count = bytes / sizeof(Elf64_Rela);
    size_t i;
    int patched = 0;
    if (!rela || !symtab || !strtab || count == 0)
        return 0;
    for (i = 0; i < count; i++) {
        uint32_t type = (uint32_t)ELF64_R_TYPE(rela[i].r_info);
        uint32_t sym = (uint32_t)ELF64_R_SYM(rela[i].r_info);
        const char *name;
        if (type != R_AARCH64_JUMP_SLOT && type != R_AARCH64_GLOB_DAT)
            continue;
        name = strtab + symtab[sym].st_name;
        if (strcmp(name, "connect") != 0)
            continue;
        if (patch_slot((void **)(base + rela[i].r_offset))
                || (rela[i].r_offset > base && patch_slot((void **)rela[i].r_offset)))
            patched++;
    }
    return patched;
}

static int patch_callback(struct dl_phdr_info *info, size_t size, void *data) {
    int *patched = (int *)data;
    Elf64_Dyn *dyn = NULL;
    Elf64_Sym *symtab = NULL;
    const char *strtab = NULL;
    Elf64_Rela *jmprel = NULL;
    Elf64_Rela *rela = NULL;
    size_t pltrelsz = 0;
    size_t relasz = 0;
    uintptr_t base;
    int i;

    (void)size;
    if (!info->dlpi_name || !strstr(info->dlpi_name, "libghostwire.so"))
        return 0;
    if (strstr(info->dlpi_name, "libghostwire_jni.so"))
        return 0;
    base = (uintptr_t)info->dlpi_addr;
    for (i = 0; i < info->dlpi_phnum; i++) {
        if (info->dlpi_phdr[i].p_type == PT_DYNAMIC) {
            dyn = (Elf64_Dyn *)(base + (uintptr_t)info->dlpi_phdr[i].p_vaddr);
            break;
        }
    }
    if (!dyn)
        return 0;
    for (; dyn->d_tag != DT_NULL; dyn++) {
        if (dyn->d_tag == DT_SYMTAB)
            symtab = (Elf64_Sym *)absolute_addr(base, (uintptr_t)dyn->d_un.d_ptr);
        else if (dyn->d_tag == DT_STRTAB)
            strtab = (const char *)absolute_addr(base, (uintptr_t)dyn->d_un.d_ptr);
        else if (dyn->d_tag == DT_JMPREL)
            jmprel = (Elf64_Rela *)absolute_addr(base, (uintptr_t)dyn->d_un.d_ptr);
        else if (dyn->d_tag == DT_PLTRELSZ)
            pltrelsz = (size_t)dyn->d_un.d_val;
        else if (dyn->d_tag == DT_RELA)
            rela = (Elf64_Rela *)absolute_addr(base, (uintptr_t)dyn->d_un.d_ptr);
        else if (dyn->d_tag == DT_RELASZ)
            relasz = (size_t)dyn->d_un.d_val;
    }
    *patched = patch_table(base, jmprel, pltrelsz, symtab, strtab);
    if (!*patched)
        *patched = patch_table(base, rela, relasz, symtab, strtab);
    return *patched ? 1 : 0;
}

static int patch_connect(void *lib) {
    int patched = 0;

    (void)lib;
    real_connect = (int (*)(int, const struct sockaddr *, socklen_t))dlsym(RTLD_NEXT, "connect");
    if (!real_connect)
        return 0;
    dl_iterate_phdr(patch_callback, &patched);
    return patched;
}

static int ensure_loaded(void) {
    int ready;

    pthread_mutex_lock(&g_lock);
    if (!(g_create && g_free && g_start && g_stop && g_state && g_stats)) {
        g_lib = dlopen("libghostwire.so", RTLD_NOW | RTLD_GLOBAL);
        if (!g_lib) {
            LOGE("dlopen(libghostwire.so): %s", dlerror());
        } else {
            g_create = (create_fn)dlsym(g_lib, "ghostwire_proxy_create_from_file");
            g_free = (free_fn)dlsym(g_lib, "ghostwire_proxy_free");
            g_start = (start_fn)dlsym(g_lib, "ghostwire_proxy_start");
            g_stop = (stop_fn)dlsym(g_lib, "ghostwire_proxy_stop");
            g_state = (state_fn)dlsym(g_lib, "ghostwire_proxy_get_state");
            g_stats = (stats_fn)dlsym(g_lib, "ghostwire_proxy_get_stats");
            if (!g_create || !g_free || !g_start || !g_stop || !g_state || !g_stats)
                LOGE("dlsym: %s", dlerror());
        }
    }
    if (g_lib && g_hooked == 0) {
        g_patched_slots = patch_connect(g_lib);
        g_hooked = g_patched_slots > 0 ? 1 : -1;
    }
    ready = g_create && g_free && g_start && g_stop && g_state && g_stats;
    pthread_mutex_unlock(&g_lock);
    return ready;
}

JNIEXPORT jboolean JNICALL
Java_com_momentics_ghostwire_GhostWireNative_setOutboundNetwork(JNIEnv *env, jclass clazz, jlong network) {
    (void)env;
    (void)clazz;
    __atomic_store_n(&g_net_handle, (uint64_t)network, __ATOMIC_RELEASE);
    if (!ensure_loaded())
        return JNI_FALSE;
    return g_hooked == 1 ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_momentics_ghostwire_GhostWireNative_patchedConnectSlots(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return g_patched_slots;
}

JNIEXPORT jint JNICALL
Java_com_momentics_ghostwire_GhostWireNative_outboundConnects(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return (jint)g_outbound_calls;
}

JNIEXPORT jint JNICALL
Java_com_momentics_ghostwire_GhostWireNative_outboundMarkFailures(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return (jint)g_mark_failures;
}

JNIEXPORT jlong JNICALL
Java_com_momentics_ghostwire_GhostWireNative_create(JNIEnv *env, jclass clazz, jstring path) {
    const char *utf;
    GwProxy *proxy;

    (void)clazz;
    if (!ensure_loaded() || path == NULL)
        return 0;

    utf = (*env)->GetStringUTFChars(env, path, NULL);
    if (!utf)
        return 0;
    proxy = g_create(utf);
    (*env)->ReleaseStringUTFChars(env, path, utf);
    return (jlong)(intptr_t)proxy;
}

JNIEXPORT jint JNICALL
Java_com_momentics_ghostwire_GhostWireNative_start(JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    if (!g_start || handle == 0)
        return -1;
    return g_start((GwProxy *)(intptr_t)handle);
}

JNIEXPORT void JNICALL
Java_com_momentics_ghostwire_GhostWireNative_stop(JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    if (g_stop && handle != 0)
        g_stop((GwProxy *)(intptr_t)handle);
}

JNIEXPORT void JNICALL
Java_com_momentics_ghostwire_GhostWireNative_freeProxy(JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    if (g_free && handle != 0)
        g_free((GwProxy *)(intptr_t)handle);
}

JNIEXPORT jint JNICALL
Java_com_momentics_ghostwire_GhostWireNative_state(JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    if (!g_state || handle == 0)
        return 0;
    return g_state((const GwProxy *)(intptr_t)handle);
}

JNIEXPORT jboolean JNICALL
Java_com_momentics_ghostwire_GhostWireNative_stats(JNIEnv *env, jclass clazz, jlong handle, jlongArray out) {
    GhostWireProxyStats stats;
    jlong values[12];

    (void)clazz;
    if (!g_stats || handle == 0 || out == NULL)
        return JNI_FALSE;
    if ((*env)->GetArrayLength(env, out) < 12)
        return JNI_FALSE;

    memset(&stats, 0, sizeof(stats));
    g_stats((const GwProxy *)(intptr_t)handle, &stats);
    values[0] = stats.running ? 1 : 0;
    values[1] = (jlong)stats.active_connections;
    values[2] = (jlong)stats.total_connections;
    values[3] = (jlong)stats.websocket_active;
    values[4] = (jlong)stats.bytes_received;
    values[5] = (jlong)stats.bytes_sent;
    values[6] = (jlong)stats.errors;
    values[7] = (jlong)stats.ip_rotations;
    values[8] = (jlong)stats.media_connections;
    values[9] = (jlong)stats.uptime_secs;
    values[10] = (jlong)stats.peak_active_connections;
    values[11] = (jlong)stats.rotation_success;
    (*env)->SetLongArrayRegion(env, out, 0, 12, values);
    return JNI_TRUE;
}
