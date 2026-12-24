#include <unistd.h>
#include <stdio.h>
static int n=0;
void abort(void){
  n++;
  char m[64]; int k=snprintf(m,sizeof(m),"ABORT_HOOK #%d\n",n); write(2,m,k);
  if(n>20) _exit(99);
  /* deliberately return instead of terminating */
}
