#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

/* Extended TLS: emulate unlimited pthread keys on top of ONE real key.
 * Each thread gets a slots array; our "keys" are indices into it. */
#define NSLOTS 4096
typedef struct { void* slots[NSLOTS]; unsigned char used[NSLOTS]; } TlsBlock;

static pthread_key_t real_key;
static pthread_once_t once = PTHREAD_ONCE_INIT;
static void (*real_dtor)(void*) = 0;

/* real pthread functions via RTLD_NEXT */
extern int __real_pthread_key_create(pthread_key_t*, void(*)(void*)) __asm__("pthread_key_create");
