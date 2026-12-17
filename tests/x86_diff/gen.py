import re,glob,sys,json
F={}
for f in glob.glob(sys.argv[1]+'/lifted_*.cpp'):
    s=open(f).read()
    for m in re.finditer(r'^void (f_[0-9a-f]{8})\(CPU\* c\)\n\{\n.*?^\}\n',s,re.S|re.M): F[m[1]]=m[0]
pat=re.compile(r'xmm|\bxm\d|fpush|farith|ldf32|ldf64|c->st|X128|\bST\(')
names=sorted(k for k,v in F.items() if pat.search(v) and not re.search(r'host\(|rdtsc|GuestLongjmp|thread_local|cpuid',v))
if len(sys.argv)>2: lo,hi=int(sys.argv[2],16),int(sys.argv[3],16); names=[k for k in names if lo<=int(k[2:],16)<hi]
print(len(F),len(names))
out='#define RA3_LIFTED_TU 1\n#include "lifted_prelude.h"\nvoid stub(CPU* c, uint32_t a);\n#undef ICALL\n#define ICALL(t_) stub(c, t_)\n#define call_target(c, t) stub(c, t)\n#define unsupported(c, a, b) fzstop()\n'
P=8; part=[out]*P; info={}
for j,k in enumerate(names):
    h,rest=F[k].split('\n',1)
    info[k[2:]]=sorted(set(re.findall(r'\bf_([0-9a-f]{8})\(c\);',rest)))
    rest=re.sub(r'\bf_([0-9a-f]{8})\(c\);',r'stub(c, 0x\1u);',rest)
    part[j%P]+=f'void real_{k[2:]}(CPU* c)\n'+rest
for p in range(P): open(f'p{p}.cpp','w').write(part[p])
open('tab.inc','w').write(''.join(f'X({k[2:]})\n' for k in names))
json.dump(info,open('info.json','w')); json.dump(sorted(k[2:] for k in F),open('all.json','w'))
