#include <dlfcn.h>
#include <stdio.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>

// Dart CObject (subset)
typedef enum { kNull=0,kBool,kInt32,kInt64,kDouble,kString,kArray,kTypedData,kExtTypedData } CObjType;
typedef struct _CObj {
  int type;
  union {
    int32_t i32; int64_t i64; double dbl; const char* str;
    struct { intptr_t length; struct _CObj** values; } arr;
    struct { int type; intptr_t length; const uint8_t* values; } td;
  } v;
} CObj;

typedef void (*PostFn)(int64_t port, CObj* obj);
static volatile int g_got = 0;
static CObj g_obj;
static int64_t g_port = 0;

// our dart_post_cobject replacement
static void my_post(int64_t port, CObj* obj){
  g_port = port;
  g_got = 1;
  if(obj){
    g_obj = *obj;
    printf("[post] port=%lld type=%d\n",(long long)port,obj->type);
    if(obj->type==kString && obj->v.str) printf("[post] string=%s\n",obj->v.str);
    if(obj->type==kTypedData){ printf("[post] typed len=%d\n",(int)obj->v.td.length);
      for(intptr_t i=0;i<obj->v.td.length && i<200;i++) printf("%02x",obj->v.td.values[i]);
      printf("\n");
    }
    if(obj->type==kArray){ printf("[post] array len=%d\n",(int)obj->v.arr.length);
      for(intptr_t i=0;i<obj->v.arr.length && i<8;i++) if(obj->v.arr.values[i]) printf("  elem[%d] type=%d\n",(int)i,obj->v.arr.values[i]->type);
    }
  } else printf("[post] obj=NULL\n");
  fflush(stdout);
}

int main(void){
  // load compat first (RTLD_GLOBAL)
  dlopen("/data/local/tmp/libc44compat.so", RTLD_NOW|RTLD_GLOBAL);
  dlopen("/data/local/tmp/libc44corecompat.so", RTLD_NOW|RTLD_GLOBAL);
  dlopen("libz.so", RTLD_LAZY|RTLD_GLOBAL);
  dlopen("liblog.so", RTLD_LAZY|RTLD_GLOBAL);
  dlopen("libm.so", RTLD_LAZY|RTLD_GLOBAL);
  void *h = dlopen("/data/local/tmp/libfqapi_core.so", RTLD_NOW|RTLD_GLOBAL);
  if(!h){ printf("CORE_FAIL %s\n",dlerror()); return 1; }
  printf("CORE_OK\n"); fflush(stdout);

  void (*store_post)(void*) = (void(*)(void*))dlsym(h,"store_dart_post_cobject");
  void (*disp_primary)(int32_t,int64_t,uint8_t*,int32_t,int32_t) = (void(*)(int32_t,int64_t,uint8_t*,int32_t,int32_t))dlsym(h,"frb_pde_ffi_dispatcher_primary");
  uint8_t* (*vec_new)(int32_t) = (uint8_t* (*)(int32_t))dlsym(h,"frb_rust_vec_u8_new");
  void (*vec_free)(uint8_t*,int32_t) = (void(*)(uint8_t*,int32_t))dlsym(h,"frb_rust_vec_u8_free");
  printf("syms store=%p disp=%p vec_new=%p vec_free=%p\n",store_post,disp_primary,vec_new,vec_free); fflush(stdout);

  store_post((void*)my_post);
  printf("post registered\n"); fflush(stdout);

  // funcId 9 = version, no args -> empty SSE buffer
  uint8_t* buf = vec_new(64);
  int32_t cap=64;
  // no args encoded, dataLen=0
  int64_t port = 12345;
  disp_primary(9, port, buf, cap, 0);
  printf("dispatched, waiting callback...\n"); fflush(stdout);

  for(int i=0;i<50 && !g_got;i++) usleep(100000); // 5s
  printf("g_got=%d\n", g_got); fflush(stdout);
  vec_free(buf,cap);
  return 0;
}
