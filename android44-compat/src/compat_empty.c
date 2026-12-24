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

    *s += k;
    return k;
}
    *s += k;
    return k;
}

/* ======================== socket / file syscalls ======================= */
    if (fl & O_NONBLOCK) { fcntl(p[0], F_SETFL, O_NONBLOCK); fcntl(p[1], F_SETFL, O_NONBLOCK); }
    return 0;
}
/* fstat64/lstat64/stat64 exist on 4.4; do NOT shadow them. */

/* =========================== pthread / runtime ========================= */
    return (size_t)read(fd, b, n);
}

    ((unsigned char *)s)[(sig-1)/8] |= (unsigned char)(1u << ((sig-1)%8)); return 0;
}
    ((unsigned char *)s)[(sig-1)/8] &= (unsigned char)~(1u << ((sig-1)%8)); return 0;
}

/* =========================== BoringSSL hooks =========================== */

/* =========================== AndroidBitmap ============================ */
typedef struct { uint32_t w, h, stride, pixels; int32_t format; } ABInfo;
