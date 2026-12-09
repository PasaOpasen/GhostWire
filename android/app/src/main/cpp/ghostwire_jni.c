#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>

#define LOG_TAG "GhostWire"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

typedef struct GwProxy GwProxy;

typedef GwProxy *(*create_fn)(const char *);
typedef void (*free_fn)(GwProxy *);
typedef int (*start_fn)(GwProxy *);
typedef void (*stop_fn)(GwProxy *);
typedef int (*state_fn)(const GwProxy *);

static void *g_lib;
static create_fn g_create;
static free_fn g_free;
static start_fn g_start;
static stop_fn g_stop;
static state_fn g_state;

static int ensure_loaded(void) {
    if (g_create && g_free && g_start && g_stop && g_state)
        return 1;

    g_lib = dlopen("libghostwire.so", RTLD_NOW | RTLD_GLOBAL);
    if (!g_lib) {
        LOGE("dlopen(libghostwire.so): %s", dlerror());
        return 0;
    }

    g_create = (create_fn)dlsym(g_lib, "ghostwire_proxy_create_from_file");
    g_free = (free_fn)dlsym(g_lib, "ghostwire_proxy_free");
    g_start = (start_fn)dlsym(g_lib, "ghostwire_proxy_start");
    g_stop = (stop_fn)dlsym(g_lib, "ghostwire_proxy_stop");
    g_state = (state_fn)dlsym(g_lib, "ghostwire_proxy_get_state");

    if (!g_create || !g_free || !g_start || !g_stop || !g_state) {
        LOGE("dlsym: %s", dlerror());
        return 0;
    }
    return 1;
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
