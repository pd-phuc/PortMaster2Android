#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Fetch the LÖVE for Android sources the LÖVE app shell is built from: love-android at tag 11.5a, with its submodule
# (LÖVE itself). About 300 MB. Usage: fetch-love-android.sh <dir>
set -eu
dir=${1:?usage: fetch-love-android.sh <dir>}
tag=11.5a
if [ -f "$dir/love/src/jni/love/src/love.cpp" ]; then
    echo "love-android already at $dir ($(git -C "$dir" describe --tags 2>/dev/null || echo unknown))"
    exit 0
fi
git clone --depth 1 --branch "$tag" --recurse-submodules --shallow-submodules \
    https://github.com/love2d/love-android "$dir"
echo "love-android $tag at $dir"
