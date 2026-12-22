#!/bin/sh
# Runs the test of decoder.c on this computer. With "system" as the argument, the system library is used directly to
# show the deadlock.
set -e
here="$(cd "$(dirname "$0")" && pwd)"
out="$(mktemp -d)"
options="-std=gnu11 -O2 -Wall -Wextra -Werror -I$here"
${CC:-cc} $options -shared -fPIC -o "$out/libmediandk.so" "$here/fake_mediandk.c" -lpthread
${CC:-cc} $options -shared -fPIC -fvisibility=hidden -o "$out/libtvcodec.so" "$here/../../main/jni/decoder.c" -ldl -lpthread -Wl,--no-as-needed -L"$out" -lmediandk
${CC:-cc} $options -o "$out/test" "$here/decoder_test.c" -ldl -lpthread
if [ "$1" = system ]; then LD_LIBRARY_PATH="$out" "$out/test" libmediandk.so system
else LD_LIBRARY_PATH="$out" "$out/test" libtvcodec.so; fi
