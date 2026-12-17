import os,sys,json,ctypes as C,struct,random,math,bisect
from unicorn import *; from unicorn.x86_const import *
import pefile
pe=pefile.PE(os.environ['GAME'],fast_load=True); IMG=bytes(pe.get_memory_mapped_image()).ljust(0xD30000,b'\0')[:0xD30000]
IB=0x400000
lib=C.CDLL('./fz.so')
class Eff(C.Structure): _fields_=[('eax',C.c_uint32),('st',C.c_double),('xm',C.c_uint32*8),('xv',(C.c_uint32*4)*8)]
eff=(Eff*64).in_dll(lib,'eff'); calls=(C.c_uint32*64).in_dll(lib,'calls'); ncall=C.c_int.in_dll(lib,'ncall')
info=json.load(open('info.json')); ALL=set(int(x,16) for x in json.load(open('all.json')))
names=sorted(info); part,nparts=int(sys.argv[1]),int(sys.argv[2]); import os; START=os.environ.get('START',''); IT=int(sys.argv[3]); only=sys.argv[4:] 
import capstone
cs=capstone.Cs(capstone.CS_ARCH_X86,capstone.CS_MODE_32)
SA=sorted(ALL); pops={}
def popn(a):
    if a in pops: return pops[a]
    n=0
    i=bisect.bisect_right(SA,a); e=min(SA[i] if i<len(SA) else a+4096,a+0x4000)
    if a in ALL:
        for q in cs.disasm(IMG[a-IB:e-IB],a):
            if q.mnemonic=='ret': n=int(q.op_str,16) if q.op_str else 0; break
            if q.mnemonic=='int3': break
            if q.mnemonic=='jmp' and q.op_str.startswith('0x') and int(q.op_str,16) in ALL and int(q.op_str,16)!=a and len(pops)<10**6:
                pops[a]=0; n=popn(int(q.op_str,16)); break
    pops[a]=n; lib.setpop(a,n); return n
isret={}
def endsret(a,s):
    k=(a,s)
    if k not in isret:
        r=False
        for q in cs.disasm(IMG[a-IB:a-IB+s],a): r=1 if q.mnemonic=='ret' else 2 if q.mnemonic=='call' else 0
        isret[k]=r
    return isret[k]
libc=C.CDLL(None); libc.mmap.restype=C.c_void_p; libc.mmap.argtypes=[C.c_void_p,C.c_size_t,C.c_int,C.c_int,C.c_int,C.c_long]
def al(n): return libc.mmap(None,n,3,0x22,-1,0)
m1,m2,i1,i2=al(0x20000),al(0x20000),al(0xD30000),al(0xD30000)
C.memmove(i1,IMG,len(IMG)); C.memmove(i2,IMG,len(IMG))
DS=0x8b3000; DL=0xD30000-DS if False else 0x87000
GP=[UC_X86_REG_EAX,UC_X86_REG_ECX,UC_X86_REG_EDX,UC_X86_REG_EBX,UC_X86_REG_ESP,UC_X86_REG_EBP,UC_X86_REG_ESI,UC_X86_REG_EDI]
st={}
def mk():
    uc=Uc(UC_ARCH_X86,UC_MODE_32); uc.mem_map_ptr(IB,0xD30000,UC_PROT_ALL,i2); uc.mem_map(0xfff00000,0x1000)
    st['n']=0; uc.mem_map_ptr(0x20000000,0x10000,UC_PROT_ALL,m2)
    def um(uc,t,a,s,v,u):
        st['n']+=1
        try: uc.mem_map_ptr(a&~0xffff,0x10000,UC_PROT_ALL,m2)
        except UcError: return False
        if (a+s-1)&~0xffff!=a&~0xffff:
            try: uc.mem_map_ptr((a+s-1)&0xffff0000,0x10000,UC_PROT_ALL,m2)
            except UcError: pass
        return True
    uc.hook_add(UC_HOOK_MEM_UNMAPPED,um)
    def blk(uc,a,s,u):
        if st['ret']==1 and st['dep']>0: st['dep']-=1; st['ret']=0
        elif a==RET or st['ret']==1: st['done']=True; uc.emu_stop(); return
        prev=st['ret']; st['prev']=prev
        if IB<=a<0xbcd000: st['ret']=endsret(a,s) 
        if a!=st['self'] and (a in st['cal'] or (a in ALL and st['ret']==0 and a not in st['cal'] and False) or not 0x401000<=a<0xbcd000) or (a==st['self'] and st['started']):
            k=len(st['calls']); st['ret']=0; st['tail']=prev!=2
            if k>=64: st['why']=3; uc.emu_stop(); return
            st['calls'].append(a); st['pend']=True; uc.emu_stop(); return
        if st['prev']==2 and a!=st['self'] and a in ALL: st['dep']+=1
        st['started']=True
    uc.hook_add(UC_HOOK_BLOCK,blk); return uc
