#include <dlfcn.h>
#include <stdio.h>
#include <stdint.h>
#include <unistd.h>
int main(int argc, char** argv){
  int mode = argc>1 ? atoi(argv[1]) : 0;
  dlopen("/data/local/tmp/libc44compat.so", RTLD_NOW|RTLD_GLOBAL);
  dlopen("/data/local/tmp/libc44corecompat.so", RTLD_NOW|RTLD_GLOBAL);
  dlopen("libz.so", RTLD_LAZY|RTLD_GLOBAL);
  dlopen("liblog.so", RTLD_LAZY|RTLD_GLOBAL);
  dlopen("libm.so", RTLD_LAZY|RTLD_GLOBAL);
  void *h = dlopen("/data/local/tmp/libfqapi_core.so", RTLD_NOW|RTLD_GLOBAL);
  if(!h){ printf("CORE_FAIL %s\n",dlerror()); return 1; }
  printf("CORE_OK mode=%d\n",mode); fflush(stdout);
  int32_t (*hash)(void) = (int32_t(*)(void))dlsym(h,"frb_get_rust_content_hash");
  intptr_t (*initdl)(void*) = (intptr_t(*)(void*))dlsym(h,"frb_init_frb_dart_api_dl");
  if(mode==1){ printf("call hash...\n"); fflush(stdout); printf("hash=%d\n",hash()); fflush(stdout); }
  if(mode==2){ printf("call initdl(NULL)...\n"); fflush(stdout); printf("initdl=%d\n",(int)initdl(NULL)); fflush(stdout); printf("then hash=%d\n",hash()); fflush(stdout); }
  printf("DONE\n"); fflush(stdout);
  return 0;
}
