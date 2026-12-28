#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <stdarg.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#define NTSYNC_IOC_SEM_POST     0xc0044e81U
#define NTSYNC_IOC_WAIT_ANY     0xc0284e82U
#define NTSYNC_IOC_WAIT_ALL     0xc0284e83U
#define NTSYNC_IOC_MUTEX_UNLOCK 0xc0084e85U
#define NTSYNC_IOC_EVENT_SET    0x80044e88U
#define NTSYNC_IOC_EVENT_RESET  0x80044e89U
#define NTSYNC_WAIT_REALTIME    1U

struct ntsync_wait_args_min {
    uint64_t timeout;
    uint64_t objs;
    uint32_t count;
    uint32_t index;
    uint32_t flags;
    uint32_t owner;
    uint32_t alert;
    uint32_t pad;
};

static int (*real_ioctl)(int fd, int request, void *arg) = NULL;
static const char *diag_dir = NULL;
static atomic_int init_state = 0; /* 0=uninit, 1=initing, 2=ready, -1=disabled */

static _Atomic uint64_t last_flush_ns = 0;
static atomic_int flushing = 0;

static _Atomic uint64_t c_wait_any = 0;
static _Atomic uint64_t c_wait_all = 0;
static _Atomic uint64_t c_multi = 0;
static _Atomic uint64_t c_zero = 0;
static _Atomic uint64_t c_abs = 0;
static _Atomic uint64_t c_rel = 0;
static _Atomic uint64_t c_woken = 0;
static _Atomic uint64_t c_timedout = 0;
static _Atomic uint64_t c_alerted = 0;
static _Atomic uint64_t c_eintr = 0;
static _Atomic uint64_t c_err = 0;
static _Atomic uint64_t c_sem_post = 0;
static _Atomic uint64_t c_ev_set = 0;
static _Atomic uint64_t c_ev_reset = 0;
static _Atomic uint64_t c_mtx_unlock = 0;
static _Atomic uint64_t c_wait_ns = 0;
static _Atomic uint64_t c_zero_ns = 0;
static _Atomic uint64_t c_rel_ns = 0;
static _Atomic uint64_t c_max_ns = 0;
static _Atomic uint64_t c_zero_max_ns = 0;
static _Atomic uint64_t c_peak_max_ns = 0;

static inline uint64_t mono_ns(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000000000ULL + (uint64_t)ts.tv_nsec;
}

static inline void update_max(_Atomic uint64_t *slot, uint64_t val) {
    uint64_t cur = atomic_load_explicit(slot, memory_order_relaxed);
    while (val > cur && !atomic_compare_exchange_weak_explicit(
            slot, &cur, val, memory_order_relaxed, memory_order_relaxed)) {
    }
}

static void ensure_init(void) {
    if (!real_ioctl) {
        real_ioctl = (int (*)(int, int, void *))dlsym(RTLD_NEXT, "ioctl");
    }
    int st = atomic_load_explicit(&init_state, memory_order_acquire);
    if (st == 2 || st == -1) return;
    int expected = 0;
    if (!atomic_compare_exchange_strong_explicit(
            &init_state, &expected, 1, memory_order_acq_rel, memory_order_relaxed)) {
        return;
    }
    const char *env = getenv("POCKETDECK_NTSYNC_DIAG_DIR");
    if (env && env[0] != '\0') {
        diag_dir = env;
        atomic_store_explicit(&last_flush_ns, mono_ns(), memory_order_relaxed);
        atomic_store_explicit(&init_state, 2, memory_order_release);
    } else {
        atomic_store_explicit(&init_state, -1, memory_order_release);
    }
}

