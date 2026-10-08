# SPDX-License-Identifier: AGPL-3.0-or-later
#
# Barcodes (M1 plan 1.7-07): zxing-cpp 3.1.1, vendored under third_party/zxing-cpp and built from source - the readers
# for every symbology, no writers. `openscanner.android.native` passes OS_REPO_ROOT, so this file does not count `../`.

cmake_minimum_required(VERSION 3.22.1)
project(os_barcode C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

# What upstream's own CMake takes as options: readers on, writers off (so no libzint), one static library, and none of
# the extras (C API, examples, tests, Python).
set(ZXING_READERS ON CACHE BOOL "" FORCE)
set(ZXING_WRITERS OFF CACHE STRING "" FORCE)
set(ZXING_C_API OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(ZXING_DISABLE_PCH ON CACHE BOOL "" FORCE)

add_subdirectory(
    "${OS_REPO_ROOT}/third_party/zxing-cpp/core"
    "${CMAKE_CURRENT_BINARY_DIR}/zxing-cpp"
)

add_library(os_barcode SHARED zxing_jni.cpp)

# 16 KB page alignment, as for every native library here.
target_link_options(os_barcode PRIVATE "-Wl,-z,max-page-size=16384")
target_compile_options(os_barcode PRIVATE -Wall -Wextra -Werror -O3)
target_link_libraries(os_barcode PRIVATE ZXing::ZXing)

find_library(log-lib log)
target_link_libraries(os_barcode PRIVATE ${log-lib})
