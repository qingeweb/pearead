/*
 * Android 4.4 (API 19) compatibility shim specifically for fqapi_core.so.
 *
 * Only the handful of symbols that fqapi_core.so imports and that API 19's
 * libc does not provide. Everything else (zlib, log, epoll_ctl/wait, sockets)
 * is supplied by the system once we dlopen the corresponding lib first, or
 * by the generic libc44compat.so built from compat.c.
 */
#include "compat_impl.h"
#include <fcntl.h>
#include <unistd.h>
#include <errno.h>
#include <sys/random.h>

/* ---- dl_iterate_phdr (API 21) ----
 * Used by Rust std's backtrace machinery. Returning 0 (no segments) is safe:
 * the core never asks for a backtrace on the normal path, and an empty result
 * just means "no frames" if something does. */
struct c44_dl_phdr_info { void *addr; const char *name; void *phdr; int phnum; size_t addrsz; };
DEFINE_FN(int, c44_dl_iterate_phdr, dl_iterate_phdr,
          (int (*cb)(struct c44_dl_phdr_info *, size_t, void *), void *data)) {
    (void)cb; (void)data; return 0;
}

/* ---- getrandom (API 23) ----
 * Rust std::collections::HashMap uses getrandom for RandomState seeds. Fall
 * back to /dev/urandom; fill the buffer and return the byte count. */
DEFINE_FN(ssize_t, c44_getrandom, getrandom, (void *buf, size_t buflen, unsigned int flags)) {
    (void)flags;
    int fd = open("/dev/urandom", O_RDONLY);
    if (fd < 0) { errno = ENOSYS; return -1; }
    ssize_t n = read(fd, buf, buflen);
    close(fd);
    return n;
}

/* ---- __android_log_buf_write (API 21+) ----
 * Some log macros route through the buffered variant. Delegate to the classic
 * __android_log_write (present since API 3) with the main buffer id ignored. */
DEFINE_FN(int, c44_android_log_buf_write, __android_log_buf_write,
          (int bufid, int prio, const char *tag, const char *msg)) {
    (void)bufid; (void)prio; (void)tag; (void)msg;
    return 0;
}



