#include "lifted_prelude.h"
#include <csetjmp>
#include <cstdio>
#include <csignal>
#include <sys/time.h>
alignas(64) uint8_t fzmem[65536+64]; long fzsteps; static sigjmp_buf jb; static int why; static long ncall;
uint32_t ra3_stub_tolower=0xdeadbee1, g_eflags_hi=0;
void fzstop(){why=1;siglongjmp(jb,1);}
static void alrm(int){why=2;siglongjmp(jb,1);}
static uint64_t h; static void mix(uint64_t v){h=(h^v)*0x100000001b3ull;h^=h>>29;}
static uint64_t s; static uint32_t R(){s^=s<<13;s^=s>>7;s^=s<<17;return (uint32_t)(s>>20);}
static void mixx(CPU*c){for(int i=0;i<8;i++)for(int k=0;k<4;k++)mix(guest::canon(c->xmm[i].u[k]));}
static uint32_t val(){switch(R()%6){case 0:return R()%16;case 1:return R();case 2:return 0;default:{float f=(int)(R()%4001-2000)/(float)(1+R()%64);uint32_t u;memcpy(&u,&f,4);return u;}}}
// a callee: sees every register through CPU, changes SSE registers (all a callee may change)
void stub(CPU*c,uint32_t a){ncall++;mix(a);for(int i=0;i<8;i++)mix(c->r[i]);mixx(c);uint64_t q=h;for(int i=0;i<8;i++)for(int k=0;k<4;k++){q=q*6364136223846793005ull+1442695040888963407ull;float f=(float)(int)(q>>50)/37.f;if((q>>20)&1)c->xmm[i].f[k]=f;}
 c->r[0]=(uint32_t)(q>>33);c->r[4]+=4;if(--fzsteps<0)fzstop();}
#define X(a) void real_##a(CPU*);
#include "tab.inc"
#undef X
struct E{uint32_t a;void(*f)(CPU*);}; static E tab[]={
#define X(a) {0x##a##u,real_##a},
#include "tab.inc"
};
int main(int ac,char**av){int it=atoi(av[1]);signal(SIGALRM,alrm);static uint8_t init[sizeof fzmem];
 for(auto&e:tab)for(int t=0;t<it;t++){s=0x9e3779b97f4a7c15ull*(e.a+t*7919+1);for(size_t i=0;i<sizeof fzmem;i+=4){uint32_t v=val();memcpy(fzmem+i,&v,4);}
  CPU c;for(int i=0;i<8;i++)c.r[i]=val();c.r[4]=0x8000;for(int i=0;i<8;i++)for(int k=0;k<4;k++)c.xmm[i].u[k]=guest::canon(val());
  h=1469598103934665603ull;why=0;fzsteps=6000;ncall=0;itimerval iv{{0,0},{0,300000}};setitimer(ITIMER_REAL,&iv,0);
  if(!sigsetjmp(jb,1)){e.f(&c);for(int i=0;i<8;i++)mix(c.r[i]);mixx(&c);}
  iv.it_value.tv_usec=0;setitimer(ITIMER_REAL,&iv,0);
  for(size_t i=0;i<65536;i+=8){uint64_t v;memcpy(&v,fzmem+i,8);mix(v);}
  printf("%08x %d %d %ld %016llx\n",e.a,t,why,why==2?0:ncall,why==2?0ull:(unsigned long long)h);}}
