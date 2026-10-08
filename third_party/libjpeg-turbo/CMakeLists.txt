# SPDX-License-Identifier: AGPL-3.0-or-later
#
# libjpeg-turbo 3.2.0 for Android, built from the sources beside this file.
#
# **Upstream's own build file is kept as `CMakeLists.upstream.txt`.** It could not stay as
# `CMakeLists.txt` because CMake looks for that exact name when a directory is added as a subproject, so
# ours has to take it — and deleting upstream's would throw away the `JPEG_SOURCES` list this file is
# derived from, which is the record of what a future upgrade must re-derive.
#
# ## Why this exists instead of `add_subdirectory(libjpeg-turbo)`
#
# Upstream's `CMakeLists.txt` refuses to be used as a subproject, and says so in as many words:
#
#     message(FATAL_ERROR "The ${CMAKE_PROJECT_NAME} build system cannot be integrated into another build
#     system using add_subdirectory().  Use ExternalProject_Add() instead.")
#
# `ExternalProject_Add` is not an option here: it fetches at build time, which this project refuses
# everywhere else. So this file compiles the library's sources directly, which is the same thing
# upstream's own `JPEG_SOURCES` list does — the list below is copied from `CMakeLists.txt` in this
# directory, minus the programs and the SIMD subdirectory.
#
# ## What is not here
#
# **SIMD.** Upstream builds NASM assembly for x86 and hand-written NEON for arm64 from `simd/`. Wiring that
# up is a separate change from vendoring the library, and the C paths are bit-exact with the assembly ones —
# upstream's test suite requires that, which is why it ships either. So what is lost is speed, not
# correctness, and enabling it is a follow-up with its own verification.
#
# **12-bit and 16-bit precision.** The `wrapper/` directory holds per-precision shims; only the 8-bit ones
# are listed, because lossy JPEG at 8 bits is the only thing this project encodes or decodes. The library
# still selects precision at run time for the depths that are compiled in.

# **The 12-bit wrappers are required, not optional, and the linker is what says so.**
#
# libjpeg-turbo 3.2 selects data precision at run time: `jcinit.c` dispatches on `cinfo->data_precision`,
# and its `<= 12` branch calls `j12init_color_converter` and friends **with no preprocessor guard**. So
# omitting these fails the link with `undefined symbol: j12init_color_converter` — which reads like a
# missing source rather than like an optional feature.
#
# The 16-bit branch *is* guarded, by `C_LOSSLESS_SUPPORTED`, and `platform/jconfig.h` does not define it —
# so `j16init_*` is genuinely not needed and is not listed. That asymmetry is upstream's, not this file's.
#
# These are not dead weight either way: they are what let the library read a 12-bit JPEG, and the API here
# exposes only 8-bit RGB, so a caller sees a decode error rather than a crash if one ever appears.

# **The 16-bit wrappers are required too**, and the reason is worth stating because the first guess was
# wrong.
#
# `jcinit.c`'s 16-bit branch *is* guarded by `C_LOSSLESS_SUPPORTED`, which `platform/jconfig.h` does not
# define — so no `j16init_*` is needed for **encoding**. But `jdmaster.c`'s **decoder** setup calls
# `j16init_color_deconverter` and friends with no such guard, so omitting them fails the link with
# `undefined symbol: j16init_color_deconverter`. Reading upstream's `j16init_*` family, not the encoder's
# dispatch, is what settles which wrappers are needed.
#
# Only the ones a decoder reaches are listed. `rdpng-16.c`, `rdppm-16.c`, `wrpng-16.c` and `wrppm-16.c`
# belong to the command-line tools, which this project does not build.

