/*
 * Android 4.4 (API 19) compatibility shim for Flutter 3.x's libflutter.so.
 *
 * libflutter.so references libc symbols introduced in API 21+. API 19's
 * linker aborts dlopen() at the first unresolved symbol. We export all of
 * them here, implemented with only syscalls/functions present on 4.4.
 *
 * Every exported function has an internal implementation name (c44_*) and a
 * GNU asm label binding it to the real symbol name. This avoids prototype
 * conflicts with modern NDK headers while still exporting the exact symbols
 * libflutter.so needs.
 */
#include "compat_impl.h"

/* ============================ locale family ============================ */
static char _loc = 0;
static locale_t c44_locale(void) { return (locale_t)&_loc; }

DEFINE_FN(locale_t, c44_newlocale, newlocale, (int m, const char *l, locale_t b)) {
    (void)m; (void)l; (void)b; return c44_locale();
}
DEFINE_FN(locale_t, c44_duplocale, duplocale, (locale_t l)) {
    (void)l; return c44_locale();
}
DEFINE_FN(void, c44_freelocale, freelocale, (locale_t l)) { (void)l; }
DEFINE_FN(locale_t, c44_uselocale, uselocale, (locale_t l)) {
    (void)l; return c44_locale();
}
DEFINE_FN(size_t, c44_strftime_l, strftime_l,
          (char *s, size_t max, const char *fmt, const struct tm *tm, locale_t l)) {
    (void)l; return strftime(s, max, fmt, tm);
}
DEFINE_FN(double, c44_strtod_l, strtod_l, (const char *s, char **e, locale_t l)) {
    (void)l; return strtod(s, e);
}
DEFINE_FN(float, c44_strtof_l, strtof_l, (const char *s, char **e, locale_t l)) {
    (void)l; return (float)strtod(s, e);
}
DEFINE_FN(long long, c44_strtoll_l, strtoll_l,
          (const char *s, char **e, int b, locale_t l)) {
    (void)l; return (long long)strtol(s, e, b);
}
DEFINE_FN(unsigned long long, c44_strtoull_l, strtoull_l,
          (const char *s, char **e, int b, locale_t l)) {
    (void)l; return (unsigned long long)strtoul(s, e, b);
}
DEFINE_FN(long double, c44_strtold_l, strtold_l, (const char *s, char **e, locale_t l)) {
    (void)l; return (long double)strtod(s, e);
}
DEFINE_FN(int, c44_iswlower_l, iswlower_l, (wint_t wc, locale_t l)) {
    (void)l; return (wc >= L'a' && wc <= L'z') ? 1 : 0;
}
DEFINE_FN(size_t, c44_mbsnrtowcs, mbsnrtowcs,
          (wchar_t *d, const char **s, size_t nms, size_t n, mbstate_t *ps)) {
    (void)ps;
    if (!d || !s || !*s) return 0;
    size_t k = 0;
    while (k < n && k < nms && (*s)[k]) { d[k] = (wchar_t)(unsigned char)(*s)[k]; k++; }
    *s += k;
    return k;
}
DEFINE_FN(int, c44_mbtowc, mbtowc, (wchar_t *p, const char *s, size_t n)) {
    if (!s || n == 0) return 0;
    if (p) *p = (wchar_t)(unsigned char)*s;
    return 1;
}
DEFINE_FN(size_t, c44_wcsnrtombs, wcsnrtombs,
          (char *d, const wchar_t **s, size_t nwc, size_t n, mbstate_t *ps)) {
    (void)ps;
    if (!d || !s || !*s) return 0;
    size_t k = 0;
    while (k < n && k < nwc && (*s)[k]) { d[k] = (char)(*s)[k]; k++; }
    *s += k;
    return k;
}

