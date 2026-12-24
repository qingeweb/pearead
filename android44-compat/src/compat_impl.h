#ifndef C44_COMPAT_IMPL_H
#define C44_COMPAT_IMPL_H

/* Base C / POSIX types only. We deliberately avoid locale.h's newer
 * prototypes by declaring the ones we need ourselves where required. */
#include <stddef.h>
#include <stdint.h>
#include <sys/types.h>

/* Define a function whose C identifier is `impl` but whose exported ELF
 * symbol is `real`. */
#define DEFINE_FN(ret, impl, real, args) \
    ret impl args __asm__(#real); \
    ret impl args

#define WEAK_FN(ret, impl, real, args) \
    __attribute__((weak)) ret impl args __asm__(#real); \
    __attribute__((weak)) ret impl args

/* Pull in system headers for the old (API <=19) functions we call.
 * locale_t and struct stat64 come from these headers (modern prototypes).
 * Our implementations use c44_* C names with asm labels for export, so they
 * never collide with these declarations. */
#include <string.h>
#include <stdlib.h>
#include <stdio.h>
#include <errno.h>
#include <time.h>
#include <wchar.h>
#include <locale.h>
#include <signal.h>
#include <fcntl.h>
#include <unistd.h>
#include <dirent.h>
#include <math.h>
#include <dlfcn.h>
#include <pthread.h>
#include <sys/stat.h>
#include <sys/sendfile.h>
#include <sys/socket.h>
#include <sys/epoll.h>
#include <sys/inotify.h>
#include <sys/syscall.h>
#include <jni.h>

/* bionic 64-bit stat is the same layout used by fstat/lstat/stat on ARM. */
#define stat64 stat

#endif
