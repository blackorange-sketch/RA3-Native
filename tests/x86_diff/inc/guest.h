#pragma once
#include <cstddef>
#include <cstdint>
#include <cstring>
extern uint8_t* fzmem; extern uint8_t* fzimg; extern long fzsteps; void fzstop();
namespace guest {
constexpr uint32_t IB=0x400000, IS=0xD30000;
inline uint8_t* host(uint32_t a) { return a - IB < IS ? fzimg + (a - IB) : fzmem + (a & 0xffff); }
template <class T> inline T load(uint32_t a) { if (--fzsteps < 0) fzstop(); T v; memcpy(&v, host(a), sizeof v); return v; }
template <class T> inline void store(uint32_t a, T v) { if (--fzsteps < 0) fzstop(); memcpy(host(a), &v, sizeof v); }
}
