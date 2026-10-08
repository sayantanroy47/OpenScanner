// SPDX-License-Identifier: AGPL-3.0-or-later
//
// The page filters (M1 plan 1.6-01): the image processing a scan's "look" is made of.
//
// Every operation works **in place on an RGBA_8888 bitmap** through the NDK's jnigraphics, so a 12 megapixel page
// is never copied between the Java heap and native memory more than once. They are deliberately small, classical
// and deterministic: the same pixels and the same parameters give the same bytes on every device, which is what
// lets the preview and the export be the *same code* and what lets a golden image mean something.
//
// What each one is for:
//   gray          luminance only
//   whiteBalance  scale each channel so the paper's own colour becomes white
//   shadows       divide out the slowly varying lighting (a page lit from one side is not a dark page)
//   whiten        stretch the levels so paper becomes paper-white and ink stays ink
//   unsharp       lift the detail a camera softens
//   sauvola       true black-and-white by a local threshold, which is what keeps the dark corner of a shadowed
//                 page from turning into a black blob the way one global threshold does
//   saturate      colour intensity, for whiteboards and colour pages

#include <android/bitmap.h>
#include <jni.h>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <vector>

namespace {

inline uint8_t clamp8(float v) {
    return v <= 0.f ? 0 : (v >= 255.f ? 255 : static_cast<uint8_t>(v + 0.5f));
}

inline int luma(const uint8_t* p) { return (77 * p[0] + 150 * p[1] + 29 * p[2]) >> 8; }

struct Image {
    uint8_t* data;
    int width;
    int height;
    int stride;  // bytes per row
    uint8_t* at(int x, int y) const { return data + static_cast<size_t>(y) * stride + static_cast<size_t>(x) * 4; }
};

// ---------------------------------------------------------------------------------------------------------------

void gray(const Image& im) {
    for (int y = 0; y < im.height; ++y) {
        uint8_t* p = im.at(0, y);
        for (int x = 0; x < im.width; ++x, p += 4) {
            const uint8_t v = static_cast<uint8_t>(luma(p));
            p[0] = p[1] = p[2] = v;
        }
    }
}

void saturate(const Image& im, float factor) {
    for (int y = 0; y < im.height; ++y) {
        uint8_t* p = im.at(0, y);
        for (int x = 0; x < im.width; ++x, p += 4) {
            const float l = static_cast<float>(luma(p));
            for (int c = 0; c < 3; ++c) p[c] = clamp8(l + (p[c] - l) * factor);
        }
    }
}

// The bright quarter of the page is paper; its colour, per channel, is what "white" should have been.
void whiteBalance(const Image& im, float strength) {
    std::vector<uint32_t> histogram(256, 0);
    for (int y = 0; y < im.height; y += 2) {
        const uint8_t* p = im.at(0, y);
        for (int x = 0; x < im.width; x += 2, p += 8) ++histogram[luma(p)];
    }
    const uint64_t total = static_cast<uint64_t>((im.height + 1) / 2) * static_cast<uint64_t>((im.width + 1) / 2);
    uint64_t seen = 0;
    int cut = 255;
    for (int v = 0; v < 256; ++v) {
        seen += histogram[v];
        if (seen * 4 >= total * 3) { cut = v; break; }
    }
    uint64_t sum[3] = {0, 0, 0};
    uint64_t count = 0;
    for (int y = 0; y < im.height; y += 2) {
        const uint8_t* p = im.at(0, y);
        for (int x = 0; x < im.width; x += 2, p += 8) {
            if (luma(p) >= cut) {
                sum[0] += p[0]; sum[1] += p[1]; sum[2] += p[2];
                ++count;
            }
        }
    }
    if (count == 0) return;
    float scale[3];
    for (int c = 0; c < 3; ++c) {
        const float paper = static_cast<float>(sum[c]) / static_cast<float>(count);
        // A dark page has no paper to find; scaling a dark grey to white would invent a glow.
        scale[c] = paper < 110.f ? 1.f : 1.f + (255.f / paper - 1.f) * strength;
    }
    uint8_t lut[3][256];
    for (int c = 0; c < 3; ++c) for (int v = 0; v < 256; ++v) lut[c][v] = clamp8(v * scale[c]);
    for (int y = 0; y < im.height; ++y) {
        uint8_t* p = im.at(0, y);
        for (int x = 0; x < im.width; ++x, p += 4) { p[0] = lut[0][p[0]]; p[1] = lut[1][p[1]]; p[2] = lut[2][p[2]]; }
    }
}

// ------------------------------------------------------------------------------------------------ shadow removal

// Box blur of a float plane, radius r, edges clamped, via running sums: O(1) per pixel.
void boxBlur(std::vector<float>& plane, int w, int h, int r) {
    if (r <= 0 || w < 2 || h < 2) return;
    std::vector<float> tmp(plane.size());
    const float norm = 1.f / static_cast<float>(2 * r + 1);
    for (int y = 0; y < h; ++y) {
        const float* row = &plane[static_cast<size_t>(y) * w];
        float* out = &tmp[static_cast<size_t>(y) * w];
        float acc = 0.f;
        for (int k = -r; k <= r; ++k) acc += row[std::clamp(k, 0, w - 1)];
        for (int x = 0; x < w; ++x) {
            out[x] = acc * norm;
            acc += row[std::min(x + r + 1, w - 1)] - row[std::max(x - r, 0)];
        }
    }
    for (int x = 0; x < w; ++x) {
        float acc = 0.f;
        for (int k = -r; k <= r; ++k) acc += tmp[static_cast<size_t>(std::clamp(k, 0, h - 1)) * w + x];
        for (int y = 0; y < h; ++y) {
            plane[static_cast<size_t>(y) * w + x] = acc * norm;
            acc += tmp[static_cast<size_t>(std::min(y + r + 1, h - 1)) * w + x] -
                   tmp[static_cast<size_t>(std::max(y - r, 0)) * w + x];
        }
    }
}

// Grey dilation (max filter) of radius r, separable.
void dilate(std::vector<float>& plane, int w, int h, int r) {
    if (r <= 0) return;
    std::vector<float> tmp(plane.size());
    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            float m = 0.f;
            for (int k = std::max(0, x - r); k <= std::min(w - 1, x + r); ++k) m = std::max(m, plane[static_cast<size_t>(y) * w + k]);
            tmp[static_cast<size_t>(y) * w + x] = m;
        }
    }
    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            float m = 0.f;
            for (int k = std::max(0, y - r); k <= std::min(h - 1, y + r); ++k) m = std::max(m, tmp[static_cast<size_t>(k) * w + x]);
            plane[static_cast<size_t>(y) * w + x] = m;
        }
    }
}

