/* Minimal dlopen harness to reproduce the Android 4.4 linker crash without
 * reinstalling the whole APK. Compile for armv7 API 19 and run on device as:
 *   LD_LIBRARY_PATH=/data/app-lib/pearead.app-1 /data/local/tmp/test_dlopen \
 *       /data/app-lib/pearead.app-1/libflutter.so
 */
#include <dlfcn.h>
#include <stdio.h>
#include <string.h>

int main(int argc, char **argv) {
    if (argc < 2) {
        fprintf(stderr, "usage: %s <lib.so>\n", argv[0]);
        return 2;
    }
    fprintf(stderr, "[test_dlopen] opening %s\n", argv[1]);
    void *h = dlopen(argv[1], RTLD_NOW);
    if (!h) {
        fprintf(stderr, "[test_dlopen] FAILED: %s\n", dlerror());
        return 1;
    }
    fprintf(stderr, "[test_dlopen] OK handle=%p\n", h);
    dlclose(h);
    return 0;
}
