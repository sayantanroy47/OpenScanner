/* SPDX-License-Identifier: AGPL-3.0-or-later */
/*
 * jconfigint.h for OpenScanner's Android build of libjpeg-turbo 3.2.0.
 *
 * The second of the two generated headers; see jconfig.h beside this file for why they are written out
 * rather than configured.
 */
#ifndef OSC_JCONFIGINT_H
#define OSC_JCONFIGINT_H

/* No build number: this is a vendored release, not a libjpeg-turbo CI build. */
#define BUILD  ""

/* Empty, because this library is linked statically into one shared object and nothing else loads it.
 * Upstream uses this to hide symbols; leaving it empty keeps the symbols visible to the JNI layer in
 * `codec_probe.c`, which is the only thing that calls them. */
#define HIDDEN

/* Clang's inline keyword and inlining attributes. */
#define INLINE  __inline__ __attribute__((always_inline))
#define THREAD_LOCAL  __thread

#define PACKAGE_NAME  "libjpeg-turbo"
#define VERSION  "3.2.0"

/* 64-bit on every ABI this project builds: arm64-v8a and x86_64 are LP64, and armeabi-v7a is ILP32 —
 * which is why this is not simply `8`. It must match the target, and the target is per-ABI. */
#if defined(__LP64__)
#define SIZEOF_SIZE_T  8
#else
#define SIZEOF_SIZE_T  4
#endif

/* Clang has __builtin_ctzl, and it is used by the bit-reading fast paths. */
#define HAVE_BUILTIN_CTZL

#define FALLTHROUGH  __attribute__((fallthrough));

#ifndef BITS_IN_JSAMPLE
#define BITS_IN_JSAMPLE  8
#endif

/* These are defined on the command line by the build so the 8-bit configuration is explicit. Nothing
 * here undefines them, because the build is the one place that decides. */

#endif /* OSC_JCONFIGINT_H */