RET=0xfff00000
def val(R):
    q=R.randrange(8)
    if q==0: return R.randrange(16)
    if q==1: return R.getrandbits(32)
    if q==2: return 0
    if q==3: return 0x20000000|R.randrange(0x3000)*4+0x100
    return struct.unpack('<I',struct.pack('<f',R.randrange(-2000,2001)/(1+R.randrange(64))))[0]
def feq(a,b,tol=2e-5):
    if a==b or (a!=a and b!=b): return True
    if a!=a or b!=b: return False
    if math.isinf(a) or math.isinf(b): return False
    return abs(a-b)<=tol*max(abs(a),abs(b)) or abs(a-b)<1e-6
def weq(x,y):
    if x==y: return True
    return feq(struct.unpack('<f',struct.pack('<I',x))[0],struct.unpack('<f',struct.pack('<I',y))[0])
uc=mk(); tot=0; cnt=0
for idx,nm in enumerate(names):
    if only:
        if nm not in only: continue
    elif idx%nparts!=part or nm<=START: continue
    for q in info[nm]: popn(int(q,16))
    st['cal']=set(int(q,16) for q in info[nm])
    a=int(nm,16); bad=[];ok=0;sk=0
    for t in range(IT):
        R=random.Random(a*131+t)
        if st['n']>60: uc=mk()
        mem=struct.pack('<16384I',*[val(R) for _ in range(16384)])
        C.memmove(m1,mem+mem,0x20000); C.memmove(m2,mem,0x10000)
        C.memmove(i1+DS,IMG[DS:DS+DL],DL); C.memmove(i2+DS,IMG[DS:DS+DL],DL)
        regs=[val(R) for _ in range(8)]; regs[1]=0x20000000|R.randrange(0x3000)*4; regs[4]=0x2000f000
        for k in (3,5,6,7):
            if R.random()<.6: regs[k]=0x20000000|R.randrange(0x3000)*4
        struct.pack_into
        ra=struct.pack('<I',RET); C.memmove(m1+0xf000,ra,4); C.memmove(m2+0xf000,ra,4)
        xm=[[val(R) for _ in range(4)] for _ in range(8)]
        for e in eff:
            e.eax=val(R); e.st=R.randrange(-2000,2001)/64
            for i in range(8):
                e.xm[i]=R.randrange(2)
                for k in range(4): e.xv[i][k]=val(R)
        r=(C.c_uint32*8)(*regs); x=(C.c_uint32*32)(*[v for q in xm for v in q]); sd=C.c_double()
        why=lib.run(a,C.c_void_p(m1),C.c_void_p(i1),r,x,C.byref(sd),0x27f)
        if why: sk+=1; continue
        lc=list(calls[:ncall.value])
        for k in range(8): uc.reg_write(GP[k],regs[k]); uc.reg_write(UC_X86_REG_XMM0+k,sum(v<<(32*i) for i,v in enumerate(xm[k])))
        uc.reg_write(UC_X86_REG_EFLAGS,2); uc.reg_write(UC_X86_REG_FPSW,0); uc.reg_write(UC_X86_REG_FPTAG,0xffff); uc.reg_write(UC_X86_REG_FPCW,0x27f); uc.reg_write(UC_X86_REG_MXCSR,0x1f80)
        for k in range(8): uc.reg_write(UC_X86_REG_FP0+k,(0,0))
        st.update(self=a,started=False,calls=[],pend=False,why=0,ret=False,done=False,dep=0,prev=0); pc=a; err=None
        try:
            while True:
                uc.emu_start(pc,RET+0x10,1000000,120000)
                if st['why']: break
                if st['pend']:
                    st['pend']=False; e=eff[len(st['calls'])-1]
                    sp=uc.reg_read(UC_X86_REG_ESP); pc=struct.unpack('<I',uc.mem_read(sp,4))[0]
                    uc.reg_write(UC_X86_REG_ESP,sp+4+popn(st['calls'][-1])); uc.reg_write(UC_X86_REG_EAX,e.eax)
                    # push e.st
                    sw=uc.reg_read(UC_X86_REG_FPSW); top=((sw>>11)-1)&7
                    uc.reg_write(UC_X86_REG_FPSW,(sw&~0x3800)|top<<11)
                    v=e.st; s=0
                    if v<0: s=0x8000; v=-v
                    if v==0: ent=(0,s)
                    else:
                        m,ex=math.frexp(v); ent=(int(m*2**64),s|(ex-1+16383))
                    uc.reg_write(UC_X86_REG_FP0+top,ent)
                    tg=uc.reg_read(UC_X86_REG_FPTAG); uc.reg_write(UC_X86_REG_FPTAG,tg&~(3<<(2*top)))
                    for i in range(8):
                        if e.xm[i]: uc.reg_write(UC_X86_REG_XMM0+i,sum(int(e.xv[i][k])<<(32*k) for k in range(4)))
                    if pc==RET or st['tail']: st['done']=True; break
                    st['self']=a
                    # resuming at a block that is itself a function start cannot happen after a call
                    continue
                break
            if not st['done']: err='stop@%x'%uc.reg_read(UC_X86_REG_EIP)
        except UcError as ex: err=str(ex)+'@%x'%uc.reg_read(UC_X86_REG_EIP)
        if st['why'] or err: sk+=1; lasterr=err; uc=mk() if err else uc; 
        if st['why'] or err:
            if only: print('err',err,st['why'])
            continue
        d=[]
        if st['calls']!=lc: d.append('calls %s|%s'%([hex(q) for q in lc],[hex(q) for q in st['calls']]))
        rr=[uc.reg_read(g) for g in GP]
        for k in (3,4,5,6,7):
            if r[k]!=rr[k] and not weq(r[k],rr[k]): d.append('r%d %x %x'%(k,r[k],rr[k]))
        A=C.string_at(m1,0x10000); Bm=C.string_at(m2,0x10000)
        if A!=Bm:
            wa=struct.unpack('<16384I',A); wb=struct.unpack('<16384I',Bm)
            da=[q for q in range(16384) if wa[q]!=wb[q]]
            for q in da:
                if weq(wa[q],wb[q]): continue
                o=q&~1
                fa=struct.unpack_from('<d',A,o*4)[0]; fb=struct.unpack_from('<d',Bm,o*4)[0]
                if feq(fa,fb,1e-9) and abs(fa)>1e-200: continue
                if q>0 and q<16383:
                    fa=struct.unpack_from('<d',A,q*4-4)[0]; fb=struct.unpack_from('<d',Bm,q*4-4)[0]
                    if feq(fa,fb,1e-9) and abs(fa)>1e-200: continue
                    fa=struct.unpack_from('<d',A,q*4)[0]; fb=struct.unpack_from('<d',Bm,q*4)[0]
                    if feq(fa,fb,1e-9) and abs(fa)>1e-200: continue
                d.append('m%04x %08x %08x'%(q*4,wa[q],wb[q]))
        A=C.string_at(i1+DS,DL); Bm=C.string_at(i2+DS,DL)
        if A!=Bm:
            for q in range(0,DL,4):
                if A[q:q+4]!=Bm[q:q+4] and not weq(*struct.unpack('<II',A[q:q+4]+Bm[q:q+4])): d.append('d%x %s %s'%(IB+DS+q,A[q:q+4].hex(),Bm[q:q+4].hex()))
        if not any(q.startswith('calls') for q in d):
            x0=uc.reg_read(UC_X86_REG_XMM0)&0xffffffff
        if d: bad.append((t,d[:4],len(d)))
        else: ok+=1
    if bad or only: print(nm,'ok',ok,'skip',sk,'bad',len(bad),bad[:2],flush=True)
    else: print(nm,'ok',ok,'skip',sk,flush=True)
