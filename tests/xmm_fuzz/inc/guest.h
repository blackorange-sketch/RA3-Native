#pragma once
#include <cstddef>
#include <cstdint>
#include <cstring>
extern uint8_t fzmem[]; extern long fzsteps; void fzstop();
namespace guest {
inline uint8_t* host(uint32_t a) { return fzmem + (a & 0xffff); }
static inline uint32_t canon(uint32_t v) { return (v & 0x7fffffff) > 0x7f800000 ? 0x7fc00000 : v; }
template <class T> inline T load(uint32_t a) { if (--fzsteps < 0) fzstop(); T v; memcpy(&v, fzmem + (a & 0xffff), sizeof v); return v; }
template <class T> inline void store(uint32_t a, T v) { if (--fzsteps < 0) fzstop(); if constexpr (sizeof(T) >= 4 && sizeof(T) != 8) { uint32_t w[sizeof(T) / 4]; memcpy(w, &v, sizeof v); for (auto& x : w) x = canon(x); memcpy(fzmem + (a & 0xffff), w, sizeof v); } else memcpy(fzmem + (a & 0xffff), &v, sizeof v); }
}