// A page's lighting varies slowly; its ink varies fast. A grey *closing* at low resolution (dilate: ink vanishes
// into the surrounding paper), then a blur (the staircase of the dilation softens), is the page's lighting alone.
// Dividing the page by it flattens the light and leaves the ink.
void removeShadows(const Image& im, float strength) {
    const int block = std::max(1, std::min(im.width, im.height) / 140);
    const int lw = std::max(2, im.width / block);
    const int lh = std::max(2, im.height / block);
    std::vector<float> background[3];
    for (int c = 0; c < 3; ++c) {
        std::vector<float> plane(static_cast<size_t>(lw) * lh);
        for (int ly = 0; ly < lh; ++ly) {
            for (int lx = 0; lx < lw; ++lx) {
                int x0 = lx * im.width / lw, x1 = std::max(x0 + 1, (lx + 1) * im.width / lw);
                int y0 = ly * im.height / lh, y1 = std::max(y0 + 1, (ly + 1) * im.height / lh);
                uint32_t sum = 0, n = 0;
                const int stepX = std::max(1, (x1 - x0) / 4), stepY = std::max(1, (y1 - y0) / 4);
                for (int y = y0; y < y1; y += stepY) for (int x = x0; x < x1; x += stepX) { sum += im.at(x, y)[c]; ++n; }
                plane[static_cast<size_t>(ly) * lw + lx] = static_cast<float>(sum) / static_cast<float>(std::max<uint32_t>(1, n));
            }
        }
        // The ink at this scale is a few low-resolution pixels wide, so a dilation of that radius removes it.
        dilate(plane, lw, lh, 3);
        boxBlur(plane, lw, lh, 3);
        boxBlur(plane, lw, lh, 3);
        background[c] = std::move(plane);
    }
    for (int y = 0; y < im.height; ++y) {
        uint8_t* p = im.at(0, y);
        const float fy = (static_cast<float>(y) + 0.5f) * lh / im.height - 0.5f;
        const int y0 = std::clamp(static_cast<int>(std::floor(fy)), 0, lh - 1);
        const int y1 = std::min(y0 + 1, lh - 1);
        const float wy = std::clamp(fy - static_cast<float>(y0), 0.f, 1.f);
        for (int x = 0; x < im.width; ++x, p += 4) {
            const float fx = (static_cast<float>(x) + 0.5f) * lw / im.width - 0.5f;
            const int x0 = std::clamp(static_cast<int>(std::floor(fx)), 0, lw - 1);
            const int x1 = std::min(x0 + 1, lw - 1);
            const float wx = std::clamp(fx - static_cast<float>(x0), 0.f, 1.f);
            for (int c = 0; c < 3; ++c) {
                const std::vector<float>& b = background[c];
                const float top = b[static_cast<size_t>(y0) * lw + x0] * (1 - wx) + b[static_cast<size_t>(y0) * lw + x1] * wx;
                const float bottom = b[static_cast<size_t>(y1) * lw + x0] * (1 - wx) + b[static_cast<size_t>(y1) * lw + x1] * wx;
                const float bg = std::max(24.f, top * (1 - wy) + bottom * wy);
                const float flat = p[c] * 255.f / bg;
                p[c] = clamp8(p[c] + (flat - p[c]) * strength);
            }
        }
    }
}

