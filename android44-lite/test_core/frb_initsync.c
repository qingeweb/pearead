#include <dlfcn.h>
#include <stdio.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>
#include <stdlib.h>
#include <sys/socket.h>
#include <netinet/in.h>
#include <arpa/inet.h>
#include <sys/wait.h>

typedef struct _CObj { int type; union { int32_t i32; int64_t i64; double dbl; const char* str;
  struct{intptr_t length; struct _CObj** values;} arr;
  struct{int type; intptr_t length; const uint8_t* values;} td; } v; } CObj;
typedef struct { const char* name; void* function; } DartApiEntry;
typedef struct { intptr_t major, minor; DartApiEntry* functions; } DartApi;

static int dummy=0x1234; static void* H(void){return &dummy;} static int i0(void){return 0;}
static void vv(void){} static const char* gerr(void*h){return "ok";}
static int post(int64_t p,CObj*o){ printf("[POST] type=%d\n",o?o->type:-1);
  if(o){if(o->type==5&&o->v.str)printf("  str=%s\n",o->v.str); if(o->type==7){printf("  typed len=%d: ",(int)o->v.td.length);for(intptr_t i=0;i<o->v.td.length&&i<300;i++)printf("%02x",o->v.td.values[i]);printf("\n");}}
  fflush(stdout); return 1;}
static int64_t postint(int64_t p,int64_t v){return 1;} static void* sH(const char*s){return H();}


// SSE encode helpers
static uint8_t buf[4096]; static int bp=0;
static void w32(int32_t v){ memcpy(buf+bp,&v,4); bp+=4; }
static void w16(int16_t v){ memcpy(buf+bp,&v,2); bp+=2; }
static void w8(uint8_t v){ buf[bp++]=v; }
static void wstr(const char* s){ int n=strlen(s); w32(n); memcpy(buf+bp,s,n); bp+=n; }

static int port_open(int port){
  int fd=socket(AF_INET,SOCK_STREAM,0); if(fd<0)return 0;
  struct sockaddr_in a; memset(&a,0,sizeof(a)); a.sin_family=AF_INET; a.sin_port=htons(port);
  a.sin_addr.s_addr=inet_addr("127.0.0.1");
  int r=connect(fd,(struct sockaddr*)&a,sizeof(a)); close(fd); return r==0;
}

