#include <dlfcn.h>
#include <stdio.h>
#include <stdint.h>
#include <string.h>
#include <stdlib.h>
#include <unistd.h>

typedef struct _CObj {
  int type;
  union {
    int32_t i32; int64_t i64; double dbl; const char* str;
    struct { intptr_t length; struct _CObj** values; } arr;
    struct { int type; intptr_t length; const uint8_t* values; } td;
  } v;
} CObj;

typedef struct { const char* name; void* function; } DartApiEntry;
typedef struct { intptr_t major; intptr_t minor; DartApiEntry* functions; } DartApi;

static volatile int g_got=0;
static int my_post(int64_t port, CObj* obj){
  printf("[post] port=%lld type=%d\n",(long long)port,obj?obj->type:-1);
  if(obj){
    if(obj->type==5 && obj->v.str) printf("  str=%s\n",obj->v.str);
    if(obj->type==7){ printf("  typed len=%d data=", (int)obj->v.td.length);
      for(intptr_t i=0;i<obj->v.td.length && i<300;i++) printf("%02x",obj->v.td.values[i]);
      printf("\n"); }
  }
  fflush(stdout); g_got=1; return 1;
}
// stub dart api functions FRB may call
static void* stub_handle(void){ static int dummy=0x1234; return &dummy; }
static int stub_post_int(int64_t p, int64_t m){ printf("[stub_post_int] %lld\n",(long long)m); return 1; }
static void* stub_new_string(const char* s){ printf("[stub_new_string] %s\n", s? s:"(null)"); return stub_handle(); }
static int stub_is_error(void* h){ return 0; }

int main(int argc,char**argv){
  int major = argc>1?atoi(argv[1]):2;
  dlopen("/data/local/tmp/libc44compat.so", RTLD_NOW|RTLD_GLOBAL);
  dlopen("/data/local/tmp/libc44corecompat.so", RTLD_NOW|RTLD_GLOBAL);
  dlopen("libz.so", RTLD_LAZY|RTLD_GLOBAL); dlopen("liblog.so", RTLD_LAZY|RTLD_GLOBAL); dlopen("libm.so", RTLD_LAZY|RTLD_GLOBAL);
  void *h=dlopen("/data/local/tmp/libfqapi_core.so",RTLD_NOW|RTLD_GLOBAL);
  if(!h){printf("CORE_FAIL %s\n",dlerror());return 1;}
  printf("CORE_OK major=%d\n",major); fflush(stdout);

  // build DartApi function table
  DartApiEntry entries[]={
    {"Dart_PostCObject",(void*)my_post},
    {"Dart_PostInteger",(void*)stub_post_int},
    {"Dart_NewString",(void*)stub_new_string},
    {"Dart_IsError",(void*)stub_is_error},
    {"Dart_IsApiError",(void*)stub_is_error},
    {"Dart_NewApiError",(void*)stub_new_string},
    {NULL,NULL}
  };
  DartApi api={major,7,entries};

  intptr_t (*initdl)(void*) = (intptr_t(*)(void*))dlsym(h,"frb_init_frb_dart_api_dl");
  void (*store_post)(void*) = (void(*)(void*))dlsym(h,"store_dart_post_cobject");
  void (*disp)(int32_t,int64_t,uint8_t*,int32_t,int32_t) = (void(*)(int32_t,int64_t,uint8_t*,int32_t,int32_t))dlsym(h,"frb_pde_ffi_dispatcher_primary");
  uint8_t* (*vec_new)(int32_t) = (uint8_t*(*)(int32_t))dlsym(h,"frb_rust_vec_u8_new");
  void (*vec_free)(uint8_t*,int32_t)=(void(*)(uint8_t*,int32_t))dlsym(h,"frb_rust_vec_u8_free");

  printf("initdl=%d\n",(int)initdl(&api)); fflush(stdout);
  store_post((void*)my_post);
  printf("registered\n"); fflush(stdout);

  uint8_t* buf=vec_new(64);
  disp(9, 999, buf, 64, 0);
  printf("dispatched\n"); fflush(stdout);
  for(int i=0;i<30 && !g_got;i++) usleep(100000);
  printf("g_got=%d\n",g_got); fflush(stdout);
  vec_free(buf,64);
  return 0;
}