// Paper becomes paper-white, ink stays ink, and the levels in between keep their order.
void whiten(const Image& im, float strength) {
    std::vector<uint32_t> histogram(256, 0);
    uint64_t total = 0;
    for (int y = 0; y < im.height; y += 2) {
        const uint8_t* p = im.at(0, y);
        for (int x = 0; x < im.width; x += 2, p += 8) { ++histogram[luma(p)]; ++total; }
    }
    if (total == 0) return;
    auto percentile = [&](double q) {
        uint64_t seen = 0;
        for (int v = 0; v < 256; ++v) { seen += histogram[v]; if (static_cast<double>(seen) >= q * static_cast<double>(total)) return v; }
        return 255;
    };
    const float white = static_cast<float>(percentile(0.60));
    const float black = static_cast<float>(percentile(0.01));
    if (white - black < 32.f) return;  // no contrast to stretch: a blank or photographic page is left alone
    uint8_t lut[256];
    for (int v = 0; v < 256; ++v) {
        float t = std::clamp((static_cast<float>(v) - black) / (white - black), 0.f, 1.f);
        // A smooth knee near the top: paper in 0.80..1.0 goes the rest of the way to white.
        const float knee = std::clamp((t - 0.80f) / 0.20f, 0.f, 1.f);
        t = t + (1.f - t) * knee * knee * (3.f - 2.f * knee);
        lut[v] = clamp8((static_cast<float>(v) + (t * 255.f - static_cast<float>(v)) * strength));
    }
    for (int y = 0; y < im.height; ++y) {
        uint8_t* p = im.at(0, y);
        for (int x = 0; x < im.width; ++x, p += 4) { p[0] = lut[p[0]]; p[1] = lut[p[1]]; p[2] = lut[p[2]]; }
    }
}

// Unsharp mask: add back the difference between the picture and a blurred copy of it.
void unsharp(const Image& im, float amount, int radius) {
    if (amount <= 0.f) return;
    const int w = im.width, h = im.height;
    std::vector<float> plane(static_cast<size_t>(w) * h);
    for (int c = 0; c < 3; ++c) {
        for (int y = 0; y < h; ++y) { const uint8_t* p = im.at(0, y); for (int x = 0; x < w; ++x) plane[static_cast<size_t>(y) * w + x] = p[x * 4 + c]; }
        std::vector<float> blur = plane;
        for (int pass = 0; pass < 3; ++pass) boxBlur(blur, w, h, std::max(1, radius));
        for (int y = 0; y < h; ++y) {
            uint8_t* p = im.at(0, y);
            for (int x = 0; x < w; ++x) {
                const float v = plane[static_cast<size_t>(y) * w + x];
                p[x * 4 + c] = clamp8(v + amount * (v - blur[static_cast<size_t>(y) * w + x]));
            }
        }
    }
}

