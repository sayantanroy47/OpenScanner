/*
 * jversion.h for OpenScanner's Android build of libjpeg-turbo 3.2.0.
 *
 * The third generated header. Upstream produces it from `src/jversion.h.in` during its configure step;
 * `src/jerror.c` includes it, so without a copy the library does not compile.
 *
 * The copyright line is the one upstream's template substitutes (@COPYRIGHT_YEAR@), filled in from the
 * release's own `LICENSE.md` — which states 2009-2026 for the libjpeg-turbo project's modifications.
 *
 * The JVERSION strings are upstream's, unchanged: they identify the *libjpeg API* version being emulated —
 * 6b, because `platform/jconfig.h` sets JPEG_LIB_VERSION to 62 — not the libjpeg-turbo release, which is
 * reported separately by LIBJPEG_TURBO_VERSION.
 */

#if JPEG_LIB_VERSION >= 80

#define JVERSION        "8d  15-Jan-2012"

#elif JPEG_LIB_VERSION >= 70

#define JVERSION        "7  27-Jun-2009"

#else

#define JVERSION        "6b  27-Mar-1998"

#endif

#define JCOPYRIGHT \
  "Copyright (C) 2026 The libjpeg-turbo Project and many others"