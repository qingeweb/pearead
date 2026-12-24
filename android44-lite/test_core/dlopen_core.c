#include <dlfcn.h>
#include <stdio.h>
int main(void){
  void *c1 = dlopen("/data/local/tmp/libc44compat.so", RTLD_NOW|RTLD_GLOBAL);
  printf("compat1=%p %s\n", c1, c1?"":dlerror()); fflush(stdout);
  void *c2 = dlopen("/data/local/tmp/libc44corecompat.so", RTLD_NOW|RTLD_GLOBAL);
  printf("compat2=%p %s\n", c2, c2?"":dlerror()); fflush(stdout);
  void *z = dlopen("libz.so", RTLD_LAZY|RTLD_GLOBAL);
  printf("libz=%p\n", z); fflush(stdout);
  void *l = dlopen("liblog.so", RTLD_LAZY|RTLD_GLOBAL);
  printf("liblog=%p\n", l); fflush(stdout);
  void *m = dlopen("libm.so", RTLD_LAZY|RTLD_GLOBAL);
  printf("libm=%p\n", m); fflush(stdout);
  void *h = dlopen("/data/local/tmp/libfqapi_core.so", RTLD_NOW|RTLD_GLOBAL);
  if(!h){ printf("CORE_FAIL: %s\n", dlerror()); fflush(stdout); return 1; }
  printf("CORE_OK handle=%p\n", h); fflush(stdout);
  void *s = dlsym(h, "frb_get_rust_content_hash");
  printf("sym hash=%p\n", s); fflush(stdout);
  void *d = dlsym(h, "frb_pde_ffi_dispatcher_sync");
  printf("sym dispatcher_sync=%p\n", d); fflush(stdout);
  void *sc = dlsym(h, "store_dart_post_cobject");
  printf("sym store_post_cobject=%p\n", sc); fflush(stdout);
  dlclose(h);
  printf("DONE\n"); fflush(stdout);
  return 0;
}
