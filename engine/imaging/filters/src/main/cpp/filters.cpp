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
//   binarize      true black-and-white against the page's own lighting, so a shadowed corner stays readable
//                 and thin print is kept
//   saturate      colour intensity, for whiteboards and colour pages

#include <android/bitmap.h>
#include <jni.h>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <new>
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

// The brightest tenth of the page is paper; its colour, per channel, is the light's cast. Each channel is scaled to the
// paper's brightest channel, which removes the cast without inventing brightness. Strongly coloured paper (a yellow or
// orange form) is the document's own colour, not a cast, so the correction fades out as the paper's colour gets stronger.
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
        if (seen * 10 >= total * 9) { cut = v; break; }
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
    float paper[3];
    for (int c = 0; c < 3; ++c) paper[c] = std::max(1.f, static_cast<float>(sum[c]) / static_cast<float>(count));
    // A dark page has no paper to find; scaling a dark grey up would invent a glow.
    if ((paper[0] + paper[1] + paper[2]) / 3.f < 90.f) return;
    const float brightest = std::max({paper[0], paper[1], paper[2]});
    const float dimmest = std::min({paper[0], paper[1], paper[2]});
    strength *= std::clamp((1.5f - brightest / dimmest) / 0.25f, 0.f, 1.f);
    if (strength <= 0.f) return;
    uint8_t lut[3][256];
    for (int c = 0; c < 3; ++c) {
        const float scale = std::min(1.6f, 1.f + (brightest / paper[c] - 1.f) * strength);
        for (int v = 0; v < 256; ++v) lut[c][v] = clamp8(v * scale);
    }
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

// Grey dilation (max filter, [grow] true) or erosion (min filter) of radius r, separable.
void morph(std::vector<float>& plane, int w, int h, int r, bool grow) {
    if (r <= 0) return;
    std::vector<float> tmp(plane.size());
    auto pick = [grow](float a, float b) { return grow ? std::max(a, b) : std::min(a, b); };
    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            float m = plane[static_cast<size_t>(y) * w + x];
            for (int k = std::max(0, x - r); k <= std::min(w - 1, x + r); ++k) m = pick(m, plane[static_cast<size_t>(y) * w + k]);
            tmp[static_cast<size_t>(y) * w + x] = m;
        }
    }
    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            float m = tmp[static_cast<size_t>(y) * w + x];
            for (int k = std::max(0, y - r); k <= std::min(h - 1, y + r); ++k) m = pick(m, tmp[static_cast<size_t>(k) * w + x]);
            plane[static_cast<size_t>(y) * w + x] = m;
        }
    }
}

// The page's lighting, as a small luminance plane: what the paper's brightness would be at each point if nothing were
// printed on it. The page is reduced to about 200 pixels on its short side, where ink is a pixel or two wide; a grey
// closing (dilate, so ink vanishes into the paper around it; erode, so the paper keeps its extent) removes the ink, and
// two blurs soften the closing's staircase.
struct Background {
    std::vector<float> plane;
    int w = 0;
    int h = 0;
    std::vector<int> x0, x1;
    std::vector<float> wx;

    // The brightest common paper, robust to a few blown pixels.
    float paperLevel() const {
        std::vector<float> sorted(plane);
        const size_t at = sorted.size() * 95 / 100;
        std::nth_element(sorted.begin(), sorted.begin() + static_cast<long>(at), sorted.end());
        return sorted[at];
    }
};

Background background(const Image& im) {
    Background bg;
    const float f = 200.f / static_cast<float>(std::max(1, std::min(im.width, im.height)));
    bg.w = std::max(2, static_cast<int>(std::lround(im.width * f)));
    bg.h = std::max(2, static_cast<int>(std::lround(im.height * f)));
    bg.plane.assign(static_cast<size_t>(bg.w) * bg.h, 0.f);
    for (int ly = 0; ly < bg.h; ++ly) {
        const int y0 = ly * im.height / bg.h, y1 = std::max(y0 + 1, (ly + 1) * im.height / bg.h);
        for (int lx = 0; lx < bg.w; ++lx) {
            const int x0 = lx * im.width / bg.w, x1 = std::max(x0 + 1, (lx + 1) * im.width / bg.w);
            uint32_t sum = 0, n = 0;
            const int stepX = std::max(1, (x1 - x0) / 4), stepY = std::max(1, (y1 - y0) / 4);
            for (int y = y0; y < y1; y += stepY) for (int x = x0; x < x1; x += stepX) { sum += luma(im.at(x, y)); ++n; }
            bg.plane[static_cast<size_t>(ly) * bg.w + lx] = static_cast<float>(sum) / static_cast<float>(std::max<uint32_t>(1, n));
        }
    }
    morph(bg.plane, bg.w, bg.h, 4, true);
    morph(bg.plane, bg.w, bg.h, 4, false);
    boxBlur(bg.plane, bg.w, bg.h, 5);
    boxBlur(bg.plane, bg.w, bg.h, 5);
    bg.x0.resize(im.width);
    bg.x1.resize(im.width);
    bg.wx.resize(im.width);
    for (int x = 0; x < im.width; ++x) {
        const float fx = (static_cast<float>(x) + 0.5f) * bg.w / im.width - 0.5f;
        bg.x0[x] = std::clamp(static_cast<int>(std::floor(fx)), 0, bg.w - 1);
        bg.x1[x] = std::min(bg.x0[x] + 1, bg.w - 1);
        bg.wx[x] = std::clamp(fx - static_cast<float>(bg.x0[x]), 0.f, 1.f);
    }
    return bg;
}

