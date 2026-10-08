# SPDX-License-Identifier: AGPL-3.0-or-later
#
# The native imaging codec (M1 plan 1.1-21, ADR-0013).
#
# ## The one switch that matters: `OS_NATIVE_SOURCE`
#
# `openscanner.android.native` passes `-DOS_NATIVE_SOURCE=prebuilt|source` from the
# `openscanner.native` Gradle property. This is where it changes what is built, and it is deliberately
# the *only* place: the same build file selects a vendored build or a system library, so a reader can see
# which one a build used instead of inferring it.
#
# No prebuilt native artefact may ship in a release (ADR-0013), so `source` is the intended end state.
#
# ## Why there is no libjpeg-turbo here yet
#
# The plan vendors libjpeg-turbo 3.2.0 under `third_party/libjpeg-turbo`. That directory does not exist in
# this repository, and fetching it at configure time would make the build depend on the network — which this
# project refuses everywhere else, for good reason.
#
# When it is vendored, this file gains an `add_subdirectory` for it and links `jpeg` into `os_codec`; the
# JNI surface and the library name do not change, which is why the proof below is worth having first.

cmake_minimum_required(VERSION 3.22.1)
project(os_codec C)

if(NOT DEFINED OS_NATIVE_SOURCE)
    set(OS_NATIVE_SOURCE "prebuilt")
endif()
message(STATUS "os_codec: OS_NATIVE_SOURCE=${OS_NATIVE_SOURCE}")

# libjpeg-turbo 3.2.0, vendored under `third_party/`.
#
# The path comes from `-DOS_REPO_ROOT`, which `openscanner.android.native` passes, rather than from counting
# `../` levels here: the correct number depends on how deep this module sits, and the first version of this
# file guessed four where five were needed. CMake's error named the path but not the mistake.
#
# Its build file is `CMakeLists.android.txt` because upstream's own `CMakeLists.txt` sits beside it and
# refuses to be used as a subproject — so this names ours explicitly rather than shadowing theirs.
add_subdirectory(
    "${OS_REPO_ROOT}/third_party/libjpeg-turbo"
    "${CMAKE_CURRENT_BINARY_DIR}/libjpeg-turbo"
)

add_library(os_codec SHARED
    codec_probe.c
)

# A **quoted** string define, so C sees `"source"` rather than a bare `source` that would not compile. The
# Gradle side passes `-DOS_NATIVE_SOURCE=source`; quoting here is what makes it usable in C, and it is the
# kind of detail that turns a working switch into a confusing compile error.
target_compile_definitions(os_codec PRIVATE OS_NATIVE_SOURCE="${OS_NATIVE_SOURCE}")

# 16 KB page alignment. The NDK version is pinned for this in `AndroidConfig`, and the linker flag is what
# actually produces it: without `-Wl,-z,max-page-size=16384` the NDK still aligns to 4 KB and Play rejects
# the library. Stating it here rather than relying on the NDK default is the difference between "we pinned
# the right NDK" and "we produce an aligned library".
target_link_options(os_codec PRIVATE "-Wl,-z,max-page-size=16384")

target_compile_options(os_codec PRIVATE -Wall -Wextra -Werror)

target_link_libraries(os_codec jpeg)

find_library(log-lib log)
target_link_libraries(os_codec ${log-lib})
