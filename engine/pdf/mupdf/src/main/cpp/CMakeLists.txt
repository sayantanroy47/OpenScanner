# SPDX-License-Identifier: AGPL-3.0-or-later
#
# The PDF engine (M1 plan 1.11-01, ADR-0002): MuPDF 1.28.5, vendored under third_party/mupdf and built from source with
# the pinned NDK - no prebuilt binary. `openscanner.android.native` passes OS_REPO_ROOT, so this file does not count `../`.
#
# What is built is what the app uses and nothing more: the core (fitz), the PDF parser, writer and renderer, the image
# loaders (JPEG through the bundled libjpeg, PNG and TIFF through fitz itself, JBIG2 through jbig2dec), the CCITT fax
# encoder and decoder, FreeType for fonts, and the XPS document handler (FR-CNV-011). No HTML/EPUB/SVG/CBZ, no JavaScript, no OCR, no barcodes, no colour
# management (ICC), no JPEG 2000, no Brotli. The Base 14 fonts are built in; the Noto, CJK and SIL sets are not (TOFU),
# which is why a PDF that uses a font it does not embed may render those glyphs as boxes (docs/DEFERRALS.md).

cmake_minimum_required(VERSION 3.22.1)
project(os_pdf C)

set(MU "${OS_REPO_ROOT}/third_party/mupdf")

# --- FreeType (the same module set MuPDF ships: scripts/freetype/slimftmodules.h) ---
set(FT_SOURCES
    base/ftbase.c base/ftbbox.c base/ftbitmap.c base/ftdebug.c base/ftfstype.c base/ftgasp.c base/ftglyph.c
    base/ftinit.c base/ftstroke.c base/ftsynth.c base/ftsystem.c base/fttype1.c cff/cff.c cid/type1cid.c
    psaux/psaux.c pshinter/pshinter.c psnames/psnames.c raster/raster.c sfnt/sfnt.c smooth/smooth.c
    truetype/truetype.c type1/type1.c)
list(TRANSFORM FT_SOURCES PREPEND "${MU}/thirdparty/freetype/src/")
add_library(os_freetype STATIC ${FT_SOURCES})
target_include_directories(os_freetype PRIVATE "${MU}/thirdparty/freetype/include" "${MU}/scripts/freetype")
target_compile_definitions(os_freetype PRIVATE
    FT_CONFIG_MODULES_H="slimftmodules.h" FT_CONFIG_OPTIONS_H="slimftoptions.h" FT2_BUILD_LIBRARY)
target_compile_options(os_freetype PRIVATE -w -O2)

# --- libjpeg (IJG, bundled by MuPDF) ---
file(GLOB JPEG_SOURCES "${MU}/thirdparty/libjpeg/*.c")
add_library(os_jpeg STATIC ${JPEG_SOURCES})
target_include_directories(os_jpeg PRIVATE "${MU}/thirdparty/libjpeg" "${MU}/scripts/libjpeg")
target_compile_options(os_jpeg PRIVATE -w -O2)

# --- jbig2dec (scanned PDFs often carry JBIG2) ---
file(GLOB JBIG2_SOURCES "${MU}/thirdparty/jbig2dec/*.c")
list(FILTER JBIG2_SOURCES EXCLUDE REGEX "getopt|image_png|image_pbm|jbig2dec\\.c$")
add_library(os_jbig2 STATIC ${JBIG2_SOURCES})
target_include_directories(os_jbig2 PRIVATE "${MU}/thirdparty/jbig2dec" "${MU}/include")
target_compile_definitions(os_jbig2 PRIVATE HAVE_STDINT_H JBIG_EXTERNAL_MEMENTO_H="mupdf/memento.h")
target_compile_options(os_jbig2 PRIVATE -w -O2)

# --- MuPDF itself ---
file(GLOB MU_FITZ "${MU}/source/fitz/*.c")
file(GLOB MU_PDF "${MU}/source/pdf/*.c")
file(GLOB MU_XPS "${MU}/source/xps/*.c")
file(GLOB MU_URW "${MU}/generated/resources/fonts/urw/*.c")
# `muimg.c` is the image-file document handler (a JPEG or PNG opened as a one-page document).
add_library(os_mupdf STATIC ${MU_FITZ} ${MU_PDF} ${MU_XPS} ${MU_URW} "${MU}/source/cbz/muimg.c")
target_include_directories(os_mupdf PUBLIC "${MU}/include")
target_include_directories(os_mupdf PRIVATE
    "${MU}/source/fitz" "${MU}/source/pdf" "${MU}/source/xps"
    "${MU}/thirdparty/freetype/include" "${MU}/scripts/freetype"
    "${MU}/thirdparty/libjpeg" "${MU}/scripts/libjpeg"
    "${MU}/thirdparty/jbig2dec")
target_compile_definitions(os_mupdf PRIVATE
    FT_CONFIG_MODULES_H="slimftmodules.h" FT_CONFIG_OPTIONS_H="slimftoptions.h" FT2_BUILD_LIBRARY
    FZ_ENABLE_PDF=1 FZ_ENABLE_XPS=1 FZ_ENABLE_SVG=0 FZ_ENABLE_CBZ=0 FZ_ENABLE_IMG=1 FZ_ENABLE_HTML=0 FZ_ENABLE_EPUB=0
    FZ_ENABLE_FB2=0 FZ_ENABLE_MOBI=0 FZ_ENABLE_TXT=0 FZ_ENABLE_OFFICE=0 FZ_ENABLE_MD=0 FZ_ENABLE_OCR_OUTPUT=0
    FZ_ENABLE_ODT_OUTPUT=0 FZ_ENABLE_DOCX_OUTPUT=0 FZ_ENABLE_JPX=0 FZ_ENABLE_BROTLI=0 FZ_ENABLE_JS=0 FZ_ENABLE_ICC=0
    FZ_ENABLE_BARCODE=0 FZ_ENABLE_HYPHEN=0 FZ_ENABLE_HYPHEN_ALL=0
    TOFU TOFU_CJK TOFU_CJK_EXT TOFU_CJK_LANG TOFU_EMOJI TOFU_HISTORIC TOFU_SYMBOL TOFU_SIL TOFU_NOTO
    # MuPDF's own builds define NDEBUG outside its debug configuration. Its asserts are developer checks whose code returns
    # safely right after them (pdf-image-rewriter.c's "This should never happen" on an image it did not list), so in an app
    # build they must not abort the process: a debug APK died on Make smaller with one such PDF (Milestone R, round C).
    NDEBUG
   )
# MuPDF's code is warning-clean under its own flags; ours are not the point here.
target_compile_options(os_mupdf PRIVATE -w -O2 -fvisibility=hidden)
# zlib comes with the NDK.
find_library(zlib-lib z)
target_link_libraries(os_mupdf PUBLIC os_freetype os_jpeg os_jbig2 ${zlib-lib} m)

# --- The JNI surface ---
add_library(os_pdf SHARED mupdf_jni.c mupdf_read_jni.c mupdf_edit_jni.c mupdf_annot_jni.c mupdf_tools_jni.c
    mupdf_structure_jni.c text_font.c mupdf_form_jni.c jni_text.c)
# 16 KB page alignment, as for every native library here.
target_link_options(os_pdf PRIVATE "-Wl,-z,max-page-size=16384")
target_compile_options(os_pdf PRIVATE -Wall -Wextra -Werror -O2)
find_library(log-lib log)
target_link_libraries(os_pdf PRIVATE os_mupdf ${log-lib} jnigraphics)
