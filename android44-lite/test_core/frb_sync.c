#include <dlfcn.h>
#include <stdio.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
typedef struct { uint8_t* ptr; int32_t len; } WireSse;
int main(int argc,char**argv){
  int fid = argc>1?atoi(argv[1]):9;
  dlopen("/data/local/tmp/libc44compat.so",RTLD_NOW|RTLD_GLOBAL);
  dlopen("/data/local/tmp/libc44corecompat.so",RTLD_NOW|RTLD_GLOBAL);
  dlopen("libz.so",RTLD_LAZY|RTLD_GLOBAL); dlopen("liblog.so",RTLD_LAZY|RTLD_GLOBAL); dlopen("libm.so",RTLD_LAZY|RTLD_GLOBAL);
  void*h=dlopen("/data/local/tmp/libfqapi_core.so",RTLD_NOW|RTLD_GLOBAL);
  if(!h){printf("CORE_FAIL %s\n",dlerror());return 1;}
  printf("CORE_OK fid=%d\n",fid); fflush(stdout);
  WireSse (*dsync)(int32_t,uint8_t*,int32_t,int32_t)=(WireSse(*)(int32_t,uint8_t*,int32_t,int32_t))dlsym(h,"frb_pde_ffi_dispatcher_sync");
  uint8_t* (*vnew)(int32_t)=(uint8_t*(*)(int32_t))dlsym(h,"frb_rust_vec_u8_new");
  void (*vfree)(uint8_t*,int32_t)=(void(*)(uint8_t*,int32_t))dlsym(h,"frb_rust_vec_u8_free");
  void (*sfree)(WireSse)=(void(*)(WireSse))dlsym(h,"frb_free_wire_sync_rust2dart_sse");
  printf("syms dsync=%p vnew=%p sfree=%p\n",dsync,vnew,sfree); fflush(stdout);
  uint8_t* buf=vnew(64);
  WireSse r = dsync(fid, buf, 64, 0);
  printf("dsync returned ptr=%p len=%d\n",r.ptr,r.len); fflush(stdout);
  if(r.ptr && r.len>0){
    printf("data hex: ");
    for(int i=0;i<r.len && i<200;i++) printf("%02x",r.ptr[i]);
    printf("\n");
    printf("data str: %.*s\n",r.len,r.ptr);
  }
  if(sfree) sfree(r);
  vfree(buf,64);
  printf("DONE\n"); fflush(stdout);
  return 0;
}
