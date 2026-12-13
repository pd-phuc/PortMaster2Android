# SPDX-License-Identifier: GPL-3.0-or-later
# The stand-in runner (standin.cpp), built with the NDK as libyoyo.so:
#   cmake -S . -B build -DCMAKE_TOOLCHAIN_FILE=$ANDROID_NDK/build/cmake/android.toolchain.cmake \
#         -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=26 && cmake --build build
cmake_minimum_required(VERSION 3.22)
project(pm2a_standin CXX)
add_library(yoyo SHARED standin.cpp)
target_compile_options(yoyo PRIVATE -Wall -Wextra -Wno-unused-parameter -O1)
target_link_libraries(yoyo PRIVATE log GLESv2 m)
