#define _GNU_SOURCE

#include "ghostwire.h"

#include <dlfcn.h>
#include <errno.h>
#include <inttypes.h>
#include <limits.h>
#include <signal.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

/*
 * Фоновый процесс для Linux. Грузит libghostwire.so и держит SOCKS-прокси,
 * пока не придёт SIGINT или SIGTERM. В трей и Qt не ходит.
 *
 * Конфиг — тот же JSON, который десктоп вшивает на сборке. Файл в репозиторий
 * не входит: путь задаёт GHOSTWIRE_CONFIG или аргумент.
 *
 *   GHOSTWIRE_CONFIG           по умолчанию /etc/ghostwire/config.json
 *   GHOSTWIRE_LIBRARY          явный путь к libghostwire.so
 *   GHOSTWIRE_STATS_INTERVAL   секунды между строками в журнал; 60, 0 — тихо
 *
 * Код выхода 0 — штатная остановка. 1 — конфиг, библиотека или аргументы.
 * 2 — прокси не стартовал или сам перешёл в OFFLINE (systemd может перезапустить).
 */

#ifndef GHOSTWIRE_DEFAULT_CONFIG
#define GHOSTWIRE_DEFAULT_CONFIG "/etc/ghostwire/config.json"
#endif

#ifndef GHOSTWIRE_INSTALLED_LIBRARY
#define GHOSTWIRE_INSTALLED_LIBRARY "/usr/local/lib/ghostwire/libghostwire.so"
#endif

typedef GwProxy *(*create_fn)(const char *);
typedef void (*free_fn)(GwProxy *);
typedef int (*start_fn)(GwProxy *);
typedef void (*stop_fn)(GwProxy *);
typedef GhostWireProxyState (*state_fn)(const GwProxy *);
typedef void (*stats_fn)(const GwProxy *, GhostWireProxyStats *);

static create_fn g_create;
static free_fn g_free;
static start_fn g_start;
static stop_fn g_stop;
static state_fn g_state;
static stats_fn g_stats;

static void usage(void) {
    fprintf(stderr,
            "Использование: ghostwire-service [конфиг.json]\n"
            "\n"
            "Переменные окружения:\n"
            "  GHOSTWIRE_CONFIG          путь к config.json (по умолчанию %s)\n"
            "  GHOSTWIRE_LIBRARY         путь к libghostwire.so\n"
            "  GHOSTWIRE_STATS_INTERVAL  интервал журнала, секунды (0 — без журнала)\n"
            "\n"
            "Процесс остаётся на переднем плане и завершается по SIGINT/SIGTERM.\n",
            GHOSTWIRE_DEFAULT_CONFIG);
}

static bool bind_symbol(void *lib, const char *name, void *dest, size_t dest_len) {
    void *sym = dlsym(lib, name);
    if (!sym || dest_len != sizeof(void *)) {
        fprintf(stderr, "ghostwire-service: нет символа %s: %s\n",
                name, sym ? "неверный размер указателя" : dlerror());
        return false;
    }
    memcpy(dest, &sym, sizeof(sym));
    return true;
}

static int executable_dir(char *dir, size_t dir_len) {
    char exe[PATH_MAX];
    ssize_t n = readlink("/proc/self/exe", exe, sizeof(exe) - 1);
    if (n <= 0 || (size_t)n >= sizeof(exe))
        return -1;
    exe[n] = '\0';

    char *slash = strrchr(exe, '/');
    if (!slash)
        return -1;
    *slash = '\0';
    if (strlen(exe) + 1 > dir_len)
        return -1;
    memcpy(dir, exe, strlen(exe) + 1);
    return 0;
}

static bool path_readable(const char *path) {
    return path && path[0] && access(path, R_OK) == 0;
}

static void *open_library(void) {
    const char *env = getenv("GHOSTWIRE_LIBRARY");
    if (env && env[0]) {
        void *lib = dlopen(env, RTLD_NOW | RTLD_LOCAL);
        if (!lib) {
            fprintf(stderr, "ghostwire-service: не открылась %s: %s\n", env, dlerror());
        }
        return lib;
    }

    char exe_dir[PATH_MAX];
    char beside[PATH_MAX];
    char sibling[PATH_MAX];
    const char *candidates[3];
    int count = 0;

    if (executable_dir(exe_dir, sizeof(exe_dir)) == 0) {
        if (snprintf(beside, sizeof(beside), "%s/libghostwire.so", exe_dir) < (int)sizeof(beside))
            candidates[count++] = beside;
        if (snprintf(sibling, sizeof(sibling), "%s/../lib/ghostwire/libghostwire.so", exe_dir)
            < (int)sizeof(sibling))
            candidates[count++] = sibling;
    }
    candidates[count++] = GHOSTWIRE_INSTALLED_LIBRARY;

    for (int i = 0; i < count; i++) {
        if (!path_readable(candidates[i]))
            continue;
        void *lib = dlopen(candidates[i], RTLD_NOW | RTLD_LOCAL);
        if (!lib) {
            fprintf(stderr, "ghostwire-service: не открылась %s: %s\n", candidates[i], dlerror());
            return NULL;
        }
        return lib;
    }

    fprintf(stderr,
            "ghostwire-service: libghostwire.so не найдена. Задайте GHOSTWIRE_LIBRARY "
            "или установите её в %s\n",
            GHOSTWIRE_INSTALLED_LIBRARY);
    return NULL;
}

static int stats_interval(void) {
    const char *env = getenv("GHOSTWIRE_STATS_INTERVAL");
    if (!env || !env[0])
        return 60;

    char *end = NULL;
    errno = 0;
    long value = strtol(env, &end, 10);
    if (errno != 0 || end == env || *end != '\0' || value < 0 || value > 86400) {
        fprintf(stderr, "ghostwire-service: неверный GHOSTWIRE_STATS_INTERVAL\n");
        return -1;
    }
    return (int)value;
}

