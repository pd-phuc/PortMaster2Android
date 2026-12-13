# SPDX-License-Identifier: GPL-3.0-or-later
cmake_minimum_required(VERSION 3.22)
project(pm2a_gm CXX)

# The host library: loads the port's libyoyo.so (packed into the APK by the packer) and drives it.
add_library(pm2a_gm SHARED host.cpp jni_shim.cpp os_type.cpp code_patch.cpp)
target_compile_options(pm2a_gm PRIVATE -Wall -Wextra -Wno-unused-parameter)
target_link_libraries(pm2a_gm PRIVATE log dl)