static void maybe_flush(uint64_t now) {
    uint64_t prev = atomic_load_explicit(&last_flush_ns, memory_order_relaxed);
    if (now - prev < 1000000000ULL) return;
    if (atomic_exchange_explicit(&flushing, 1, memory_order_acq_rel) != 0) return;

    prev = atomic_load_explicit(&last_flush_ns, memory_order_relaxed);
    uint64_t elapsed_ns = now - prev;
    if (elapsed_ns >= 1000000000ULL) {
        atomic_store_explicit(&last_flush_ns, now, memory_order_relaxed);
        uint64_t wa = atomic_exchange_explicit(&c_wait_any, 0, memory_order_relaxed);
        uint64_t wl = atomic_exchange_explicit(&c_wait_all, 0, memory_order_relaxed);
        uint64_t mu = atomic_exchange_explicit(&c_multi, 0, memory_order_relaxed);
        uint64_t zr = atomic_exchange_explicit(&c_zero, 0, memory_order_relaxed);
        uint64_t ab = atomic_exchange_explicit(&c_abs, 0, memory_order_relaxed);
        uint64_t rl = atomic_exchange_explicit(&c_rel, 0, memory_order_relaxed);
        uint64_t wk = atomic_exchange_explicit(&c_woken, 0, memory_order_relaxed);
        uint64_t to = atomic_exchange_explicit(&c_timedout, 0, memory_order_relaxed);
        uint64_t al = atomic_exchange_explicit(&c_alerted, 0, memory_order_relaxed);
        uint64_t ei = atomic_exchange_explicit(&c_eintr, 0, memory_order_relaxed);
        uint64_t er = atomic_exchange_explicit(&c_err, 0, memory_order_relaxed);
        uint64_t sp = atomic_exchange_explicit(&c_sem_post, 0, memory_order_relaxed);
        uint64_t es = atomic_exchange_explicit(&c_ev_set, 0, memory_order_relaxed);
        uint64_t rs = atomic_exchange_explicit(&c_ev_reset, 0, memory_order_relaxed);
        uint64_t mx = atomic_exchange_explicit(&c_mtx_unlock, 0, memory_order_relaxed);
        uint64_t wns = atomic_exchange_explicit(&c_wait_ns, 0, memory_order_relaxed);
        uint64_t zns = atomic_exchange_explicit(&c_zero_ns, 0, memory_order_relaxed);
        uint64_t rns = atomic_exchange_explicit(&c_rel_ns, 0, memory_order_relaxed);
        uint64_t max_ns = atomic_exchange_explicit(&c_max_ns, 0, memory_order_relaxed);
        uint64_t zmax_ns = atomic_exchange_explicit(&c_zero_max_ns, 0, memory_order_relaxed);
        uint64_t peak_ns = atomic_load_explicit(&c_peak_max_ns, memory_order_relaxed);

        uint64_t total_w = wa + wl;
        uint64_t avg_us = total_w ? (wns / total_w / 1000ULL) : 0;
        uint64_t zavg_us = zr ? (zns / zr / 1000ULL) : 0;
        uint64_t ravg_us = rl ? (rns / rl / 1000ULL) : 0;

        char comm[32] = "unknown";
        int cfd = open("/proc/self/comm", O_RDONLY);
        if (cfd >= 0) {
            ssize_t n = read(cfd, comm, sizeof(comm) - 1);
            close(cfd);
            if (n > 0) {
                comm[n] = '\0';
                for (ssize_t i = 0; i < n; i++) {
                    if (comm[i] == '\n' || comm[i] == '\r') { comm[i] = '\0'; break; }
                }
            }
        }

        char tmp_path[512];
        char out_path[512];
        int pid = (int)getpid();
        snprintf(tmp_path, sizeof(tmp_path), "%s/%d.tmp", diag_dir, pid);
        snprintf(out_path, sizeof(out_path), "%s/%d.txt", diag_dir, pid);

        char buf[512];
        int len = snprintf(
            buf, sizeof(buf),
            "pid=%d comm=%s ms=%llu total_w=%llu any=%llu all=%llu multi=%llu "
            "zero=%llu abs=%llu rel=%llu woken=%llu timeout=%llu alert=%llu eintr=%llu err=%llu "
            "avg_us=%llu zavg_us=%llu ravg_us=%llu max_us=%llu zmax_us=%llu peak_us=%llu "
            "sem=%llu eset=%llu erst=%llu munl=%llu\n",
            pid, comm,
            (unsigned long long)(elapsed_ns / 1000000ULL),
            (unsigned long long)total_w,
            (unsigned long long)wa,
            (unsigned long long)wl,
            (unsigned long long)mu,
            (unsigned long long)zr,
            (unsigned long long)ab,
            (unsigned long long)rl,
            (unsigned long long)wk,
            (unsigned long long)to,
            (unsigned long long)al,
            (unsigned long long)ei,
            (unsigned long long)er,
            (unsigned long long)avg_us,
            (unsigned long long)zavg_us,
            (unsigned long long)ravg_us,
            (unsigned long long)(max_ns / 1000ULL),
            (unsigned long long)(zmax_ns / 1000ULL),
            (unsigned long long)(peak_ns / 1000ULL),
            (unsigned long long)sp,
            (unsigned long long)es,
            (unsigned long long)rs,
            (unsigned long long)mx
        );

        if (len > 0 && (size_t)len < sizeof(buf)) {
            int fd = open(tmp_path, O_CREAT | O_WRONLY | O_TRUNC, 0644);
            if (fd >= 0) {
                (void)write(fd, buf, (size_t)len);
                close(fd);
                rename(tmp_path, out_path);
            }
        }
    }
    atomic_store_explicit(&flushing, 0, memory_order_release);
}

