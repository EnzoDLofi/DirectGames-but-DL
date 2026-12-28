// ns PROGRAM... : runs it in mounts of its own, where /proc is a new one with Linux' usual settings. Nothing outside changes, or it stops.
#define _GNU_SOURCE
#include <sched.h>
#include <stdio.h>
#include <string.h>
#include <sys/mount.h>
#include <unistd.h>
static int shared(void){ FILE *f=fopen("/proc/self/mountinfo","r"); char l[2000]; int n=0; if(!f) return -1; while(fgets(l,sizeof l,f)) if(strstr(l," shared:")||strstr(l," master:")) n++; fclose(f); return n; }
int main(int c,char**v){
 if(c<2) return 2;
 if(unshare(CLONE_NEWNS)){ perror("unshare"); return 3; }
 if(mount(0,"/",0,MS_REC|MS_PRIVATE,0)){ perror("private"); return 4; }
 int n=shared(); if(n){ fprintf(stderr,"still shared: %d, stopped\n",n); return 5; }
 if(umount2("/proc",MNT_DETACH)){ perror("umount"); return 6; }
 if(mount("proc","/proc","proc",MS_NOSUID|MS_NODEV|MS_NOEXEC,0)){ perror("proc"); return 7; }
 execvp(v[1],v+1); perror("exec"); return 8; }
