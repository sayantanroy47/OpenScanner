// SPDX-License-Identifier: AGPL-3.0-or-later
//
// Text across JNI for the PDF engine (see jni_text.h). The UTF-16 of a Java string is converted here, in both directions,
// so no text crosses as modified UTF-8.

#include "jni_text.h"

#include <stdlib.h>
#include <string.h>

#include "mupdf/fitz.h"

// GetStringChars gives the UTF-16 units; a surrogate pair is one character, and a lone surrogate (which has no UTF-8 form)
// becomes U+FFFD.
char *os_utf8_of(JNIEnv *env, jstring text) {
    jsize units = (*env)->GetStringLength(env, text);
    const jchar *chars = (*env)->GetStringChars(env, text, NULL);
    if (chars == NULL) return NULL;
    char *out = (char *)malloc((size_t)units * 3 + 1);
    if (out != NULL) {
        size_t n = 0;
        for (jsize i = 0; i < units; i++) {
            unsigned rune = chars[i];
            if (rune >= 0xD800u && rune <= 0xDBFFu && i + 1 < units && chars[i + 1] >= 0xDC00u && chars[i + 1] <= 0xDFFFu) {
                rune = 0x10000u + ((rune - 0xD800u) << 10) + ((unsigned)chars[i + 1] - 0xDC00u);
                i++;
            } else if (rune >= 0xD800u && rune <= 0xDFFFu) {
                rune = 0xFFFDu;  // a lone surrogate has no UTF-8 form
            }
            n += (size_t)fz_runetochar(out + n, (int)rune);
        }
        out[n] = '\0';
    }
    (*env)->ReleaseStringChars(env, text, chars);
    return out;
}

// NewStringUTF wants modified UTF-8 and CheckJNI aborts on a four-byte sequence (an emoji in a bookmark title, say), so the
// text is decoded to UTF-16 here and handed to NewString. A bad byte reads as U+FFFD (fz_chartorunen), never as invalid text.
jstring os_jstring_of(JNIEnv *env, const char *utf8) {
    size_t length = strlen(utf8);
    jchar *units = (jchar *)malloc(sizeof(jchar) * (length * 2 + 1));
    if (units == NULL) {
        jclass oom = (*env)->FindClass(env, "java/lang/OutOfMemoryError");
        if (oom != NULL) (*env)->ThrowNew(env, oom, "out of memory reading text");
        return NULL;
    }
    jsize n = 0;
    for (size_t i = 0; i < length;) {
        int rune = 0;
        int used = fz_chartorunen(&rune, utf8 + i, length - i);
        if (used <= 0) break;
        i += (size_t)used;
        if (rune >= 0x10000 && rune <= 0x10FFFF) {
            units[n++] = (jchar)(0xD800 + ((rune - 0x10000) >> 10));
            units[n++] = (jchar)(0xDC00 + ((rune - 0x10000) & 0x3FF));
        } else {
            units[n++] = (jchar)(rune > 0x10FFFF || rune < 0 ? 0xFFFD : rune);
        }
    }
    jstring result = (*env)->NewString(env, units, n);
    free(units);
    return result;
}

// Whether a character can be drawn by the appearance writers of form fields and free-text comments, which draw with the standard
// Helvetica (/Helv): printable ASCII, the tab and line breaks, Latin-1, Greek, Cyrillic and
// the punctuation the standard fonts carry. This mirrors FormScripts.canDraw on the Kotlin side (A4e-D1). Other scripts are drawn as
// replacement glyphs, or not at all, while the value still changes, so they are refused instead.
static int standard_font_codepoint(unsigned int cp) {
    if (cp == 0x09 || cp == 0x0A || cp == 0x0D) return 1;
    if (cp >= 0x20 && cp <= 0x7E) return 1;
    if (cp >= 0xA0 && cp <= 0xFF) return 1;
    if (cp >= 0x0370 && cp <= 0x03FF) return 1;
    if (cp >= 0x0400 && cp <= 0x04FF) return 1;
    switch (cp) {
        case 0x20AC: case 0x2013: case 0x2014: case 0x2018: case 0x2019: case 0x201A: case 0x201C: case 0x201D:
        case 0x201E: case 0x2022: case 0x2026: case 0x2030: case 0x2039: case 0x203A:
            return 1;
        default:
            return 0;
    }
}

// Whether every character of the UTF-8 `text` is drawable (see standard_font_codepoint). A byte that is not valid UTF-8 is not drawable.
int os_standard_font_drawable(const char *text) {
    const unsigned char *s = (const unsigned char *)text;
    while (*s) {
        unsigned int cp;
        int extra;
        if (*s < 0x80) {
            cp = *s;
            extra = 0;
        } else if ((*s & 0xE0) == 0xC0) {
            cp = *s & 0x1F;
            extra = 1;
        } else if ((*s & 0xF0) == 0xE0) {
            cp = *s & 0x0F;
            extra = 2;
        } else if ((*s & 0xF8) == 0xF0) {
            cp = *s & 0x07;
            extra = 3;
        } else {
            return 0;
        }
        s++;
        for (; extra > 0; extra--) {
            if ((*s & 0xC0) != 0x80) return 0;
            cp = (cp << 6) | (*s & 0x3F);
            s++;
        }
        if (!standard_font_codepoint(cp)) return 0;
    }
    return 1;
}
