#!/bin/bash
# The game's own x86 code (Unicorn) against the lifted C++, function by function, on the same random registers and
# memory; callees are stubs. Prints one line per function: ok / skip / bad. Needs: pip install unicorn pefile capstone.
#   GAME=ra3_1.13.game run.sh LIFTED_DIR [runs per function]
# A "bad" line is a lead, not a verdict: the memory is a 64 KB block repeated over the address space, and accesses
# that cross its end or jumps through random pointers differ for reasons of this harness. 17.12.2026, 4 runs each:
#   5863 functions equal, 469 with a difference (not all looked at), 3087 without a comparable run.
set -e
H=$(cd "$(dirname "$0")" && pwd); L=$(realpath "$1"); export GAME=$(realpath "$GAME"); W=$(mktemp -d); cd "$W"
mkdir inc; cp "$H"/../../runtime/{cpu,fpu,lifted_prelude}.h inc/; cp "$H"/inc/guest.h inc/; cp "$H"/{main.cpp,gen.py,drv.py} .
python3 gen.py "$L"
ls main.cpp p?.cpp | xargs -P"$(nproc)" -I{} g++ -O1 -std=c++20 -w -fno-strict-aliasing -ffp-contract=off -fPIC -Iinc -I. -c {} -o {}.o
g++ -shared -o fz.so ./*.o
python3 drv.py 0 1 "${2:-4}"
