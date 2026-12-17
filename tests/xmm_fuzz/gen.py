import re,glob,sys
def funcs(d):
    F={}
    for f in glob.glob(f'{d}/lifted_*.cpp'):
        s=open(f).read()
        for m in re.finditer(r'^void (f_[0-9a-f]{8})\(CPU\* c\)\n\{\n.*?^\}\n',s,re.S|re.M): F[m[1]]=m[0]
    return F
n=funcs(sys.argv[2]); names=sorted(k for k,v in n.items() if re.search(r'^\tX128 xm',v,re.M)); o=funcs(sys.argv[1])
skip=[k for k in names if re.search(r'host\(|rdtsc|GuestLongjmp|thread_local',o[k])]; names=[k for k in names if k not in set(skip)]
print(len(names),'functions, skipped',len(skip))
for d,F in (('old',o),('new',n)):
    out='#define RA3_LIFTED_TU 1\n#include "lifted_prelude.h"\nvoid stub(CPU* c, uint32_t a);\n#undef ICALL\n#define ICALL(t_) stub(c, t_)\n#define call_target(c, t) stub(c, t)\n#define unsupported(c, a, b) fzstop()\n'
    part=[out]*4
    for j,k in enumerate(names):
        b=F[k]; h,rest=b.split('\n',1)
        rest=re.sub(r'\bf_([0-9a-f]{8})\(c\);',r'stub(c, 0x\1u);',rest)
        part[j%4]+=f'void real_{k[2:]}(CPU* c)\n'+rest
    for p in range(4): open(f'{d}{p}.cpp','w').write(part[p])
open('tab.inc','w').write(''.join(f'X({k[2:]})\n' for k in names))
