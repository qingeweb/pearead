#include <dlfcn.h>
#include <stdio.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <stdlib.h>

typedef struct _CObj { int type; union { int32_t i32; int64_t i64; double dbl; const char* str;
  struct{intptr_t length; struct _CObj** values;} arr;
  struct{int type; intptr_t length; const uint8_t* values;} td; } v; } CObj;
typedef struct { const char* name; void* function; } DartApiEntry;
typedef struct { intptr_t major, minor; DartApiEntry* functions; } DartApi;

static int dummy=0x1234;
static void* H(void){ return &dummy; }
static int i0(void){ return 0; }
static int ipost(int64_t p, CObj* o){
  printf("[POST] port=%lld type=%d\n",(long long)p,o?o->type:-1);
  if(o){ if(o->type==5&&o->v.str) printf("  str=%s\n",o->v.str);
    if(o->type==7){ printf("  typed len=%d: ",(int)o->v.td.length); for(intptr_t i=0;i<o->v.td.length&&i<400;i++)printf("%02x",o->v.td.values[i]); printf("\n"); }
    if(o->type==6){ printf("  arr len=%d\n",(int)o->v.arr.length); for(intptr_t i=0;i<o->v.arr.length&&i<6;i++) if(o->v.arr.values[i]) printf("    [%d] type=%d\n",(int)i,o->v.arr.values[i]->type); }
  }
  fflush(stdout); return 1;
}
static void vvoid(void){}
static void* sH(const char* s){ printf("[NewX] %s\n",s?s:"(null)"); return H(); }
static const char* gerr(void* h){ return "ok"; }
static int64_t postint(int64_t p,int64_t v){ printf("[postint] %lld\n",(long long)v); return 1; }

int main(int argc,char**argv){
  int major=argc>1?atoi(argv[1]):2;
  int fid=argc>2?atoi(argv[2]):9;
  dlopen("/data/local/tmp/libc44compat.so",RTLD_NOW|RTLD_GLOBAL);
  dlopen("/data/local/tmp/libc44corecompat.so",RTLD_NOW|RTLD_GLOBAL);
  dlopen("libz.so",RTLD_LAZY|RTLD_GLOBAL); dlopen("liblog.so",RTLD_LAZY|RTLD_GLOBAL); dlopen("libm.so",RTLD_LAZY|RTLD_GLOBAL);
  void*h=dlopen("/data/local/tmp/libfqapi_core.so",RTLD_NOW|RTLD_GLOBAL);
  if(!h){printf("CORE_FAIL %s\n",dlerror());return 1;}
  printf("CORE_OK major=%d fid=%d\n",major,fid); fflush(stdout);
  DartApiEntry E[]={
    {"Dart_PostCObject",(void*)ipost},{"Dart_PostInteger",(void*)postint},
    {"Dart_IsError",(void*)i0},{"Dart_IsApiError",(void*)i0},{"Dart_IsUnhandledExceptionError",(void*)i0},
    {"Dart_IsCompilationError",(void*)i0},{"Dart_IsFatalError",(void*)i0},{"Dart_GetError",(void*)gerr},
    {"Dart_ErrorHasException",(void*)i0},{"Dart_ErrorGetException",(void*)H},{"Dart_ErrorGetStackTrace",(void*)H},
    {"Dart_NewApiError",(void*)sH},{"Dart_NewCompilationError",(void*)sH},{"Dart_NewUnhandledExceptionError",(void*)H},
    {"Dart_PropagateError",(void*)vvoid},
    {"Dart_HandleFromPersistent",(void*)H},{"Dart_HandleFromWeakPersistent",(void*)H},
    {"Dart_NewPersistentHandle",(void*)H},{"Dart_SetPersistentHandle",(void*)vvoid},{"Dart_DeletePersistentHandle",(void*)vvoid},
    {"Dart_NewWeakPersistentHandle",(void*)H},{"Dart_DeleteWeakPersistentHandle",(void*)vvoid},
    {"Dart_NewFinalizableHandle",(void*)H},{"Dart_DeleteFinalizableHandle",(void*)vvoid},
    {"Dart_CurrentIsolate",(void*)H},{"Dart_ExitIsolate",(void*)vvoid},{"Dart_EnterIsolate",(void*)vvoid},
    {"Dart_GetMainPortId",(void*)H},{"Dart_Post",(void*)postint},{"Dart_NewSendPort",(void*)H},
    {"Dart_SendPortGetId",(void*)i0},{"Dart_GetCurrentThreadOwnsIsolate",(void*)i0},
    {"Dart_EnterScope",(void*)vvoid},{"Dart_ExitScope",(void*)vvoid},
    {"Dart_IsNull",(void*)i0},{"Dart_Null",(void*)H},
    {"Dart_NewNativePort",(void*)H},{"Dart_NewConcurrentNativePort",(void*)H},{"Dart_CloseNativePort",(void*)i0},
    {"Dart_NewSendPortEx",(void*)H},{"Dart_SendPortGetIdEx",(void*)i0},
    {"Dart_UpdateExternalSize",(void*)vvoid},{"Dart_UpdateFinalizableExternalSize",(void*)vvoid},
    {NULL,NULL}
  };
  DartApi api={major,7,E};
  intptr_t (*initdl)(void*)=(intptr_t(*)(void*))dlsym(h,"frb_init_frb_dart_api_dl");
  void (*store)(void*)=(void(*)(void*))dlsym(h,"store_dart_post_cobject");
  void (*disp)(int32_t,int64_t,uint8_t*,int32_t,int32_t)=(void(*)(int32_t,int64_t,uint8_t*,int32_t,int32_t))dlsym(h,"frb_pde_ffi_dispatcher_primary");
  typedef struct{uint8_t* ptr; int32_t len;} WS;
  WS (*dsync)(int32_t,uint8_t*,int32_t,int32_t)=(WS(*)(int32_t,uint8_t*,int32_t,int32_t))dlsym(h,"frb_pde_ffi_dispatcher_sync");
  uint8_t* (*vnew)(int32_t)=(uint8_t*(*)(int32_t))dlsym(h,"frb_rust_vec_u8_new");
  printf("initdl=%d\n",(int)initdl(&api)); fflush(stdout);
  store((void*)ipost);
  uint8_t* buf=vnew(64);
  if(argc>3 && strcmp(argv[3],"sync")==0){
    printf("SYNC dispatch fid=%d...\n",fid); fflush(stdout);
    WS r=dsync(fid, buf, 64, 0);
    printf("SYNC returned ptr=%p len=%d\n",r.ptr,r.len); fflush(stdout);
    if(r.ptr&&r.len>0){ printf("SSE: %.*s\n",r.len,r.ptr); for(int i=0;i<r.len&&i<100;i++)printf("%02x",r.ptr[i]);printf("\n"); }
  } else {
    printf("dispatching...\n"); fflush(stdout);
    disp(fid, 777, buf, 64, 0);
    printf("dispatched, waiting\n"); fflush(stdout);
    usleep(2000000);
  }
  printf("done\n"); fflush(stdout);
  return 0;
}
