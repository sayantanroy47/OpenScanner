// SPDX-License-Identifier: AGPL-3.0-or-later
//
// Text across JNI for the PDF engine. Java's GetStringUTFChars and NewStringUTF speak modified UTF-8, where a character
// outside the BMP (an emoji, some CJK) is two three-byte surrogates and NUL is two bytes; MuPDF, file names and PDF passwords
// speak standard UTF-8. Every string that crosses goes through these two instead. See jni_text.c.

#ifndef OS_JNI_TEXT_H
#define OS_JNI_TEXT_H

#include <jni.h>

/** A Java string as standard UTF-8 (malloc'd, the caller frees it), or NULL when out of memory. */
char *os_utf8_of(JNIEnv *env, jstring text);

/** A Java string from standard UTF-8 (what MuPDF gives), or NULL with a Java exception pending when out of memory. */
jstring os_jstring_of(JNIEnv *env, const char *utf8);

/**
 * Whether every character of the UTF-8 [text] can be drawn with the standard Helvetica that form fields and free-text comments are
 * drawn with (A4e-D1): ASCII, Latin-1, Greek, Cyrillic and common punctuation. 0 for any other script and for bytes that are not
 * UTF-8; MuPDF would draw such text as missing glyphs while the stored value changed.
 */
int os_standard_font_drawable(const char *text);

#endif  // OS_JNI_TEXT_H
