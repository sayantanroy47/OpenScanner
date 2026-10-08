/* SPDX-License-Identifier: AGPL-3.0-or-later */
/*
 * jconfig.h for OpenScanner's Android build of libjpeg-turbo 3.2.0.
 *
 * Upstream generates this from `src/jconfig.h.in` with its own CMake configure step. This project
 * compiles libjpeg-turbo's sources directly — upstream's `CMakeLists.txt` refuses `add_subdirectory`,
 * saying so in a `FATAL_ERROR` — so the generated headers are written out instead, and this file is one
 * of exactly two places where the vendored tree differs from upstream.
 *
 * `src/jconfig.h` is picked up *before* this one by the compiler's search order, so this file must be
 * found first: `third_party/CMakeLists.txt` puts `platform/` ahead of `src/` on the include path, and
 * the vendored `src/jconfig.h` does not exist because upstream ships only the `.in`.
 */
#ifndef OSC_JCONFIG_H
#define OSC_JCONFIG_H

/* Version ID for the JPEG library. 62 is the libjpeg v6b API, which is what libjpeg-turbo implements. */
#define JPEG_LIB_VERSION  62

/* libjpeg-turbo version, and the same in integer form. */
#define LIBJPEG_TURBO_VERSION  "3.2.0"
#define LIBJPEG_TURBO_VERSION_NUMBER  3002000

/* Arithmetic coding, both directions.
 *
 * On, because the JPEG standard defines it, some files in the wild use it, and a decoder that cannot read
 * them would report a corrupt file rather than an unsupported one. It costs the two `jcarith`/`jdarith`
 * translation units and nothing at runtime for baseline files. */
#define C_ARITH_CODING_SUPPORTED  1
#define D_ARITH_CODING_SUPPORTED  1

/* In-memory source and destination managers, which is how this codec encodes to and decodes from a
 * ByteArray without touching the filesystem. */
#define MEM_SRCDST_SUPPORTED  1

/* SIMD is off, and that is a deliberate first step rather than an oversight.
 *
 * libjpeg-turbo's SIMD is NASM assembly for x86 and hand-written NEON for arm64, and wiring it up is a
 * separate change from vendoring the library. The C paths are bit-exact with the SIMD ones — the test
 * suite requires that, which is why upstream can ship either — so what is lost is speed, not correctness.
 * Turning it on is a follow-up with its own verification, and it is recorded as such rather than
 * silently left off. */
/* #undef WITH_SIMD */

/* libjpeg-turbo selects data precision at run time now, but downstream code still expects this. 8 is the
 * lossy JPEG default and the only precision this project uses. */
#ifndef BITS_IN_JSAMPLE
#define BITS_IN_JSAMPLE  8
#endif

/* The compiler does not shift signed values as if unsigned. Checked by upstream's configure; true for
 * Clang on every Android ABI this project targets. */
/* #undef RIGHT_SHIFT_IS_UNSIGNED */

#endif /* OSC_JCONFIG_H */