#include <pthread.h>
#include <stdio.h>
#include <dlfcn.h>
static void dtor(void*p){}
int main(void){
  // 加载扩展 TLS 库（RTLD_GLOBAL，使其 pthread_* 符号覆盖系统）
  void*h=dlopen("/data/local/tmp/libexttls.so",RTLD_NOW|RTLD_GLOBAL);
  if(!h){printf("dlopen fail %s\n",dlerror());return 1;}
  printf("exttls loaded\n");
  pthread_key_t keys[600]; int n=0,ok=1;
  for(int i=0;i<600;i++){
    if(pthread_key_create(&keys[i],dtor)!=0){printf("key_create FAIL at %d\n",i);ok=0;break;}
    n++;
  }
  printf("created %d keys\n",n);
  if(ok){
    // 测试 get/set
    for(int i=0;i<n;i++) pthread_setspecific(keys[i],(void*)(long)(i+1));
    int bad=0;
    for(int i=0;i<n;i++) if((long)pthread_getspecific(keys[i])!=i+1) bad++;
    printf("get/set mismatch=%d\n",bad);
  }
  return 0;
}
