# SPDX-License-Identifier: AGPL-3.0-or-later
#
# The page filters (M1 plan 1.6-01). No third-party code: the operations are small, classical and our own.

cmake_minimum_required(VERSION 3.22.1)
project(os_filters CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(os_filters SHARED filters.cpp)

# 16 KB page alignment, as for every native library here (the NDK pin alone does not produce it).
target_link_options(os_filters PRIVATE "-Wl,-z,max-page-size=16384")
target_compile_options(os_filters PRIVATE -Wall -Wextra -Werror -O3)

find_library(jnigraphics-lib jnigraphics)
find_library(log-lib log)
target_link_libraries(os_filters ${jnigraphics-lib} ${log-lib})
