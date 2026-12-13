// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

namespace pm2a {
// Make the runner (a dlopen handle to libyoyo.so) report os_type = value (os_windows = 0, os_android = 4, ...).
void force_os_type(void *yoyo, double value);
}
