// SPDX-License-Identifier: GPL-3.0-or-later
#include "code_patch.h"

#include <string.h>
#include <sys/mman.h>
#include <unistd.h>

namespace pm2a {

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

}  // namespace pm2a
