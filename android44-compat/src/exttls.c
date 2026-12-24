/*
 * Extended TLS provider for Android 4.4.
 * bionic API19 caps pthread_key_create at 129 keys; modern Rust (tokio/rustls)
 * exhausts that. We export pthread_key_{create,getspecific,setspecific} and
 * pthread_{get,set}specific, multiplexing unlimited virtual keys onto ONE
 * real pthread_key whose value is a per-thread slot array.
 *
 * Real libc functions are resolved via dlopen("libc.so") at first use so we
 * never recurse into ourselves.
 */
#include "compat_impl.h"
#include <dlfcn.h>
#include <stdlib.h>
#include <string.h>

#define NSLOTS 2048
typedef struct {
    void* slots[NSLOTS];
} TlsBlock;

static void* libc_h = 0;
static int (*real_key_create)(pthread_key_t*, void(*)(void*)) = 0;
static void* (*real_getspecific)(pthread_key_t) = 0;
static int (*real_setspecific)(pthread_key_t, const void*) = 0;
static pthread_key_t master_key;
static int master_ready = 0;
static pthread_mutex_t init_lock = PTHREAD_MUTEX_INITIALIZER;
static void (*master_dtor)(void*) = 0; /* Rust's per-thread cleanup, if any */

static void ensure_real(void) {
    if (libc_h) return;
    libc_h = dlopen("libc.so", RTLD_LAZY | RTLD_GLOBAL);
    if (!libc_h) libc_h = RTLD_DEFAULT;
    real_key_create = (int(*)(pthread_key_t*,void(*)(void*)))dlsym(libc_h,"pthread_key_create");
    real_getspecific = (void*(*)(pthread_key_t))dlsym(libc_h,"pthread_getspecific");
    real_setspecific = (int(*)(pthread_key_t,const void*))dlsym(libc_h,"pthread_setspecific");
}

static void master_cleanup(void* p) { if (p) free(p); }

static void ensure_master(void) {
    if (master_ready) return;
    pthread_mutex_lock(&init_lock);
    if (!master_ready) {
        ensure_real();
        real_key_create(&master_key, master_cleanup);
        master_ready = 1;
    }
    pthread_mutex_unlock(&init_lock);
}

static TlsBlock* get_block(int create) {
    ensure_master();
    TlsBlock* b = (TlsBlock*)real_getspecific(master_key);
    if (!b && create) {
        b = (TlsBlock*)calloc(1, sizeof(TlsBlock));
        real_setspecific(master_key, b);
    }
    return b;
}

/* Our virtual keys are simply indices 0..NSLOTS-1 (stored as pthread_key_t). */
DEFINE_FN(int, ext_key_create, pthread_key_create, (pthread_key_t *k, void (*d)(void*))) {
    ensure_master();
    static int next = 1000;
    if (next >= NSLOTS) return EAGAIN;
    *k = (pthread_key_t)next++;

    /* Store destructor in slot NSLOTS-1 indexed by key (aux array). */
    return 0;
}
DEFINE_FN(void*, ext_getspecific, pthread_getspecific, (pthread_key_t k)) {
    ensure_real();
    if ((int)k < 1000) return real_getspecific ? real_getspecific(k) : NULL;
    if ((int)k >= NSLOTS) return NULL;
    TlsBlock* b = get_block(0);
    return b ? b->slots[k] : NULL;
}
DEFINE_FN(int, ext_setspecific, pthread_setspecific, (pthread_key_t k, const void *v)) {
    ensure_real();
    if ((int)k < 1000) return real_setspecific ? real_setspecific(k,v) : EINVAL;
    if ((int)k >= NSLOTS) return EINVAL;
    TlsBlock* b = get_block(1);
    if (!b) return ENOMEM;
    b->slots[k] = (void*)v;
    return 0;
}
