#include <dlfcn.h>
#include <stdio.h>
#include <string.h>
static const char *syms[] = {
"__android_log_buf_write","__android_log_write","__cxa_atexit","__cxa_finalize","__errno","__sF",
"abort","bind","calloc","clock_gettime","close","closedir","connect","deflate","deflateEnd",
"deflateInit2_","dirfd","dl_iterate_phdr","dl_unwind_find_exidx","epoll_create1","epoll_ctl",
"epoll_wait","eventfd","fcntl","fflush","fprintf","free","freeaddrinfo","fstat","fstatat",
"gai_strerror","getaddrinfo","getauxval","getcwd","getenv","getpeername","getrandom","getsockname",
"getsockopt","gettid","inflate","inflateEnd","inflateInit2_","inflateReset2","listen","log2",
"lseek64","malloc","memcmp","mkdir","mmap","munmap","open","opendir","poll","posix_memalign",
"pow","prctl","pthread_atfork","pthread_attr_destroy","pthread_attr_init","pthread_attr_setstacksize",
"pthread_create","pthread_detach","pthread_getspecific","pthread_join","pthread_key_create",
"pthread_key_delete","pthread_mutex_lock","pthread_mutex_unlock","pthread_setspecific","puts",
"read","readdir","readlink","realloc","realpath","recv","rename","sched_getaffinity","sched_yield",
"send","setsockopt","shutdown","socket","stat","strcmp","strerror_r","strlen","syscall","sysconf",
"unlink","write","writev","zlibVersion",NULL};
int main(void){
  void *h = RTLD_DEFAULT;
  int missing=0;
  for(int i=0;syms[i];i++){
    dlerror();
    void *p = dlsym(h, syms[i]);
    if(!p){ printf("MISSING %s\n", syms[i]); missing++; }
  }
  printf("TOTAL_MISSING=%d\n", missing);
  fflush(stdout);
  return 0;
}
