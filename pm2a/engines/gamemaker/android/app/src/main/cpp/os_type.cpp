// SPDX-License-Identifier: GPL-3.0-or-later
//
// os_type: what the game is told it runs on. On Android the runner says os_android, and some games then show touch
// controls or Android-only menus. A port's gmloader.json can force another value (most say os_windows), which gmloader
// applies by hooking the runner's platform getters; this does the same by rewriting those three small functions in
// place with ones that return the forced value:
//   YoYo_GetPlatform_DoWork()                 -> double                    (8 bytes in every runner seen)
//   F_YoYo_GetPlatform(RValue &ret, ...)      -> ret = real(value)         (16 bytes or more)
//   GET_YoYo_GetPlatform(CInstance*, int, RValue *out) -> *out = real(value), returns 1   (20 bytes or more)
// The sizes were read from the runners of Super Crate Box, OpenDefender, Spelunky and 6 Feet Under (nm -S); a getter
// smaller than its replacement is left alone. If the system refuses to make the code writable, nothing is changed.

#include "os_type.h"

#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <link.h>
#include <stdint.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>

#define LOG_TAG "pm2a-gm"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace pm2a {
namespace {

constexpr uint32_t kRet = 0xD65F03C0;              // ret
constexpr uint32_t kMovW0One = 0x52800020;         // mov w0, #1
constexpr uint32_t kMoviD0Zero = 0x2F00E400;       // movi d0, #0

uint32_t movz_x8_hi(uint16_t imm) { return 0xD2E00000u | (uint32_t(imm) << 5) | 8; }       // movz x8, #imm, lsl #48
uint32_t str_wzr_kind(uint32_t rn) { return 0xB9000000u | (3u << 10) | (rn << 5) | 31; }  // str wzr, [xn, #0xc]
uint32_t str_x8(uint32_t rn) { return 0xF9000000u | (rn << 5) | 8; }                      // str x8, [xn]

// fmov d0, #value, for the values VFPExpandImm can hold (small integers among them); 0 when it cannot.
uint32_t fmov_d0(double value) {
    uint64_t bits;
    memcpy(&bits, &value, sizeof(bits));
    if (bits & 0x0000FFFFFFFFFFFFull) return 0;
    uint32_t a = bits >> 63, not_b = (bits >> 62) & 1, b = (bits >> 61) & 1;
    if (not_b == b) return 0;
    uint32_t reps = (bits >> 54) & 0xFF;
    if (reps != (b ? 0xFFu : 0u)) return 0;
    uint32_t imm8 = (a << 7) | (b << 6) | (((bits >> 52) & 3) << 4) | ((bits >> 48) & 0xF);
    return 0x1E601000u | (imm8 << 13);
}

// The size of a symbol from the runner's dynamic symbol table, found through dl_iterate_phdr.
struct SizeQuery {
    const void *addr;
    size_t size;
};

int find_size(struct dl_phdr_info *info, size_t, void *data) {
    auto *q = (SizeQuery *)data;
    const ElfW(Dyn) *dyn = nullptr;
    for (int i = 0; i < info->dlpi_phnum; i++)
        if (info->dlpi_phdr[i].p_type == PT_DYNAMIC) dyn = (const ElfW(Dyn) *)(info->dlpi_addr + info->dlpi_phdr[i].p_vaddr);
    if (!dyn) return 0;
    const ElfW(Sym) *symtab = nullptr;
    const uint32_t *hash = nullptr;
    const uint32_t *gnu_hash = nullptr;
    for (; dyn->d_tag != DT_NULL; dyn++) {
        if (dyn->d_tag == DT_SYMTAB) symtab = (const ElfW(Sym) *)(dyn->d_un.d_ptr);
        if (dyn->d_tag == DT_HASH) hash = (const uint32_t *)(dyn->d_un.d_ptr);
        if (dyn->d_tag == DT_GNU_HASH) gnu_hash = (const uint32_t *)(dyn->d_un.d_ptr);
    }
    if (!symtab) return 0;
    // bionic leaves these as link-time addresses (glibc relocates them): add the load base when they look unrelocated.
    if ((uintptr_t)symtab < info->dlpi_addr) symtab = (const ElfW(Sym) *)((uintptr_t)symtab + info->dlpi_addr);
    if (hash && (uintptr_t)hash < info->dlpi_addr) hash = (const uint32_t *)((uintptr_t)hash + info->dlpi_addr);
    if (gnu_hash && (uintptr_t)gnu_hash < info->dlpi_addr)
        gnu_hash = (const uint32_t *)((uintptr_t)gnu_hash + info->dlpi_addr);

    size_t count = 0;
    if (hash) {
        count = hash[1];
    } else if (gnu_hash) {
        // Highest symbol index reachable from the GNU hash buckets, then walk its chain to the end.
        uint32_t nbuckets = gnu_hash[0], symoffset = gnu_hash[1], bloom_size = gnu_hash[2];
        const uint32_t *buckets = gnu_hash + 4 + bloom_size * (sizeof(ElfW(Addr)) / 4);
        const uint32_t *chain = buckets + nbuckets;
        uint32_t last = 0;
        for (uint32_t i = 0; i < nbuckets; i++)
            if (buckets[i] > last) last = buckets[i];
        if (last >= symoffset) {
            while (!(chain[last - symoffset] & 1)) last++;
            count = last + 1;
        }
    }
    uintptr_t target = (uintptr_t)q->addr;
    for (size_t i = 0; i < count; i++) {
        if (symtab[i].st_value && info->dlpi_addr + symtab[i].st_value == target) {
            q->size = symtab[i].st_size;
            return 1;
        }
    }
    return 0;
}

size_t symbol_size(const void *addr) {
    SizeQuery q{addr, 0};
    dl_iterate_phdr(find_size, &q);
    return q.size;
}

bool write_code(void *addr, const uint32_t *code, size_t count) {
    size_t page = (size_t)sysconf(_SC_PAGESIZE);
    uintptr_t start = (uintptr_t)addr & ~(page - 1);
    uintptr_t end = ((uintptr_t)addr + count * 4 + page - 1) & ~(page - 1);
    if (mprotect((void *)start, end - start, PROT_READ | PROT_WRITE | PROT_EXEC) != 0) return false;
    memcpy(addr, code, count * 4);
    __builtin___clear_cache((char *)addr, (char *)addr + count * 4);
    mprotect((void *)start, end - start, PROT_READ | PROT_EXEC);
    return true;
}

bool patch(void *yoyo, const char *name, const uint32_t *code, size_t count) {
    void *addr = dlsym(yoyo, name);
    if (!addr) {
        LOGI("os_type: runner has no %s", name);
        return false;
    }
    size_t size = symbol_size(addr);
    if (size < count * 4) {
        LOGW("os_type: %s is %zu bytes, the replacement needs %zu: left alone", name, size, count * 4);
        return false;
    }
    if (!write_code(addr, code, count)) {
        LOGW("os_type: could not make %s writable: left alone", name);
        return false;
    }
    return true;
}

}  // namespace

void force_os_type(void *yoyo, double value) {
    uint32_t fmov = value == 0.0 ? kMoviD0Zero : fmov_d0(value);
    uint64_t bits;
    memcpy(&bits, &value, sizeof(bits));
    if (!fmov || (bits & 0x0000FFFFFFFFFFFFull)) {
        LOGW("os_type: cannot encode %f", value);
        return;
    }
    uint16_t hi = (uint16_t)(bits >> 48);
    const uint32_t do_work[] = {fmov, kRet};
    const uint32_t f_get[] = {str_wzr_kind(0), movz_x8_hi(hi), str_x8(0), kRet};
    const uint32_t get[] = {movz_x8_hi(hi), str_wzr_kind(2), str_x8(2), kMovW0One, kRet};
    int done = patch(yoyo, "_Z23YoYo_GetPlatform_DoWorkv", do_work, 2);
    done += patch(yoyo, "_Z18F_YoYo_GetPlatformR6RValueP9CInstanceS2_iPS_", f_get, 4);
    done += patch(yoyo, "_Z20GET_YoYo_GetPlatformP9CInstanceiP6RValue", get, 5);
    LOGI("os_type forced to %g (%d of 3 getters rewritten)", value, done);
}

}  // namespace pm2a