// Sauvola local threshold: t = m * (1 + k * (s / R - 1)), with m and s the mean and standard deviation of the
// window around the pixel. A local mean follows the lighting; the standard-deviation term keeps blank paper white
// instead of turning its noise into speckle. Window sums come from sliding column and row accumulators, so the cost
// is a handful of additions per pixel whatever the window.
void sauvola(const Image& im, int window, float k) {
    const int w = im.width, h = im.height;
    const int r = std::max(1, window / 2);
    std::vector<uint8_t> lum(static_cast<size_t>(w) * h);
    for (int y = 0; y < h; ++y) { const uint8_t* p = im.at(0, y); for (int x = 0; x < w; ++x, p += 4) lum[static_cast<size_t>(y) * w + x] = static_cast<uint8_t>(luma(p)); }
    std::vector<int64_t> colSum(w, 0), colSq(w, 0);
    auto addRow = [&](int row, int sign) {
        const int yy = std::clamp(row, 0, h - 1);
        const uint8_t* l = &lum[static_cast<size_t>(yy) * w];
        for (int x = 0; x < w; ++x) { colSum[x] += sign * l[x]; colSq[x] += sign * static_cast<int64_t>(l[x]) * l[x]; }
    };
    for (int k2 = -r; k2 <= r; ++k2) addRow(k2, 1);
    const float area = static_cast<float>((2 * r + 1) * (2 * r + 1));
    for (int y = 0; y < h; ++y) {
        int64_t sum = 0, sq = 0;
        for (int k2 = -r; k2 <= r; ++k2) { const int xx = std::clamp(k2, 0, w - 1); sum += colSum[xx]; sq += colSq[xx]; }
        uint8_t* p = im.at(0, y);
        for (int x = 0; x < w; ++x, p += 4) {
            const float mean = static_cast<float>(sum) / area;
            const float variance = std::max(0.f, static_cast<float>(sq) / area - mean * mean);
            const float sd = std::sqrt(variance);
            const float threshold = mean * (1.f + k * (sd / 128.f - 1.f));
            const uint8_t v = lum[static_cast<size_t>(y) * w + x] > threshold ? 255 : 0;
            p[0] = p[1] = p[2] = v;
            const int add = std::min(x + r + 1, w - 1), drop = std::max(x - r, 0);
            sum += colSum[add] - colSum[drop];
            sq += colSq[add] - colSq[drop];
        }
        addRow(y - r, -1);
        addRow(y + r + 1, 1);
    }
}

}  // namespace

extern "C" {

// op: 0 gray, 1 whiteBalance, 2 shadows, 3 whiten, 4 unsharp(amount, radius), 5 sauvola(window, k), 6 saturate
JNIEXPORT jint JNICALL
Java_app_openscanner_engine_imaging_filters_NativeFilters_nativeApply(JNIEnv* env, jclass, jobject bitmap, jint op,
                                                                      jfloat a, jfloat b) {
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) return -1;
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) return -2;
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS || pixels == nullptr) return -3;
    const Image im{static_cast<uint8_t*>(pixels), static_cast<int>(info.width), static_cast<int>(info.height),
                   static_cast<int>(info.stride)};
    switch (op) {
        case 0: gray(im); break;
        case 1: whiteBalance(im, a); break;
        case 2: removeShadows(im, a); break;
        case 3: whiten(im, a); break;
        case 4: unsharp(im, a, static_cast<int>(b)); break;
        case 5: sauvola(im, static_cast<int>(a), b); break;
        case 6: saturate(im, a); break;
        default: AndroidBitmap_unlockPixels(env, bitmap); return -4;
    }
    AndroidBitmap_unlockPixels(env, bitmap);
    return 0;
}

}  // extern "C"