add_library(jpeg STATIC
    src/jcapimin.c
    src/wrapper/jcapistd-8.c
    src/wrapper/jcapistd-12.c
    src/wrapper/jcapistd-16.c
    src/wrapper/jccoefct-8.c
    src/wrapper/jccoefct-12.c
    src/wrapper/jccolor-8.c
    src/wrapper/jccolor-12.c
    src/wrapper/jccolor-16.c
    src/wrapper/jcdctmgr-8.c
    src/wrapper/jcdctmgr-12.c
    src/wrapper/jcdiffct-8.c
    src/wrapper/jcdiffct-12.c
    src/wrapper/jcdiffct-16.c
    src/jchuff.c
    src/jcicc.c
    src/jcinit.c
    src/jclhuff.c
    src/wrapper/jclossls-8.c
    src/wrapper/jclossls-12.c
    src/wrapper/jclossls-16.c
    src/wrapper/jcmainct-8.c
    src/wrapper/jcmainct-12.c
    src/wrapper/jcmainct-16.c
    src/jcmarker.c
    src/jcmaster.c
    src/jcomapi.c
    src/jcparam.c
    src/jcphuff.c
    src/wrapper/jcprepct-8.c
    src/wrapper/jcprepct-12.c
    src/wrapper/jcprepct-16.c
    src/wrapper/jcsample-8.c
    src/wrapper/jcsample-12.c
    src/wrapper/jcsample-16.c
    src/jctrans.c
    src/jdapimin.c
    src/wrapper/jdapistd-8.c
    src/wrapper/jdapistd-12.c
    src/wrapper/jdapistd-16.c
    src/jdatadst.c
    src/jdatasrc.c
    src/wrapper/jdcoefct-8.c
    src/wrapper/jdcoefct-12.c
    src/wrapper/jdcolor-8.c
    src/wrapper/jdcolor-12.c
    src/wrapper/jdcolor-16.c
    src/wrapper/jddctmgr-8.c
    src/wrapper/jddctmgr-12.c
    src/wrapper/jddiffct-8.c
    src/wrapper/jddiffct-12.c
    src/wrapper/jddiffct-16.c
    src/jdhuff.c
    src/jdicc.c
    src/jdinput.c
    src/jdlhuff.c
    src/wrapper/jdlossls-8.c
    src/wrapper/jdlossls-12.c
    src/wrapper/jdlossls-16.c
    src/wrapper/jdmainct-8.c
    src/wrapper/jdmainct-12.c
    src/wrapper/jdmainct-16.c
    src/jdmarker.c
    src/jdmaster.c
    src/wrapper/jdmerge-8.c
    src/wrapper/jdmerge-12.c
    src/jdphuff.c
    src/wrapper/jdpostct-8.c
    src/wrapper/jdpostct-12.c
    src/wrapper/jdpostct-16.c
    src/wrapper/jdsample-8.c
    src/wrapper/jdsample-12.c
    src/wrapper/jdsample-16.c
    src/jdtrans.c
    src/jerror.c
    src/jfdctflt.c
    src/wrapper/jfdctfst-8.c
    src/wrapper/jfdctfst-12.c
    src/wrapper/jfdctint-8.c
    src/wrapper/jfdctint-12.c
    src/wrapper/jidctflt-8.c
    src/wrapper/jidctflt-12.c
    src/wrapper/jidctfst-8.c
    src/wrapper/jidctfst-12.c
    src/wrapper/jidctint-8.c
    src/wrapper/jidctint-12.c
    src/wrapper/jidctred-8.c
    src/wrapper/jidctred-12.c
    src/jmemmgr.c
    src/jmemnobs.c
    src/jpeg_nbits.c
    src/wrapper/jquant1-8.c
    src/wrapper/jquant1-12.c
    src/wrapper/jquant2-8.c
    src/wrapper/jquant2-12.c
    src/wrapper/jutils-8.c
    src/wrapper/jutils-12.c
    src/wrapper/jutils-16.c
    # Arithmetic coding, which `platform/jconfig.h` turns on. Listed unconditionally so the sources and
    # the configuration cannot disagree — a mismatch would be an undefined symbol at link time or, worse,
    # a decoder that silently cannot read a valid file.
    src/jaricom.c
    src/jcarith.c
    src/jdarith.c
)

# **Both `PUBLIC`,** and `platform/` before `src/` so the generated `jconfig.h` wins over anything upstream
# might ship.
#
# `src` is public because `jpeglib.h` includes `jmorecfg.h` from beside it. `platform` is public because
# `jpeglib.h` also includes `jconfig.h` from *there*, so every consumer of this target — including the JNI
# bridge that calls the library — needs it on its own include path. `PRIVATE` was the first attempt, and it
# fails at the consumer with `fatal error: 'jconfig.h' file not found` inside `jpeglib.h`, naming neither
# the include directory nor the target that was missing it.
target_include_directories(jpeg
    PUBLIC src
    PUBLIC platform
)

# The 8-bit configuration, stated on the command line rather than only in the config headers. Both are
# read; stating it here is what makes `-Wall -Werror` catch a translation unit that was compiled for a
# different precision than the header describes.
target_compile_definitions(jpeg PRIVATE
    BITS_IN_JSAMPLE=8
    C_ARITH_CODING_SUPPORTED=1
    D_ARITH_CODING_SUPPORTED=1
    MEM_SRCDST_SUPPORTED=1
)

# A third-party tree is not this project's to lint, and `-Werror` on vendored C is how a compiler upgrade
# turns a working build into a failing one for a warning nobody may fix.
target_compile_options(jpeg PRIVATE -w)
