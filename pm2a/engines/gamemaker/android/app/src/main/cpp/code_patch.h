// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <stddef.h>
#include <stdint.h>

namespace pm2a {
// Overwrite `count` instructions of the runner's code at addr (made writable for the copy, then read+execute again).
// False when the system refuses to make the page writable; nothing is changed then.
bool write_code(void *addr, const uint32_t *code, size_t count);
}
