#include "lifted_prelude.h"
#include <csetjmp>
#include <unordered_map>
static std::unordered_map<uint32_t,int> pops;
extern "C" void setpop(uint32_t a,int n){pops[a]=n;}
#include <csignal>
#include <sys/time.h>
uint8_t* fzmem; uint8_t* fzimg; long fzsteps; static sigjmp_buf jb; static int why;
uint32_t ra3_stub_tolower=0xdeadbee1, g_eflags_hi=0;
void fzstop(){why=1;siglongjmp(jb,1);}
static void alrm(int){why=2;siglongjmp(jb,1);}
struct Eff{uint32_t eax; double st; uint32_t xm[8]; uint32_t xv[8][4];};
extern "C" { Eff eff[64]; uint32_t calls[64]; int ncall; }
void stub(CPU*c,uint32_t a){ if(ncall>=64) fzstop(); Eff&e=eff[ncall]; calls[ncall++]=a; c->r[0]=e.eax; {auto it=pops.find(a); c->r[4]+=4+(it==pops.end()?0:it->second);} fpush(c,e.st);
 for(int i=0;i<8;i++) if(e.xm[i]) memcpy(&c->xmm[i],e.xv[i],16); }
#define X(a) void real_##a(CPU*);
#include "tab.inc"
#undef X
struct E{uint32_t a;void(*f)(CPU*);}; static E tab[]={
#define X(a) {0x##a##u,real_##a},
#include "tab.inc"
};
extern "C" int run(uint32_t a, uint8_t* m, uint8_t* img, uint32_t* r, uint32_t* x, double* st, int fcw){
 fzmem=m;fzimg=img; void(*f)(CPU*)=0; int lo=0,hi=sizeof tab/sizeof*tab; while(lo<hi){int k=(lo+hi)/2; if(tab[k].a<a)lo=k+1;else hi=k;} f=tab[lo].f;
 CPU c; memcpy(c.r,r,32); memcpy(c.xmm,x,128); c.fcw=fcw; why=0; fzsteps=20000; ncall=0;
 struct sigaction sa{}; sa.sa_handler=alrm; sa.sa_flags=SA_NODEFER; sigaction(SIGALRM,&sa,0);
 itimerval iv{{0,0},{0,200000}}; setitimer(ITIMER_REAL,&iv,0);
 if(!sigsetjmp(jb,1)) f(&c);
 iv.it_value.tv_usec=0; setitimer(ITIMER_REAL,&iv,0);
 memcpy(r,c.r,32); memcpy(x,c.xmm,128); *st=c.st[c.top&7]; return why; }
