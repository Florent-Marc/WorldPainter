#!/bin/sh
set -eu
: "${JAVA_HOME:?Set JAVA_HOME to a JDK 17 installation}"
cd "$(dirname "$0")"
cargo build --locked --release --target-dir target
"${CC:-cc}" -std=c11 -O2 -Wall -Wextra -Werror -fPIC -shared \
    -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" \
    jni.c target/release/libworldpainter_road_math.a \
    -Wl,--exclude-libs,ALL -Wl,-z,defs -ldl -lpthread -lm \
    -o target/release/libworldpainter_road_math.so