// One row of the background at full resolution, bilinearly.
void backgroundRow(const Background& bg, int y, int height, std::vector<float>& row) {
    const float fy = (static_cast<float>(y) + 0.5f) * bg.h / height - 0.5f;
    const int y0 = std::clamp(static_cast<int>(std::floor(fy)), 0, bg.h - 1);
    const int y1 = std::min(y0 + 1, bg.h - 1);
    const float wy = std::clamp(fy - static_cast<float>(y0), 0.f, 1.f);
    const float* a = &bg.plane[static_cast<size_t>(y0) * bg.w];
    const float* b = &bg.plane[static_cast<size_t>(y1) * bg.w];
    for (size_t x = 0; x < row.size(); ++x) {
        const float top = a[bg.x0[x]] * (1 - bg.wx[x]) + a[bg.x1[x]] * bg.wx[x];
        const float bottom = b[bg.x0[x]] * (1 - bg.wx[x]) + b[bg.x1[x]] * bg.wx[x];
        row[x] = top * (1 - wy) + bottom * wy;
    }
}

// Dividing the page by its lighting flattens the light and leaves the ink. One gain per pixel, from luminance, is applied
// to all three channels, so colours keep their hue. A background far darker than the paper is a picture printed on the
// page, not a shadow, so it is lifted only as far as a deep shadow would be: that is what stops a photograph or a bold
// heading from being bleached into a grey smear with a halo round it.
void removeShadows(const Image& im, float strength) {
    const Background bg = background(im);
    const float paper = bg.paperLevel();
    if (paper < 24.f) return;
    const float floorLevel = paper * 0.55f;
    std::vector<float> row(im.width);
    for (int y = 0; y < im.height; ++y) {
        backgroundRow(bg, y, im.height, row);
        uint8_t* p = im.at(0, y);
        for (int x = 0; x < im.width; ++x, p += 4) {
            const float gain = 1.f + (paper / std::max(row[x], floorLevel) - 1.f) * strength;
            p[0] = clamp8(p[0] * gain);
            p[1] = clamp8(p[1] * gain);
            p[2] = clamp8(p[2] * gain);
        }
    }
}

// Paper becomes paper-white, ink becomes ink-black, and the levels in between keep their order. The paper is the
// brightest *common* tone (the peak of the upper half of the histogram), not a fixed percentile: a page that is mostly
// print would otherwise have a mid-tone taken for its paper and blown out. A gentle gamma darkens the mid-tones, which is
// where faint print and pencil live, while the paper stays white.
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
    const int median = percentile(0.50);
    int paper = median;
    double best = -1.0;
    for (int v = median; v < 256; ++v) {
        double smooth = 0.0;
        for (int k = -4; k <= 4; ++k) smooth += histogram[std::clamp(v + k, 0, 255)];
        if (smooth > best) { best = smooth; paper = v; }
    }
    const float white = static_cast<float>(std::max(paper - 4, 96));
    const float black = static_cast<float>(percentile(0.015));
    if (white - black < 40.f) return;  // no contrast to stretch: a blank or photographic page is left alone
    uint8_t lut[256];
    for (int v = 0; v < 256; ++v) {
        float t = std::clamp((static_cast<float>(v) - black) / (white - black), 0.f, 1.f);
        t = std::pow(t, 1.5f);
        lut[v] = clamp8(static_cast<float>(v) + (t * 255.f - static_cast<float>(v)) * strength);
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

// True black and white. A pixel is ink when it is clearly darker than the paper *under the same light* (the lighting
// background above), or a little darker than its neighbourhood and not far off: the first catches print anywhere on a
// shadowed page, the second catches thin and faint strokes the ratio alone would drop. Measuring against the lighting
// rather than a local mean (Sauvola) is what keeps thin text: a local mean inside a line of text is pulled down by the
// text itself, and the old threshold erased most of a form's printing.
void binarize(const Image& im, int window) {
    const int w = im.width, h = im.height;
    const Background bg = background(im);
    std::vector<float> lum(static_cast<size_t>(w) * h);
    for (int y = 0; y < h; ++y) {
        const uint8_t* p = im.at(0, y);
        for (int x = 0; x < w; ++x, p += 4) lum[static_cast<size_t>(y) * w + x] = static_cast<float>(luma(p));
    }
    std::vector<float> mean(lum);
    boxBlur(mean, w, h, std::max(1, window / 2));
    std::vector<float> row(w);
    for (int y = 0; y < h; ++y) {
        backgroundRow(bg, y, h, row);
        uint8_t* p = im.at(0, y);
        for (int x = 0; x < w; ++x, p += 4) {
            const size_t i = static_cast<size_t>(y) * w + x;
            const float ratio = lum[i] / std::max(row[x], 60.f);
            const bool ink = ratio < 0.78f || (lum[i] < mean[i] - 14.f && ratio < 0.9f);
            p[0] = p[1] = p[2] = ink ? 0 : 255;
        }
    }
}

}  // namespace

extern "C" {

// op: 0 gray, 1 whiteBalance, 2 shadows, 3 whiten, 4 unsharp(amount, radius), 5 binarize(window), 6 saturate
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
    // A full page's working planes are tens of megabytes; on a phone short of memory an allocation can fail. An exception
    // must not cross the JNI boundary (it ends the process) or leave the bitmap locked, so it becomes a status instead.
    jint status = 0;
    try {
        switch (op) {
            case 0: gray(im); break;
            case 1: whiteBalance(im, a); break;
            case 2: removeShadows(im, a); break;
            case 3: whiten(im, a); break;
            case 4: unsharp(im, a, static_cast<int>(b)); break;
            case 5: binarize(im, static_cast<int>(a)); break;
            case 6: saturate(im, a); break;
            default: status = -4; break;
        }
    } catch (const std::bad_alloc&) {
        status = -5;
    } catch (...) {
        status = -6;
    }
    AndroidBitmap_unlockPixels(env, bitmap);
    return status;
}

}  // extern "C"