/* ======================== socket / file syscalls ======================= */
DEFINE_FN(int, c44_accept4, accept4,
          (int fd, struct sockaddr *a, socklen_t *al, int fl)) {
    int c = accept(fd, a, al);
    if (c >= 0 && (fl & SOCK_NONBLOCK)) fcntl(c, F_SETFL, fcntl(c, F_GETFL, 0) | O_NONBLOCK);
    if (c >= 0 && (fl & SOCK_CLOEXEC)) fcntl(c, F_SETFD, fcntl(c, F_GETFD, 0) | FD_CLOEXEC);
    return c;
}
DEFINE_FN(int, c44_epoll_create1, epoll_create1, (int fl)) {
    int fd = epoll_create(128);
    if (fd >= 0 && (fl & EPOLL_CLOEXEC)) fcntl(fd, F_SETFD, fcntl(fd, F_GETFD, 0) | FD_CLOEXEC);
    return fd;
}
DEFINE_FN(int, c44_inotify_init1, inotify_init1, (int fl)) {
    int fd = inotify_init();
    if (fd >= 0 && (fl & IN_CLOEXEC)) fcntl(fd, F_SETFD, fcntl(fd, F_GETFD, 0) | FD_CLOEXEC);
    if (fd >= 0 && (fl & IN_NONBLOCK)) fcntl(fd, F_SETFL, fcntl(fd, F_GETFL, 0) | O_NONBLOCK);
    return fd;
}
DEFINE_FN(int, c44_pipe2, pipe2, (int p[2], int fl)) {
    if (pipe(p) != 0) return -1;
    if (fl & O_CLOEXEC) { fcntl(p[0], F_SETFD, FD_CLOEXEC); fcntl(p[1], F_SETFD, FD_CLOEXEC); }
    if (fl & O_NONBLOCK) { fcntl(p[0], F_SETFL, O_NONBLOCK); fcntl(p[1], F_SETFL, O_NONBLOCK); }
    return 0;
}
DEFINE_FN(int, c44_close_range, close_range, (unsigned f, unsigned l, int fl)) {
    (void)fl; for (unsigned fd = f; fd <= l; fd++) close((int)fd); return 0;
}
DEFINE_FN(ssize_t, c44_readlinkat, readlinkat,
          (int d, const char *p, char *b, size_t n)) {
    if (p && p[0] == '/') return readlink(p, b, n);
    errno = ENOSYS; return -1;
}
DEFINE_FN(int, c44_symlinkat, symlinkat, (const char *t, int d, const char *p)) {
    if (p && p[0] == '/') return symlink(t, p);
    errno = ENOSYS; return -1;
}
DEFINE_FN(int, c44_fstatat64, fstatat64,
          (int d, const char *p, struct stat64 *b, int fl)) {
    if (fl & AT_EMPTY_PATH) return fstat(d, b);
    if (p && p[0] == '/') return (fl & AT_SYMLINK_NOFOLLOW) ? lstat(p, b) : stat(p, b);
    errno = ENOSYS; return -1;
}
/* On 32-bit Android 4.4 the *64 variants are inline wrappers in the NDK
 * headers, so the dynamic symbol is simply absent from libc.so. Flutter's
 * libflutter.so still carries UND entries for them; export thin wrappers
 * that forward to the 32-bit-safe fstat/lstat/stat syscalls. */
DEFINE_FN(int, c44_stat64, stat64, (const char *p, struct stat64 *b)) {
    return stat(p, b);
}
DEFINE_FN(int, c44_fstat64, fstat64, (int fd, struct stat64 *b)) {
    return fstat(fd, b);
}
DEFINE_FN(int, c44_lstat64, lstat64, (const char *p, struct stat64 *b)) {
    return lstat(p, b);
}
DEFINE_FN(ssize_t, c44_sendfile64, sendfile64,
          (int o, int i, off64_t *off, size_t n)) {
    off_t o64 = off ? (off_t)*off : 0;
    ssize_t r = sendfile(o, i, off ? &o64 : NULL, n);
    if (off) *off = o64;
    return r;
}

/* =========================== pthread / runtime ========================= */
/* Android 4.4 bionic has no pthread_condattr_setclock(), so condvars use
 * CLOCK_REALTIME. Modern libc++/Dart sets CLOCK_MONOTONIC and passes absolute
 * monotonic deadlines; silently returning 0 from setclock made every timed
 * wait use the wrong clock and could park the Flutter engine forever.
 * Remember the requested clock and translate absolute deadlines in our
 * pthread_cond_timedwait() wrapper. */
static int c44_cond_clock = CLOCK_REALTIME;

DEFINE_FN(int, c44_pthread_condattr_setclock, pthread_condattr_setclock,
          (pthread_condattr_t *a, clockid_t c)) {
    (void)a;
    if (c != CLOCK_REALTIME && c != CLOCK_MONOTONIC) return EINVAL;
    c44_cond_clock = (int)c;
    return 0;
}

