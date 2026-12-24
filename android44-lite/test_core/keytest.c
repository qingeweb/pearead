#include <pthread.h>
#include <stdio.h>
int main(void){
  pthread_key_t k; int n=0,r=0;
  while((r=pthread_key_create(&k,0))==0){ n++; if(n>5000)break; }
  printf("pthread_key_create succeeded %d times, then err=%d\n",n,r);
  fflush(stdout);
  return 0;
}
