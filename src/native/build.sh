#!/bin/bash
# Optional diagnostic. Run from the project root with Vulkan headers, shaderc and OpenJDK 17.
set -eu
jdk=${JAVA_HOME:-/usr/lib/jvm/java-17-openjdk}
mkdir -p build
g++ -std=c++17 -O2 -Wall -Wextra -Wno-missing-field-initializers -fPIC -shared -Wl,-z,defs \
  -I"$jdk/include" -I"$jdk/include/linux" -I"${VULKAN_HEADERS:-/usr/include}" \
  src/native/replay.cpp -o build/libbta-replay.so -lGL -lvulkan -lshaderc_shared