int ioctl(int fd, int request, ...) {
    va_list ap;
    va_start(ap, request);
    void *arg = va_arg(ap, void *);
    va_end(ap);

    if (!real_ioctl) {
        real_ioctl = (int (*)(int, int, void *))dlsym(RTLD_NEXT, "ioctl");
        if (!real_ioctl) {
            errno = ENOSYS;
            return -1;
        }
    }

    unsigned int cmd = (unsigned int)request;
    int is_wait = (cmd == NTSYNC_IOC_WAIT_ANY || cmd == NTSYNC_IOC_WAIT_ALL);
    int is_other = (cmd == NTSYNC_IOC_SEM_POST || cmd == NTSYNC_IOC_EVENT_SET ||
                    cmd == NTSYNC_IOC_EVENT_RESET || cmd == NTSYNC_IOC_MUTEX_UNLOCK);
    if (!is_wait && !is_other) {
        return real_ioctl(fd, request, arg);
    }

    ensure_init();
    if (atomic_load_explicit(&init_state, memory_order_acquire) != 2) {
        return real_ioctl(fd, request, arg);
    }

    if (!is_wait) {
        if (cmd == NTSYNC_IOC_SEM_POST) atomic_fetch_add_explicit(&c_sem_post, 1, memory_order_relaxed);
        else if (cmd == NTSYNC_IOC_EVENT_SET) atomic_fetch_add_explicit(&c_ev_set, 1, memory_order_relaxed);
        else if (cmd == NTSYNC_IOC_EVENT_RESET) atomic_fetch_add_explicit(&c_ev_reset, 1, memory_order_relaxed);
        else if (cmd == NTSYNC_IOC_MUTEX_UNLOCK) atomic_fetch_add_explicit(&c_mtx_unlock, 1, memory_order_relaxed);
        return real_ioctl(fd, request, arg);
    }

    const struct ntsync_wait_args_min *wa = (const struct ntsync_wait_args_min *)arg;
    int is_zero = 0, is_abs = 0, is_multi = 0;
    if (wa) {
        is_zero = (wa->timeout == 0);
        is_abs = (wa->flags & NTSYNC_WAIT_REALTIME) != 0;
        is_multi = (wa->count > 1);
    }

    uint64_t t0 = mono_ns();
    int ret = real_ioctl(fd, request, arg);
    int saved_errno = errno;
    uint64_t t1 = mono_ns();
    uint64_t dt = (t1 >= t0) ? (t1 - t0) : 0;

    if (cmd == NTSYNC_IOC_WAIT_ANY) atomic_fetch_add_explicit(&c_wait_any, 1, memory_order_relaxed);
    else atomic_fetch_add_explicit(&c_wait_all, 1, memory_order_relaxed);
    if (is_multi) atomic_fetch_add_explicit(&c_multi, 1, memory_order_relaxed);

    atomic_fetch_add_explicit(&c_wait_ns, dt, memory_order_relaxed);
    update_max(&c_max_ns, dt);
    update_max(&c_peak_max_ns, dt);

    if (is_zero) {
        atomic_fetch_add_explicit(&c_zero, 1, memory_order_relaxed);
        atomic_fetch_add_explicit(&c_zero_ns, dt, memory_order_relaxed);
        update_max(&c_zero_max_ns, dt);
    } else if (is_abs) {
        atomic_fetch_add_explicit(&c_abs, 1, memory_order_relaxed);
    } else {
        atomic_fetch_add_explicit(&c_rel, 1, memory_order_relaxed);
        atomic_fetch_add_explicit(&c_rel_ns, dt, memory_order_relaxed);
    }

    if (ret == 0) {
        atomic_fetch_add_explicit(&c_woken, 1, memory_order_relaxed);
    } else if (saved_errno == ETIMEDOUT) {
        atomic_fetch_add_explicit(&c_timedout, 1, memory_order_relaxed);
    } else if (saved_errno == ECANCELED) {
        atomic_fetch_add_explicit(&c_alerted, 1, memory_order_relaxed);
    } else if (saved_errno == EINTR) {
        atomic_fetch_add_explicit(&c_eintr, 1, memory_order_relaxed);
    } else {
        atomic_fetch_add_explicit(&c_err, 1, memory_order_relaxed);
    }

    maybe_flush(t1);
    errno = saved_errno;
    return ret;
}
