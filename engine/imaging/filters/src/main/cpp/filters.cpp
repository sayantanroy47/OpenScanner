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
//   whiten        stretch the levels so paper becomes paper-white and ink stays ink (a page whose paper is a strong
//                 colour, a red cover, keeps it: SH2)
//   unsharp       lift the detail a camera softens
//   binarize      true black-and-white against the page's own lighting, so a shadowed corner stays readable
//                 and thin print is kept
//   saturate      colour intensity, for whiteboards and colour pages
//   lighting      the shadow model's two native halves (SH1): its input, the page squashed to a small square, and
//                 relight, which divides the page by the lighting the model answered (hand and book shadows too)

#include <android/bitmap.h>
#include <jni.h>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <new>
#include <vector>

namespace {

// How strongly coloured a cell or pixel must be to count as coloured print rather than grey paper or a tinted shadow
// (saturationOf): from kColourLo it starts to count, from kColourHi fully. A shadow's own tint (blue skylight, warm bounce)
// measures up to about 0.3, a red cover 1.5, a teal or purple print 0.45-1.3 (SH2, audit3/SH2.md).
constexpr float kColourLo = 0.3f;
constexpr float kColourHi = 0.6f;

// The paper's colour, as its brightest channel's lead over its luminance (levels), from which whiten stops stretching the
// page: white paper measures 0-11 after the white balance, white paper under a warm or blue light without one (Lighten) up
// to 42, a purple cover 47 and a red one 107 (SH2).
constexpr float kPaperColourLo = 24.f;
constexpr float kPaperColourHi = 60.f;

// A single pixel's saturation in whiten is measured against at least this luminance, so the camera's colour noise on dark ink
// (a few levels of offset on luminance 30) is not taken for colour.
constexpr float kDarkColourFloor = 48.f;

// Soft black and white (binarizeSoft): the S-curve's ends as shares of the span from the local ink level to the paper, the span
// under which a neighbourhood counts as bare paper, and the share of the paper under which a pixel is black wherever it is.
constexpr float kSoftLo = 0.5f;
constexpr float kSoftHi = 0.75f;
constexpr float kSoftPaper = 0.85f;
constexpr float kSoftFlat = 0.15f;
constexpr float kSoftBlack = 0.4f;
// Before the curve the soft black and white lifts the detail at the scale of a small glyph's strokes (an unsharp mask of
// kSoftSharpen, Gaussian sigma kSoftSharpenScale of the window: 1.6 px on an A4 300 dpi page, 0.7 px on a phone-screen render, so
// preview and export look alike). R4 F2: blurred small dense print (a 300 dpi magazine scan, kanji 28 px tall with furigana) had
// the gaps inside its strokes no brighter than the curve's dark end, so dense kanji closed into blots and thin strokes and
// furigana broke up; lifting the gaps above their neighbourhood and the thin strokes below it keeps both.
constexpr float kSoftSharpen = 3.f;
constexpr float kSoftSharpenScale = 0.019f;

inline uint8_t clamp8(float v) {
    return v <= 0.f ? 0 : (v >= 255.f ? 255 : static_cast<uint8_t>(v + 0.5f));
}

inline uint8_t clampByte(int v) { return static_cast<uint8_t>(std::clamp(v, 0, 255)); }

inline int luma(const uint8_t* p) { return (77 * p[0] + 150 * p[1] + 29 * p[2]) >> 8; }

inline float smoothstep(float x, float lo, float hi) {
    const float t = std::clamp((x - lo) / (hi - lo), 0.f, 1.f);
    return t * t * (3.f - 2.f * t);
}

// How far a colour is from its own grey, over its brightness (relight's measure), floored at 16 so near-black is not called
// colourful.
inline float saturationOf(float r, float g, float b) {
    const float y = 0.299f * r + 0.587f * g + 0.114f * b;
    return std::sqrt((r - y) * (r - y) + (g - y) * (g - y) + (b - y) * (b - y)) / std::max(y, 16.f);
}

// 0 for grey paper and a tinted shadow, 1 for clearly coloured print.
inline float colourWeight(float sat) { return smoothstep(sat, kColourLo, kColourHi); }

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

// Box blur of a float plane, radius r, edges clamped, via running sums: O(1) per pixel. [tmp] is the working plane, kept by
// the caller so a blur run several times (the lighting estimate's two passes) allocates it once. The unsharp mask does not
// use this: it streams the same arithmetic row by row (BlurStream), so its page is never a float plane.
void boxBlur(std::vector<float>& plane, int w, int h, int r, std::vector<float>& tmp) {
    if (r <= 0 || w < 2 || h < 2) return;
    tmp.resize(plane.size());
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
    // The vertical pass walks the plane a row at a time with one running sum per column: walking it a column at a time
    // touched a new cache line on every step, and on a 12 MP page that was most of the unsharp mask's three seconds (now
    // 0.6 s on the host harness). Each column's sums are the same additions in the same order, so the result is bit-identical.
    std::vector<float> acc(static_cast<size_t>(w), 0.f);
    for (int k = -r; k <= r; ++k) {
        const float* in = &tmp[static_cast<size_t>(std::clamp(k, 0, h - 1)) * w];
        for (int x = 0; x < w; ++x) acc[x] += in[x];
    }
    for (int y = 0; y < h; ++y) {
        float* out = &plane[static_cast<size_t>(y) * w];
        const float* add = &tmp[static_cast<size_t>(std::min(y + r + 1, h - 1)) * w];
        const float* drop = &tmp[static_cast<size_t>(std::max(y - r, 0)) * w];
        for (int x = 0; x < w; ++x) {
            out[x] = acc[x] * norm;
            acc[x] += add[x] - drop[x];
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
// printed on it. A clearly coloured cell is measured by its brightest channel rather than its luminance: a red cover is as
// bright as paper in its red channel, and read by luminance it looked like a deep shadow, so the cover was lifted 1.3x, its
// red clipped and the rest rose to pink (SH2, D5-019). Grey cells and tinted shadows keep their luminance. The page is reduced to about 200 pixels on its short side, where ink is a pixel or two wide; a grey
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
            uint32_t sum = 0, n = 0, sr = 0, sg = 0, sb = 0;
            const int stepX = std::max(1, (x1 - x0) / 4), stepY = std::max(1, (y1 - y0) / 4);
            for (int y = y0; y < y1; y += stepY) {
                for (int x = x0; x < x1; x += stepX) {
                    const uint8_t* p = im.at(x, y);
                    sum += luma(p);
                    sr += p[0];
                    sg += p[1];
                    sb += p[2];
                    ++n;
                }
            }
            const float k = 1.f / static_cast<float>(std::max<uint32_t>(1, n));
            const float y = static_cast<float>(sum) * k;
            const float r = static_cast<float>(sr) * k, g = static_cast<float>(sg) * k, b = static_cast<float>(sb) * k;
            const float bright = std::max({r, g, b});
            bg.plane[static_cast<size_t>(ly) * bg.w + lx] = y + std::max(0.f, bright - y) * colourWeight(saturationOf(r, g, b));
        }
    }
    morph(bg.plane, bg.w, bg.h, 4, true);
    morph(bg.plane, bg.w, bg.h, 4, false);
    std::vector<float> scratch;
    boxBlur(bg.plane, bg.w, bg.h, 5, scratch);
    boxBlur(bg.plane, bg.w, bg.h, 5, scratch);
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
//
// After the shadow model has relit the page (SH1), [capAtPaper] keeps the pass from lifting any pixel above the paper: the
// page is already evenly lit, and next to a large dark block the blurred background dips, which lifted the paper beside
// the block into a bright rim.
void removeShadows(const Image& im, float strength, bool capAtPaper = false) {
    const Background bg = background(im);
    const float paper = bg.paperLevel();
    if (paper < 24.f) return;
    const float floorLevel = paper * 0.55f;
    std::vector<float> row(im.width);
    for (int y = 0; y < im.height; ++y) {
        backgroundRow(bg, y, im.height, row);
        uint8_t* p = im.at(0, y);
        for (int x = 0; x < im.width; ++x, p += 4) {
            float gain = 1.f + (paper / std::max(row[x], floorLevel) - 1.f) * strength;
            if (capAtPaper) {
                const float l = static_cast<float>(luma(p));
                if (l * gain > paper) gain = std::max(1.f, paper / std::max(l, 1.f));
            }
            p[0] = clamp8(p[0] * gain);
            p[1] = clamp8(p[1] * gain);
            p[2] = clamp8(p[2] * gain);
        }
    }
}

// --------------------------------------------------------------------------------------- learned lighting (SH1)
// The shadow model (engine/imaging/ml `MlShadowLight`, docs/models.md `shadow_light_v1`) looks at the page shrunk to a small
// square and answers the page's lighting, per channel, on that square. A hand's or a book's shadow is lighting too, however
// deep, while a dark printed design is not: telling those apart is what the model learnt, and what the floor in
// removeShadows has to guess. These are the model's two native halves: its input, and dividing its answer out.

// The model's input: the page squashed to size x size, each cell the mean of every pixel it covers (so print does not alias
// into noise), as three planes, R then G then B, of 0..1 floats.
void lightingInput(const Image& im, int size, float* out) {
    const size_t plane = static_cast<size_t>(size) * size;
    std::vector<int> x0(size), x1(size);
    for (int lx = 0; lx < size; ++lx) {
        x0[lx] = static_cast<int>(static_cast<int64_t>(lx) * im.width / size);
        x1[lx] = std::max(x0[lx] + 1, static_cast<int>(static_cast<int64_t>(lx + 1) * im.width / size));
    }
    std::vector<uint64_t> sums(static_cast<size_t>(size) * 3);
    for (int ly = 0; ly < size; ++ly) {
        const int y0 = static_cast<int>(static_cast<int64_t>(ly) * im.height / size);
        const int y1 = std::max(y0 + 1, static_cast<int>(static_cast<int64_t>(ly + 1) * im.height / size));
        std::fill(sums.begin(), sums.end(), uint64_t{0});
        for (int y = y0; y < y1; ++y) {
            const uint8_t* row = im.at(0, y);
            for (int lx = 0; lx < size; ++lx) {
                uint64_t r = 0, g = 0, b = 0;
                for (int x = x0[lx]; x < x1[lx]; ++x) {
                    const uint8_t* p = row + static_cast<size_t>(x) * 4;
                    r += p[0];
                    g += p[1];
                    b += p[2];
                }
                sums[static_cast<size_t>(lx) * 3] += r;
                sums[static_cast<size_t>(lx) * 3 + 1] += g;
                sums[static_cast<size_t>(lx) * 3 + 2] += b;
            }
        }
        for (int lx = 0; lx < size; ++lx) {
            const float n = static_cast<float>(static_cast<int64_t>(y1 - y0) * (x1[lx] - x0[lx])) * 255.f;
            const size_t at = static_cast<size_t>(ly) * size + lx;
            out[at] = static_cast<float>(sums[static_cast<size_t>(lx) * 3]) / n;
            out[plane + at] = static_cast<float>(sums[static_cast<size_t>(lx) * 3 + 1]) / n;
            out[2 * plane + at] = static_cast<float>(sums[static_cast<size_t>(lx) * 3 + 2]) / n;
        }
    }
}

// The deepest lighting the lift follows: at most 4x. Deeper than that a phone's sensor and JPEG noise are most of the
// signal, and lifting them turned a dark band into white mottle (SH1 round 2, p040).
constexpr float kLightFloor = 0.25f;
// Detail cell for the smoothed luminance and colour the lift works with.
constexpr int kCell = 4;

// Lifts the page by the model's lighting map (size x size, R G B planes of 0..1, 1 = the best-lit paper; their luminance is
// used), drawn up bilinearly with pixel centres aligned as in backgroundRow. [strength] 0 leaves the page, 1 lifts fully.
// A map value that is not a number counts as fully lit. Three things keep the lift from adding what was not on the paper
// (SH1 round 2, measured in audit3/SH1.md):
//   - luminance takes the full lift; colour is lifted at most as far as the classic pass could (1 / 0.55), and only from a
//     4-pixel smoothed colour, so the camera's colour noise is not multiplied into speckle;
//   - a lifted pixel that is nearly grey takes the colour of the evenly lit paper, so a shadow's own tint (blue skylight,
//     warm bounce) does not become a tinted patch; clearly coloured marks keep their colour;
//   - lifted fine detail smaller than 1.5 levels of the original (noise) is dropped and detail over 5 levels (print) kept.
void relight(const Image& im, const float* map, int size, float strength) {
    const int w = im.width, h = im.height;
    const size_t plane = static_cast<size_t>(size) * size;
    // The map's luminance.
    std::vector<float> light(plane);
    for (size_t i = 0; i < plane; ++i) light[i] = 0.299f * map[i] + 0.587f * map[plane + i] + 0.114f * map[2 * plane + i];
    auto gainOf = [&](float t) {
        if (!(t > kLightFloor)) t = (t == t) ? kLightFloor : 1.f;
        if (t > 1.f) t = 1.f;
        return 1.f + (1.f / t - 1.f) * strength;
    };
    // The map at a page position, bilinearly.
    auto lightAt = [&](float px, float py) {
        const float fx = (px + 0.5f) * static_cast<float>(size) / static_cast<float>(w) - 0.5f;
        const float fy = (py + 0.5f) * static_cast<float>(size) / static_cast<float>(h) - 0.5f;
        const int x0 = std::clamp(static_cast<int>(std::floor(fx)), 0, size - 1), x1 = std::min(x0 + 1, size - 1);
        const int y0 = std::clamp(static_cast<int>(std::floor(fy)), 0, size - 1), y1 = std::min(y0 + 1, size - 1);
        const float wx = std::clamp(fx - static_cast<float>(x0), 0.f, 1.f), wy = std::clamp(fy - static_cast<float>(y0), 0.f, 1.f);
        const float* a = &light[static_cast<size_t>(y0) * size];
        const float* b = &light[static_cast<size_t>(y1) * size];
        const float left = a[x0] * (1 - wy) + b[x0] * wy, right = a[x1] * (1 - wy) + b[x1] * wy;
        return left * (1 - wx) + right * wx;
    };

    // Cell means of luminance and of R, G, B, and the page's luminance histogram.
    const int gw = (w + kCell - 1) / kCell, gh = (h + kCell - 1) / kCell;
    const size_t cells = static_cast<size_t>(gw) * gh;
    std::vector<float> cy(cells, 0.f), cr(cells, 0.f), cg(cells, 0.f), cb(cells, 0.f);
    std::vector<uint32_t> histogram(256, 0);
    for (int y = 0; y < h; ++y) {
        const uint8_t* p = im.at(0, y);
        float* rr = &cr[static_cast<size_t>(y / kCell) * gw];
        float* rg = &cg[static_cast<size_t>(y / kCell) * gw];
        float* rb = &cb[static_cast<size_t>(y / kCell) * gw];
        for (int x = 0; x < w; ++x, p += 4) {
            const int c = x / kCell;
            rr[c] += p[0];
            rg[c] += p[1];
            rb[c] += p[2];
            ++histogram[luma(p)];
        }
    }
    for (int j = 0; j < gh; ++j) {
        const int ny = std::min(kCell, h - j * kCell);
        for (int i = 0; i < gw; ++i) {
            const float n = static_cast<float>(ny * std::min(kCell, w - i * kCell));
            const size_t at = static_cast<size_t>(j) * gw + i;
            cr[at] /= n;
            cg[at] /= n;
            cb[at] /= n;
            cy[at] = 0.299f * cr[at] + 0.587f * cg[at] + 0.114f * cb[at];
        }
    }
    // The paper level: the 99th percentile of luminance.
    float paper = 255.f;
    {
        const uint64_t total = static_cast<uint64_t>(w) * h;
        uint64_t seen = 0;
        for (int v = 0; v < 256; ++v) {
            seen += histogram[v];
            if (static_cast<double>(seen) >= 0.99 * static_cast<double>(total)) { paper = static_cast<float>(v); break; }
        }
    }
    // The colour of the evenly lit paper: cells the map does not lift whose luminance is near the paper's.
    float paperR = 0.f, paperG = 0.f, paperB = 0.f;
    {
        double sr = 0.0, sg = 0.0, sb = 0.0;
        uint64_t n = 0;
        for (int j = 0; j < gh; ++j) {
            for (int i = 0; i < gw; ++i) {
                const size_t at = static_cast<size_t>(j) * gw + i;
                const float g = gainOf(lightAt(static_cast<float>(i * kCell) + 1.5f, static_cast<float>(j * kCell) + 1.5f));
                if (g < 1.05f && cy[at] > 0.85f * paper) {
                    sr += cr[at] - cy[at];
                    sg += cg[at] - cy[at];
                    sb += cb[at] - cy[at];
                    ++n;
                }
            }
        }
        if (n * kCell * kCell > 1000) {
            paperR = static_cast<float>(sr / static_cast<double>(n));
            paperG = static_cast<float>(sg / static_cast<double>(n));
            paperB = static_cast<float>(sb / static_cast<double>(n));
        }
    }

    // Per pixel: the map and the cells drawn up bilinearly (each row's vertical blend made once), then the lift.
    std::vector<int> gx0(w), gx1(w), mx0(w), mx1(w);
    std::vector<float> gwx(w), mwx(w);
    for (int x = 0; x < w; ++x) {
        const float f = (static_cast<float>(x) - 1.5f) / static_cast<float>(kCell);
        gx0[x] = std::clamp(static_cast<int>(std::floor(f)), 0, gw - 1);
        gx1[x] = std::min(gx0[x] + 1, gw - 1);
        gwx[x] = std::clamp(f - static_cast<float>(gx0[x]), 0.f, 1.f);
        const float fx = (static_cast<float>(x) + 0.5f) * static_cast<float>(size) / static_cast<float>(w) - 0.5f;
        mx0[x] = std::clamp(static_cast<int>(std::floor(fx)), 0, size - 1);
        mx1[x] = std::min(mx0[x] + 1, size - 1);
        mwx[x] = std::clamp(fx - static_cast<float>(mx0[x]), 0.f, 1.f);
    }
    std::vector<float> mapRow(size), rowY(gw), rowR(gw), rowG(gw), rowB(gw);
    for (int y = 0; y < h; ++y) {
        {
            const float fy = (static_cast<float>(y) + 0.5f) * static_cast<float>(size) / static_cast<float>(h) - 0.5f;
            const int y0 = std::clamp(static_cast<int>(std::floor(fy)), 0, size - 1), y1 = std::min(y0 + 1, size - 1);
            const float wy = std::clamp(fy - static_cast<float>(y0), 0.f, 1.f);
            const float* a = &light[static_cast<size_t>(y0) * size];
            const float* b = &light[static_cast<size_t>(y1) * size];
            for (int i = 0; i < size; ++i) mapRow[i] = a[i] * (1 - wy) + b[i] * wy;
        }
        {
            const float f = (static_cast<float>(y) - 1.5f) / static_cast<float>(kCell);
            const int j0 = std::clamp(static_cast<int>(std::floor(f)), 0, gh - 1), j1 = std::min(j0 + 1, gh - 1);
            const float wy = std::clamp(f - static_cast<float>(j0), 0.f, 1.f);
            const size_t o0 = static_cast<size_t>(j0) * gw, o1 = static_cast<size_t>(j1) * gw;
            for (int i = 0; i < gw; ++i) {
                rowY[i] = cy[o0 + i] * (1 - wy) + cy[o1 + i] * wy;
                rowR[i] = cr[o0 + i] * (1 - wy) + cr[o1 + i] * wy;
                rowG[i] = cg[o0 + i] * (1 - wy) + cg[o1 + i] * wy;
                rowB[i] = cb[o0 + i] * (1 - wy) + cb[o1 + i] * wy;
            }
        }
        uint8_t* p = im.at(0, y);
        for (int x = 0; x < w; ++x, p += 4) {
            const float g = gainOf(mapRow[mx0[x]] * (1 - mwx[x]) + mapRow[mx1[x]] * mwx[x]);
            const int c0 = gx0[x], c1 = gx1[x];
            const float cw = gwx[x];
            const float r = p[0], gr = p[1], b = p[2];
            const float lum = 0.299f * r + 0.587f * gr + 0.114f * b;
            const float sy = rowY[c0] * (1 - cw) + rowY[c1] * cw;
            const float scr = (rowR[c0] * (1 - cw) + rowR[c1] * cw) - sy;
            const float scg = (rowG[c0] * (1 - cw) + rowG[c1] * cw) - sy;
            const float scb = (rowB[c0] * (1 - cw) + rowB[c1] * cw) - sy;
            const float sat = std::sqrt(scr * scr + scg * scg + scb * scb) / std::max(sy, 16.f);
            const float salient = smoothstep(sat, 0.15f, 0.35f);
            const float colourGain = std::min(g, 1.8f) - 1.f;
            const float toPaper = smoothstep(g, 1.1f, 1.5f) * (1.f - salient);
            const float detail = lum - sy;
            const float lifted = smoothstep(g, 1.1f, 1.6f);
            const float kept = 1.f - lifted + lifted * smoothstep(std::fabs(detail), 1.5f, 5.f);
            const float base = (sy + detail * kept) * g;
            p[0] = clamp8(base + ((r - lum) + colourGain * scr) * (1.f - toPaper) + paperR * toPaper);
            p[1] = clamp8(base + ((gr - lum) + colourGain * scg) * (1.f - toPaper) + paperG * toPaper);
            p[2] = clamp8(base + ((b - lum) + colourGain * scb) * (1.f - toPaper) + paperB * toPaper);
        }
    }
}

// Paper becomes paper-white, ink becomes ink-black, and the levels in between keep their order. The paper is the
// brightest *common* tone (the peak of the upper half of the histogram), not a fixed percentile: a page that is mostly
// print would otherwise have a mid-tone taken for its paper and blown out. A gentle gamma darkens the mid-tones, which is
// where faint print and pencil live, while the paper stays white. The levels are set by luminance and each pixel keeps its
// colour as an offset (see the loop below), so coloured ink does not gain saturation as its levels are stretched.
//
// Two things keep a coloured page's colours (SH2, D5-019, measured in audit3/SH2.md):
//   - when the "paper" (the common bright tone) is itself a strong colour, a red or purple cover, there is no paper to whiten:
//     taking a red of luminance 95 to 255 clipped the red and raised the rest to pink. The stretch fades out as the paper's
//     brightest channel leads its luminance by kPaperColourLo to kPaperColourHi levels; white and tinted paper are unaffected;
//   - the gamma is for faint print and pencil; a clearly coloured pixel (a teal panel, a photo) is stretched linearly instead,
//     so a mid-tone colour is not darkened towards navy.
void whiten(const Image& im, float strength) {
    std::vector<uint32_t> histogram(256, 0);
    std::vector<uint64_t> lead(256, 0);  // per luminance level, the summed lead of the brightest channel over it
    uint64_t total = 0;
    for (int y = 0; y < im.height; y += 2) {
        const uint8_t* p = im.at(0, y);
        for (int x = 0; x < im.width; x += 2, p += 8) {
            const int l = luma(p);
            ++histogram[l];
            lead[l] += static_cast<uint64_t>(std::max(0, static_cast<int>(std::max({p[0], p[1], p[2]})) - l));
            ++total;
        }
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
    {
        uint64_t sumLead = 0, n = 0;
        for (int v = std::max(0, paper - 4); v <= std::min(255, paper + 4); ++v) {
            sumLead += lead[v];
            n += histogram[v];
        }
        const float paperColour = n > 0 ? static_cast<float>(sumLead) / static_cast<float>(n) : 0.f;
        strength *= 1.f - smoothstep(paperColour, kPaperColourLo, kPaperColourHi);
        if (strength <= 0.f) return;
    }
    const float white = static_cast<float>(std::max(paper - 4, 96));
    // The black point is the darkest common ink, but never above half the paper. On a page with little print (a notice, a
    // form, a page with one stamp) the darkest 1.5 % of pixels are shadowed paper and faint marks: a black point there
    // crushed stamps, pencil and grey print to black, and when it came within 40 levels of the paper the page was left grey
    // and unstretched instead. With the cap the range is always at least half the paper level.
    const float black = std::min(static_cast<float>(percentile(0.015)), white * 0.5f);
    uint8_t lut[256];
    uint8_t lutLinear[256];  // the same stretch without the gamma, for coloured pixels
    int greyBelow[256];      // the squared colour offset under which a pixel of that luminance has colourWeight 0
    for (int v = 0; v < 256; ++v) {
        const float t = std::clamp((static_cast<float>(v) - black) / (white - black), 0.f, 1.f);
        lut[v] = clamp8(static_cast<float>(v) + (std::pow(t, 1.5f) * 255.f - static_cast<float>(v)) * strength);
        lutLinear[v] = clamp8(static_cast<float>(v) + (t * 255.f - static_cast<float>(v)) * strength);
        const float limit = kColourLo * std::max(static_cast<float>(v), kDarkColourFloor);
        greyBelow[v] = static_cast<int>(limit * limit);
    }
    for (int y = 0; y < im.height; ++y) {
        uint8_t* p = im.at(0, y);
        for (int x = 0; x < im.width; ++x, p += 4) {
            // The curve is set by the pixel's luminance and its colour is kept as an offset from that luminance, unscaled.
            // Running each channel through the curve on its own multiplied the chroma of dark pixels (the speckle of coloured
            // ink), because the curve is steep at the ink end. A grey pixel has no offset, so grey pages come out as before.
            const int l = luma(p);
            int base = lut[l];
            if (lutLinear[l] != base) {
                const int dr = p[0] - l, dg = p[1] - l, db = p[2] - l;
                const int offset2 = dr * dr + dg * dg + db * db;
                if (offset2 > greyBelow[l]) {
                    const float sat = std::sqrt(static_cast<float>(offset2)) / std::max(static_cast<float>(l), kDarkColourFloor);
                    const float toLinear = static_cast<float>(lutLinear[l] - base) * colourWeight(sat);
                    base = static_cast<int>(std::lround(static_cast<float>(base) + toLinear));
                }
            }
            p[0] = clampByte(base + p[0] - l);
            p[1] = clampByte(base + p[1] - l);
            p[2] = clampByte(base + p[2] - l);
        }
    }
}

// One box-blur pass run as a stream of rows. It does boxBlur's arithmetic in boxBlur's order, so each row it yields is the row
// boxBlur would have written. boxBlur's vertical pass keeps one running sum per column, and every sum is the column's whole
// history of additions: the rounding at row y depends on every row above it. So a strip of the plane cannot be blurred on its
// own without changing the bytes, but a stream can: it reads the rows in order, keeps the 2r+2 rows its running sums read, and
// hands each finished row on. The unsharp mask chains three of these, so the page never exists as a float plane.
class BlurStream {
public:
    BlurStream(int width, int height, int radius)
        : w_(width), h_(height), r_(radius), slots_(2 * radius + kSpareSlots),
          norm_(1.f / static_cast<float>(2 * radius + 1)),
          ring_(static_cast<size_t>(slots_) * static_cast<size_t>(width), 0.f),
          sum_(static_cast<size_t>(width), 0.f), out_(static_cast<size_t>(width), 0.f) {}

    // The next input row, in order (rows 0 .. height-1). [emit] is called as emit(y, row) for every output row that is now
    // complete. Output row y needs the input rows up to min(y + r, height - 1), so the output trails the input by r rows.
    template <class Emit>
    void push(const float* in, Emit&& emit) {
        horizontal(in, slot(pushed_));
        ++pushed_;
        while (next_ < h_ && std::min(next_ + r_, h_ - 1) < pushed_) {
            sumTo(next_);
            emit(next_, static_cast<const float*>(out_.data()));
            ++next_;
        }
    }

private:
    static constexpr int kSpareSlots = 4;

    float* slot(int y) { return &ring_[static_cast<size_t>(y % slots_) * static_cast<size_t>(w_)]; }

    // The horizontal pass of boxBlur, for one row.
    void horizontal(const float* in, float* dst) const {
        float acc = 0.f;
        for (int k = -r_; k <= r_; ++k) acc += in[std::clamp(k, 0, w_ - 1)];
        for (int x = 0; x < w_; ++x) {
            dst[x] = acc * norm_;
            acc += in[std::min(x + r_ + 1, w_ - 1)] - in[std::max(x - r_, 0)];
        }
    }

    // The vertical running sums, advanced to output row [y]: boxBlur's additions in boxBlur's order, from row 0.
    void sumTo(int y) {
        if (y == 0) {
            std::fill(sum_.begin(), sum_.end(), 0.f);
            for (int k = -r_; k <= r_; ++k) {
                const float* row = slot(std::clamp(k, 0, h_ - 1));
                for (int x = 0; x < w_; ++x) sum_[x] += row[x];
            }
        } else {
            const float* add = slot(std::min(y + r_, h_ - 1));
            const float* drop = slot(std::max(y - 1 - r_, 0));
            for (int x = 0; x < w_; ++x) sum_[x] += add[x] - drop[x];
        }
        for (int x = 0; x < w_; ++x) out_[x] = sum_[x] * norm_;
    }

    int w_;
    int h_;
    int r_;
    int slots_;
    float norm_;
    std::vector<float> ring_;
    std::vector<float> sum_;
    std::vector<float> out_;
    int pushed_ = 0;
    int next_ = 0;
};

// Unsharp mask: add back the difference between the picture and a blurred copy of it. The blur is three box passes per channel,
// run as streams (see BlurStream), so the page is never a float plane. The unblurred value is read from the pixel when its row
// leaves the blur: that row of the channel is written only then, and no row is written before its own source has been read.
// Two float planes of the page were the peak before (70 MB at A4 300 dpi, 96 MB at 12 MP), and an allocation that failed on a
// phone short of memory cost the whole filter (the half-size retry in AndroidImageOps). The output is the same bytes.
void unsharp(const Image& im, float amount, int radius) {
    if (amount <= 0.f) return;
    const int w = im.width, h = im.height;
    // boxBlur leaves a picture under two pixels on a side alone, so the mask has nothing to add back there.
    if (w < 2 || h < 2) return;
    const int r = std::max(1, radius);
    std::vector<float> source(static_cast<size_t>(w));
    for (int c = 0; c < 3; ++c) {
        BlurStream first(w, h, r), second(w, h, r), third(w, h, r);
        for (int y = 0; y < h; ++y) {
            const uint8_t* p = im.at(0, y);
            for (int x = 0; x < w; ++x) source[static_cast<size_t>(x)] = p[x * 4 + c];
            first.push(source.data(), [&](int, const float* a) {
                second.push(a, [&](int, const float* b) {
                    third.push(b, [&](int y3, const float* blurred) {
                        uint8_t* q = im.at(0, y3);
                        for (int x = 0; x < w; ++x) {
                            const float v = q[x * 4 + c];
                            q[x * 4 + c] = clamp8(v + amount * (v - blurred[x]));
                        }
                    });
                });
            });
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
    // The local mean and its working plane are the only page-sized planes: each pixel's own luminance is read from the
    // pixel, which is not written until its row is decided (a separate luminance plane was a third 35 MB on an A4 page).
    std::vector<float> mean(static_cast<size_t>(w) * h);
    for (int y = 0; y < h; ++y) {
        const uint8_t* p = im.at(0, y);
        for (int x = 0; x < w; ++x, p += 4) mean[static_cast<size_t>(y) * w + x] = static_cast<float>(luma(p));
    }
    {
        std::vector<float> scratch;
        boxBlur(mean, w, h, std::max(1, window / 2), scratch);
    }
    std::vector<float> row(w);
    for (int y = 0; y < h; ++y) {
        backgroundRow(bg, y, h, row);
        uint8_t* p = im.at(0, y);
        for (int x = 0; x < w; ++x, p += 4) {
            const size_t i = static_cast<size_t>(y) * w + x;
            const float lum = static_cast<float>(luma(p));
            const float ratio = lum / std::max(row[x], 60.f);
            // The ratio alone marked a hand's or a phone's shadow as solid black wherever it was narrower than the lighting
            // estimate's closing: the closing filled it in as paper, so the whole shadow read as "darker than the paper". Ink
            // must also be darker than its own neighbourhood, which a broad shadow is not; very dark pixels stay ink, so the
            // inside of a bold stroke wider than the window is not hollowed out. Synthetic F-measure (audit3 S6): hand
            // shadow 0.943 -> 0.983, hand and gutter 0.939 -> 0.978, plain page unchanged at 0.982.
            const bool ink = (ratio < 0.78f && (lum < mean[i] - 6.f || ratio < 0.4f)) || (lum < mean[i] - 14.f && ratio < 0.9f);
            p[0] = p[1] = p[2] = ink ? 0 : 255;
        }
    }
}

// One pass of a running minimum of radius r along a line of n values read with [stride] (van Herk / Gil-Werman: three
// comparisons a value whatever r is), edges clamped. [in] and [out] may not overlap; [g] and [h] are scratch of n + 2r.
void minLine(const float* in, float* out, int n, int stride, int r, std::vector<float>& g, std::vector<float>& h) {
    const int k = 2 * r + 1;
    const int m = n + 2 * r;
    const int padded = ((m + k - 1) / k) * k;
    g.resize(static_cast<size_t>(padded));
    h.resize(static_cast<size_t>(padded));
    auto at = [&](int i) { return in[static_cast<size_t>(std::clamp(i - r, 0, n - 1)) * stride]; };
    for (int b = 0; b < padded; b += k) {
        g[b] = at(b);
        for (int i = b + 1; i < b + k; ++i) g[i] = std::min(g[i - 1], at(i));
        h[b + k - 1] = at(b + k - 1);
        for (int i = b + k - 2; i >= b; --i) h[i] = std::min(h[i + 1], at(i));
    }
    for (int x = 0; x < n; ++x) out[static_cast<size_t>(x) * stride] = std::min(h[x], g[x + 2 * r]);
}

// Gaussian blur of a float plane in place, separable, edges clamped; scratch is a line and a ring of 2r+1 rows.
void gaussBlur(std::vector<float>& plane, int w, int h, float sigma) {
    const int r = std::max(1, static_cast<int>(std::ceil(3.f * sigma)));
    std::vector<float> k(static_cast<size_t>(2 * r + 1));
    float total = 0.f;
    for (int i = -r; i <= r; ++i) total += k[static_cast<size_t>(i + r)] = std::exp(-0.5f * i * i / (sigma * sigma));
    for (float& v : k) v /= total;
    std::vector<float> line(static_cast<size_t>(std::max(w, h)));
    for (int y = 0; y < h; ++y) {
        float* row = &plane[static_cast<size_t>(y) * w];
        std::copy(row, row + w, line.begin());
        for (int x = 0; x < w; ++x) {
            float acc = 0.f;
            for (int i = -r; i <= r; ++i) acc += k[static_cast<size_t>(i + r)] * line[static_cast<size_t>(std::clamp(x + i, 0, w - 1))];
            row[x] = acc;
        }
    }
    std::vector<float> acc(static_cast<size_t>(w));
    std::vector<float> ring(static_cast<size_t>(2 * r + 1) * w);
    // Vertical pass over a ring of the 2r+1 source rows around the row being written.
    auto src = [&](int y) { return &ring[static_cast<size_t>(((y % (2 * r + 1)) + (2 * r + 1)) % (2 * r + 1)) * w]; };
    int loaded = -1;
    for (int y = 0; y < h; ++y) {
        while (loaded < std::min(y + r, h - 1)) { ++loaded; std::copy(&plane[static_cast<size_t>(loaded) * w], &plane[static_cast<size_t>(loaded) * w] + w, src(loaded)); }
        std::fill(acc.begin(), acc.end(), 0.f);
        for (int i = -r; i <= r; ++i) {
            const int yy = std::clamp(y + i, 0, h - 1);
            const float* s = src(yy);
            const float kv = k[static_cast<size_t>(i + r)];
            for (int x = 0; x < w; ++x) acc[x] += kv * s[x];
        }
        std::copy(acc.begin(), acc.end(), &plane[static_cast<size_t>(y) * w]);
    }
}

// Soft black and white, the look's picture (R4 F1): each pixel is placed between the ink level around it (a running minimum
// over the window, blurred) and the paper under the same light (the lighting background), then put through a steep S-curve
// from kSoftLo to kSoftHi of that span. Strokes keep their shape and an anti-aliased edge where a threshold at the page's own
// resolution filled the counters of small or soft print and merged its letters (DocUNet: OCR word recall of the hard look 0.744
// against 0.834 for the photo). A neighbourhood with no ink worth the name keeps the pixel's own share of the paper, so bare
// paper stays white, and anything darker than kSoftBlack of the paper is black wherever it is. The hard threshold above stays
// for one-bit exports, which need it.
void binarizeSoft(const Image& im, int window) {
    const int w = im.width, h = im.height;
    if (w < 2 || h < 2) return;
    const Background bg = background(im);
    const float paper = bg.paperLevel();
    const int r = std::max(1, window / 2);
    std::vector<float> lo(static_cast<size_t>(w) * h);
    std::vector<float> tmp(static_cast<size_t>(w) * h);
    for (int y = 0; y < h; ++y) {
        const uint8_t* p = im.at(0, y);
        float* row = &tmp[static_cast<size_t>(y) * w];
        for (int x = 0; x < w; ++x, p += 4) row[x] = static_cast<float>(luma(p));
    }
    {
        std::vector<float> g, hh;
        for (int y = 0; y < h; ++y) minLine(&tmp[static_cast<size_t>(y) * w], &lo[static_cast<size_t>(y) * w], w, 1, r, g, hh);
        for (int x = 0; x < w; ++x) minLine(&lo[x], &tmp[x], h, w, r, g, hh);
    }
    lo.swap(tmp);
    {
        std::vector<float> scratch;
        boxBlur(lo, w, h, r, scratch);
    }
    // The page's luminance, blurred, in the plane the running minimum no longer needs: the unsharp mask's other half.
    for (int y = 0; y < h; ++y) {
        const uint8_t* p = im.at(0, y);
        float* blurred = &tmp[static_cast<size_t>(y) * w];
        for (int x = 0; x < w; ++x, p += 4) blurred[x] = static_cast<float>(luma(p));
    }
    gaussBlur(tmp, w, h, std::max(0.3f, kSoftSharpenScale * static_cast<float>(window)));
    std::vector<float> row(w);
    const float flat = kSoftFlat * paper;
    for (int y = 0; y < h; ++y) {
        backgroundRow(bg, y, h, row);
        uint8_t* p = im.at(0, y);
        const float* low = &lo[static_cast<size_t>(y) * w];
        const float* blurred = &tmp[static_cast<size_t>(y) * w];
        for (int x = 0; x < w; ++x, p += 4) {
            const float own = static_cast<float>(luma(p));
            const float lum = own + kSoftSharpen * (own - blurred[x]);
            const float top = std::max(row[x], 60.f);
            const float span = top - low[x];
            float t = std::clamp((lum - low[x]) / std::max(span, 1.f), 0.f, 1.f);
            if (span < flat) t = std::max(t, std::clamp(lum / top, 0.f, 1.f));
            float u = lum < kSoftBlack * top ? 0.f : smoothstep(t, kSoftLo, kSoftHi);
            // Paper is white: anything on the paper side of kSoftPaper of the paper under the same light, a faint crease or the
            // camera's speckle, goes to pure white; the grey ramp is left only inside the stroke edges.
            if (lum >= kSoftPaper * top) u = 1.f;
            p[0] = p[1] = p[2] = clamp8(u * 255.f);
        }
    }
}

}  // namespace

extern "C" {

// op: 0 gray, 1 whiteBalance, 2 shadows, 3 whiten, 4 unsharp(amount, radius), 5 binarize(window), 6 saturate,
// 7 shadows after the shadow model (capped at the paper, SH1), 8 soft black and white for the look's picture (window)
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
    // The radius and the window are cast to int: a NaN or a value past int's range is undefined there, and a huge radius made
    // the blur's ring of 2 * radius rows overflow or ask for gigabytes (M2-021). The limits are far above any real use.
    if ((op == 4 && !(b >= 0.f && b <= 1024.f)) || ((op == 5 || op == 8) && !(a >= 1.f && a <= 65535.f))) {
        AndroidBitmap_unlockPixels(env, bitmap);
        return -4;
    }
    try {
        switch (op) {
            case 0: gray(im); break;
            case 1: whiteBalance(im, a); break;
            case 2: removeShadows(im, a); break;
            case 3: whiten(im, a); break;
            case 4: unsharp(im, a, static_cast<int>(b)); break;
            case 5: binarize(im, static_cast<int>(a)); break;
            case 6: saturate(im, a); break;
            case 7: removeShadows(im, a, true); break;
            case 8: binarizeSoft(im, static_cast<int>(a)); break;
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

// op: 0 writes the shadow model's input (lightingInput) into map, 1 divides the page by the model's lighting map (relight).
// map holds 3 * size * size floats. Statuses as nativeApply, plus -7 for a map of the wrong length or a size out of range.
JNIEXPORT jint JNICALL
Java_app_openscanner_engine_imaging_filters_NativeFilters_nativeLighting(JNIEnv* env, jclass, jobject bitmap, jint op,
                                                                         jfloatArray map, jint size, jfloat strength) {
    if (size < 2 || size > 2048 || map == nullptr || env->GetArrayLength(map) != 3 * size * size) return -7;
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) return -1;
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) return -2;
    jfloat* values = env->GetFloatArrayElements(map, nullptr);
    if (values == nullptr) return -5;
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS || pixels == nullptr) {
        env->ReleaseFloatArrayElements(map, values, JNI_ABORT);
        return -3;
    }
    const Image im{static_cast<uint8_t*>(pixels), static_cast<int>(info.width), static_cast<int>(info.height),
                   static_cast<int>(info.stride)};
    jint status = 0;
    try {
        switch (op) {
            case 0: lightingInput(im, size, values); break;
            case 1: relight(im, values, size, std::clamp(static_cast<float>(strength), 0.f, 1.f)); break;
            default: status = -4; break;
        }
    } catch (const std::bad_alloc&) {
        status = -5;
    } catch (...) {
        status = -6;
    }
    AndroidBitmap_unlockPixels(env, bitmap);
    // The input is copied back into the Java array; the map read by relight is left as it was.
    env->ReleaseFloatArrayElements(map, values, op == 0 && status == 0 ? 0 : JNI_ABORT);
    return status;
}

}  // extern "C"