static const char *state_name(GhostWireProxyState state) {
    switch (state) {
    case GHOSTWIRE_PROXY_OFFLINE:
        return "OFFLINE";
    case GHOSTWIRE_PROXY_ONLINE:
        return "ONLINE";
    case GHOSTWIRE_PROXY_DEGRADED:
        return "DEGRADED";
    }
    return "UNKNOWN";
}

static void log_stats(GwProxy *proxy) {
    if (!g_stats || !g_state)
        return;

    GhostWireProxyStats stats;
    memset(&stats, 0, sizeof(stats));
    g_stats(proxy, &stats);
    fprintf(stderr,
            "ghostwire-service: state=%s uptime=%" PRIu64 "s active=%" PRIu64
            " rx=%" PRIu64 " tx=%" PRIu64 " rotations=%" PRIu64 "/%" PRIu64
            " errors=%" PRIu64 "\n",
            state_name(g_state(proxy)),
            stats.uptime_secs,
            stats.websocket_active,
            stats.bytes_received,
            stats.bytes_sent,
            stats.rotation_success,
            stats.ip_rotations,
            stats.errors);
}

static int wait_until_stop(GwProxy *proxy, int interval) {
    sigset_t set;
    sigemptyset(&set);
    sigaddset(&set, SIGINT);
    sigaddset(&set, SIGTERM);

    if (interval == 0) {
        int sig = 0;
        if (sigwait(&set, &sig) != 0) {
            fprintf(stderr, "ghostwire-service: sigwait: %s\n", strerror(errno));
            return 2;
        }
        fprintf(stderr, "ghostwire-service: сигнал %d, останавливаюсь\n", sig);
        return 0;
    }

    for (;;) {
        struct timespec timeout = {.tv_sec = interval};
        int sig = sigtimedwait(&set, NULL, &timeout);
        if (sig > 0) {
            fprintf(stderr, "ghostwire-service: сигнал %d, останавливаюсь\n", sig);
            return 0;
        }
        if (sig < 0 && errno == EINTR)
            continue;
        if (sig < 0 && errno != EAGAIN) {
            fprintf(stderr, "ghostwire-service: sigtimedwait: %s\n", strerror(errno));
            return 2;
        }

        if (g_state && g_state(proxy) == GHOSTWIRE_PROXY_OFFLINE) {
            fprintf(stderr, "ghostwire-service: прокси перешёл в OFFLINE\n");
            return 2;
        }
        log_stats(proxy);
    }
}

int main(int argc, char **argv) {
    if (argc == 2 && (strcmp(argv[1], "--help") == 0 || strcmp(argv[1], "-h") == 0)) {
        usage();
        return 0;
    }
    if (argc > 2) {
        usage();
        return 1;
    }

    const char *config = getenv("GHOSTWIRE_CONFIG");
    if (argc == 2)
        config = argv[1];
    if (!config || !config[0])
        config = GHOSTWIRE_DEFAULT_CONFIG;

    int interval = stats_interval();
    if (interval < 0)
        return 1;

    if (!path_readable(config)) {
        fprintf(stderr, "ghostwire-service: конфиг недоступен: %s (%s)\n",
                config, strerror(errno));
        return 1;
    }

    void *lib = open_library();
    if (!lib)
        return 1;

    bool symbols_ok =
        bind_symbol(lib, "ghostwire_proxy_create_from_file", &g_create, sizeof(g_create)) &&
        bind_symbol(lib, "ghostwire_proxy_free", &g_free, sizeof(g_free)) &&
        bind_symbol(lib, "ghostwire_proxy_start", &g_start, sizeof(g_start)) &&
        bind_symbol(lib, "ghostwire_proxy_stop", &g_stop, sizeof(g_stop)) &&
        bind_symbol(lib, "ghostwire_proxy_get_state", &g_state, sizeof(g_state)) &&
        bind_symbol(lib, "ghostwire_proxy_get_stats", &g_stats, sizeof(g_stats));
    if (!symbols_ok) {
        dlclose(lib);
        return 1;
    }

    /* Заблокировать до start(), чтобы потоки библиотеки унаследовали маску
     * и сигнал забрал только sigwait в этом процессе. */
    sigset_t blocked;
    sigemptyset(&blocked);
    sigaddset(&blocked, SIGINT);
    sigaddset(&blocked, SIGTERM);
    if (sigprocmask(SIG_BLOCK, &blocked, NULL) != 0) {
        fprintf(stderr, "ghostwire-service: sigprocmask: %s\n", strerror(errno));
        dlclose(lib);
        return 1;
    }
    struct sigaction ignore_pipe;
    memset(&ignore_pipe, 0, sizeof(ignore_pipe));
    ignore_pipe.sa_handler = SIG_IGN;
    sigaction(SIGPIPE, &ignore_pipe, NULL);

    GwProxy *proxy = g_create(config);
    if (!proxy) {
        fprintf(stderr, "ghostwire-service: библиотека не приняла конфиг %s\n", config);
        dlclose(lib);
        return 1;
    }

    if (g_start(proxy) != 0) {
        fprintf(stderr, "ghostwire-service: не удалось запустить прокси\n");
        g_free(proxy);
        dlclose(lib);
        return 2;
    }

    fprintf(stderr, "ghostwire-service: прокси запущен, конфиг %s\n", config);
    int rc = wait_until_stop(proxy, interval);

    g_stop(proxy);
    g_free(proxy);
    dlclose(lib);
    fprintf(stderr, "ghostwire-service: прокси остановлен\n");
    return rc;
}
