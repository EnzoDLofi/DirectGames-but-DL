#!/bin/sh
# build.sh OUT : on a machine whose clang knows x86-64 (any does) and with lld.
set -e; cd "$(dirname "$0")"
${CLANG:-clang} -no-canonical-prefixes -fintegrated-cc1 --target=x86_64-unknown-linux-gnu -O2 -fPIC -ffreestanding -fno-stack-protector -Wall -c -o "$1.o" glibc.c
${LLD:-ld.lld} -shared -soname libdgglibc.so --hash-style=both -s -o "$1" "$1.o"; rm "$1.o"