DEFINE_FN(int, c44_pthread_cond_timedwait, pthread_cond_timedwait,
          (pthread_cond_t *c, pthread_mutex_t *m, const struct timespec *abstime)) {
    if (c44_cond_clock != CLOCK_MONOTONIC || abstime == NULL) {
        return pthread_cond_timedwait(c, m, abstime);
    }
    struct timespec now_real, now_mono, converted;
    if (clock_gettime(CLOCK_REALTIME, &now_real) != 0 ||
        clock_gettime(CLOCK_MONOTONIC, &now_mono) != 0) {
        return pthread_cond_timedwait(c, m, abstime);
    }
    time_t sec = abstime->tv_sec - now_mono.tv_sec;
    long nsec = abstime->tv_nsec - now_mono.tv_nsec;
    if (nsec < 0) { sec--; nsec += 1000000000L; }
    converted.tv_sec = now_real.tv_sec + sec;
    converted.tv_nsec = now_real.tv_nsec + nsec;
    if (converted.tv_nsec >= 1000000000L) {
        converted.tv_sec++;
        converted.tv_nsec -= 1000000000L;
    }
    if (converted.tv_sec < now_real.tv_sec) converted = now_real;
    return pthread_cond_timedwait(c, m, &converted);
}
DEFINE_FN(int, c44___cxa_thread_atexit_impl, __cxa_thread_atexit_impl,
          (void (*fn)(void *), void *arg, void *dso)) {
    (void)arg;(void)dso; return atexit((void (*)(void))fn);
}
DEFINE_FN(void, c44_android_set_abort_message, android_set_abort_message, (const char *m)) { (void)m; }
DEFINE_FN(int, c44___ctype_get_mb_cur_max, __ctype_get_mb_cur_max, (void)) { return 1; }
DEFINE_FN(struct cmsghdr *, c44___cmsg_nxthdr, __cmsg_nxthdr, (void *m, void *c)) {
    (void)m;(void)c; return NULL;
}
DEFINE_FN(size_t, c44___read_chk, __read_chk,
          (int fd, void *b, size_t n, size_t bl)) {
    if (n > bl) { errno = EOVERFLOW; return (size_t)-1; }
    return (size_t)read(fd, b, n);
}
DEFINE_FN(int, c44_getpagesize, getpagesize, (void)) { return 4096; }

static unsigned _rs = 1;
DEFINE_FN(int, c44_rand, rand, (void)) {
    _rs = _rs * 1103515245u + 12345u; return (int)((_rs >> 1) & 0x7fffffff);
}
DEFINE_FN(int, c44_sigemptyset, sigemptyset, (sigset_t *s)) {
    if (!s) { errno = EINVAL; return -1; } memset(s, 0, sizeof(sigset_t)); return 0;
}
DEFINE_FN(int, c44_sigfillset, sigfillset, (sigset_t *s)) {
    if (!s) { errno = EINVAL; return -1; } memset(s, 0xff, sizeof(sigset_t)); return 0;
}
DEFINE_FN(int, c44_sigaddset, sigaddset, (sigset_t *s, int sig)) {
    if (!s || sig <= 0 || sig > 1024) { errno = EINVAL; return -1; }
    ((unsigned char *)s)[(sig-1)/8] |= (unsigned char)(1u << ((sig-1)%8)); return 0;
}
DEFINE_FN(int, c44_sigdelset, sigdelset, (sigset_t *s, int sig)) {
    if (!s || sig <= 0 || sig > 1024) { errno = EINVAL; return -1; }
    ((unsigned char *)s)[(sig-1)/8] &= (unsigned char)~(1u << ((sig-1)%8)); return 0;
}
DEFINE_FN(float, c44_strtof, strtof, (const char *s, char **e)) { return (float)strtod(s, e); }

/* =========================== BoringSSL hooks =========================== */
WEAK_FN(void *, c44_OPENSSL_memory_alloc, OPENSSL_memory_alloc, (size_t n)) { return malloc(n); }
WEAK_FN(void, c44_OPENSSL_memory_free, OPENSSL_memory_free, (void *p)) { free(p); }
WEAK_FN(size_t, c44_OPENSSL_memory_get_size, OPENSSL_memory_get_size, (void *p)) { (void)p; return 0; }

/* =========================== AndroidBitmap ============================ */
typedef struct { uint32_t w, h, stride, pixels; int32_t format; } ABInfo;
WEAK_FN(int, c44_AB_getInfo, AndroidBitmap_getInfo, (JNIEnv *e, jobject b, void *i)) {
    (void)e;(void)b;(void)i; return -1;
}
WEAK_FN(int, c44_AB_lockPixels, AndroidBitmap_lockPixels, (JNIEnv *e, jobject b, void **p)) {
    (void)e;(void)b;(void)p; return -1;
}
WEAK_FN(int, c44_AB_unlockPixels, AndroidBitmap_unlockPixels, (JNIEnv *e, jobject b)) {
    (void)e;(void)b; return -1;
}

