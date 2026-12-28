cmake_minimum_required(VERSION 3.22)
project(spake2 C)

find_package(boringssl REQUIRED CONFIG)

add_library(spake2 SHARED spake2.c)
target_compile_options(spake2 PRIVATE -Wall -Wextra -Werror -fvisibility=hidden)
target_link_libraries(spake2 PRIVATE boringssl::crypto_static)
# Keep only the few BoringSSL functions that are used, and export only the JNI entry points.
target_link_options(spake2 PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