int main(void){
  dlopen("/data/local/tmp/libc44compat.so",RTLD_NOW|RTLD_GLOBAL);
  dlopen("/data/local/tmp/libc44corecompat.so",RTLD_NOW|RTLD_GLOBAL);
  dlopen("libz.so",RTLD_LAZY|RTLD_GLOBAL); dlopen("liblog.so",RTLD_LAZY|RTLD_GLOBAL); dlopen("libm.so",RTLD_LAZY|RTLD_GLOBAL);
  void*h=dlopen("/data/local/tmp/libfqapi_core.so",RTLD_NOW|RTLD_GLOBAL);
  if(!h){printf("CORE_FAIL %s\n",dlerror());return 1;}
  printf("CORE_OK\n"); fflush(stdout);
  DartApiEntry E[]={
    {"Dart_PostCObject",(void*)post},{"Dart_PostInteger",(void*)postint},
    {"Dart_IsError",(void*)i0},{"Dart_IsApiError",(void*)i0},{"Dart_IsUnhandledExceptionError",(void*)i0},
    {"Dart_IsCompilationError",(void*)i0},{"Dart_IsFatalError",(void*)i0},{"Dart_GetError",(void*)gerr},
    {"Dart_ErrorHasException",(void*)i0},{"Dart_ErrorGetException",(void*)H},{"Dart_ErrorGetStackTrace",(void*)H},
    {"Dart_NewApiError",(void*)sH},{"Dart_NewCompilationError",(void*)sH},{"Dart_NewUnhandledExceptionError",(void*)H},
    {"Dart_PropagateError",(void*)vv},{"Dart_HandleFromPersistent",(void*)H},{"Dart_HandleFromWeakPersistent",(void*)H},
    {"Dart_NewPersistentHandle",(void*)H},{"Dart_SetPersistentHandle",(void*)vv},{"Dart_DeletePersistentHandle",(void*)vv},
    {"Dart_NewWeakPersistentHandle",(void*)H},{"Dart_DeleteWeakPersistentHandle",(void*)vv},
    {"Dart_NewFinalizableHandle",(void*)H},{"Dart_DeleteFinalizableHandle",(void*)vv},
    {"Dart_CurrentIsolate",(void*)H},{"Dart_ExitIsolate",(void*)vv},{"Dart_EnterIsolate",(void*)vv},
    {"Dart_GetMainPortId",(void*)H},{"Dart_Post",(void*)postint},{"Dart_NewSendPort",(void*)H},
    {"Dart_NewSendPortEx",(void*)H},{"Dart_SendPortGetId",(void*)i0},{"Dart_SendPortGetIdEx",(void*)i0},
    {"Dart_GetCurrentThreadOwnsIsolate",(void*)i0},{"Dart_EnterScope",(void*)vv},{"Dart_ExitScope",(void*)vv},
    {"Dart_IsNull",(void*)i0},{"Dart_Null",(void*)H},
    {"Dart_NewNativePort",(void*)H},{"Dart_NewConcurrentNativePort",(void*)H},{"Dart_CloseNativePort",(void*)i0},
    {"Dart_UpdateExternalSize",(void*)vv},{"Dart_UpdateFinalizableExternalSize",(void*)vv},
    {NULL,NULL}
  };
  DartApi api={2,7,E};
  intptr_t(*initdl)(void*)=(intptr_t(*)(void*))dlsym(h,"frb_init_frb_dart_api_dl");
  void(*store)(void*)=(void(*)(void*))dlsym(h,"store_dart_post_cobject");
  void(*disp)(int32_t,int64_t,uint8_t*,int32_t,int32_t)=(void(*)(int32_t,int64_t,uint8_t*,int32_t,int32_t))dlsym(h,"frb_pde_ffi_dispatcher_primary");
  uint8_t*(*vnew)(int32_t)=(uint8_t*(*)(int32_t))dlsym(h,"frb_rust_vec_u8_new");
  typedef struct{uint8_t* ptr; int32_t len;} WS;
  WS (*dsync)(int32_t,uint8_t*,int32_t,int32_t)=(WS(*)(int32_t,uint8_t*,int32_t,int32_t))dlsym(h,"frb_pde_ffi_dispatcher_sync");
  printf("initdl=%d fnaddr=%p\n",(int)initdl(&api),(void*)initdl); fflush(stdout);
  store((void*)post);

  // build init SSE args (funcId=3)
  bp=0;
  wstr("/data/local/tmp/corecfg/config.json");
  wstr("/data/local/tmp/corecfg/pool.json");
  wstr("/data/local/tmp/corecfg/filter.json");
  wstr("/data/local/tmp/corecfg/runtime");
  w16(18921);
  w8(1); // lanShare
  wstr(""); // mockUpstreamOrigin
  printf("SSE len=%d\n",bp); fflush(stdout);

  uint8_t* vec=vnew(8192); memcpy(vec,buf,bp);
  pid_t pid=fork();
  if(pid==0){
    // child: call dispatcher (may crash, fine)
    printf("[child] calling init SYNC dispatcher...\n"); fflush(stdout);
    WS r=dsync(3, vec, 8192, bp);
    printf("[child] sync returned ptr=%p len=%d\n",r.ptr,r.len); fflush(stdout);
    while(1) usleep(500000); // stay alive if survived
  }
  // parent: watch port
  printf("[parent] child pid=%d, watching port...\n",pid); fflush(stdout);
  for(int i=0;i<24;i++){
    usleep(500000);
    if(port_open(18921)){ printf("PORT 18921 OPEN at iteration %d !!!\n",i); fflush(stdout); break; }
  }
  printf("final port_open=%d\n",port_open(18921)); fflush(stdout);
  // check child status
  int st; waitpid(pid,&st,WNOHANG);
  printf("child status=%d (WIFEXITED=%d WIFSIGNALED=%d)\n",st,WIFEXITED(st),WIFSIGNALED(st)); fflush(stdout);
  return 0;
}
