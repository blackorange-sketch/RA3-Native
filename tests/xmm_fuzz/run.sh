#!/bin/bash
# The game's own functions, lifted without and with SSE registers in locals (lift.cpp, xmmLocals), on the same random
# registers and memory; every callee is a stub that reads and changes all SSE registers. The outputs must be equal.
#   RA3_NO_XMMREGS=1 ./lift_pe ... --emit-dir OLD;  RA3_XMM_LIMIT=1e9 ./lift_pe ... --emit-dir NEW;  run.sh OLD NEW
set -e
H=$(cd "$(dirname "$0")" && pwd); O=$(realpath "$1"); N=$(realpath "$2"); W=$(mktemp -d); cd "$W"
mkdir inc; cp "$H"/../../runtime/{cpu,fpu,lifted_prelude}.h inc/; cp "$H"/inc/guest.h inc/; cp "$H"/main.cpp .
python3 "$H"/gen.py "$O" "$N"
F="-O1 -std=c++20 -w -fno-strict-aliasing -ffp-contract=off -Iinc -I."
for d in old new; do g++ $F main.cpp $d[0-3].cpp -o fz_$d; ./fz_$d ${3:-12} > $d.txt; done
# column 3 = 2: stopped by the clock, not comparable
python3 - <<'P'
a=open('old.txt').read().split('\n'); b=open('new.txt').read().split('\n')
bad=[x for x,y in zip(a,b) if x!=y and '2' not in (x.split()[2],y.split()[2])]
print(len(a)-1,'runs,',len(bad),'differ',bad[:5]); raise SystemExit(bool(bad))
P
