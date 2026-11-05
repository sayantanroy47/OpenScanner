// SPDX-License-Identifier: AGPL-3.0-or-later
//
// The JNI side of the barcode reader (M1 plan 1.7-07).
//
// One call: a grey picture in, every barcode in it out. The result crosses the boundary as a flat Object[] of
// [name:String, text:String, bytes:byte[], corners:float[8]] groups, which is the least that has to cross and needs no
// per-result class on the native side. Corners are fractions of the picture, clockwise from the top-left.

#include <jni.h>

#include <cstdint>
#include <string>
#include <vector>

#include "ReadBarcode.h"

namespace {

constexpr int kFieldsPerCode = 4;
constexpr int kMaxSymbols = 8;

}  // namespace

extern "C" JNIEXPORT jobjectArray JNICALL
Java_app_openscanner_engine_barcode_zxing_NativeBarcodes_nativeRead(
    JNIEnv* env, jclass, jbyteArray luma, jint width, jint height, jboolean tryHarder) {
    jclass object_class = env->FindClass("java/lang/Object");
    // The size is compared in 64 bits: as a jsize, width * height overflows for a large frame (to a negative number, which any
    // array passes), and the decoder would read past the array's end (M2-016).
    if (luma == nullptr || width <= 0 || height <= 0 ||
        static_cast<int64_t>(env->GetArrayLength(luma)) < static_cast<int64_t>(width) * static_cast<int64_t>(height)) {
        return env->NewObjectArray(0, object_class, nullptr);
    }

    jbyte* pixels = env->GetByteArrayElements(luma, nullptr);
    if (pixels == nullptr) return env->NewObjectArray(0, object_class, nullptr);

    ZXing::ReaderOptions options;
    options.setFormats(ZXing::BarcodeFormat::All);
    options.setTryHarder(tryHarder == JNI_TRUE);
    // The live reader keeps the library's own defaults for these three (A1c-018): with them off it never read a
    // white-on-black code, and missed a 1D code held sideways until the phone was turned. What they cost, from
    // ReadBarcode.cpp and ODReader.cpp: rotation only adds the column pass of the 1D readers, which outside tryHarder
    // read 15 lines, so a few hundredths of the frame; inversion runs the readers once more on the inverted bitmap
    // (the binarisation is shared), so the frame costs about 1.6 times as much; downscaling adds one layer a third
    // the size (max side over 500 px), 11 % more pixels, read twice with inversion. All told about 1.8 times the old
    // decode: on a 1280 x 960 barcode frame some 20 ms on a mid-range phone instead of about 12, inside the 66 ms a
    // 15 Hz analysis frame has in that mode, where no page detector runs. tryHarder still says how hard each pass looks.
    options.setTryRotate(true);
    options.setTryInvert(true);
    options.setTryDownscale(true);
    options.setMaxNumberOfSymbols(kMaxSymbols);

    std::vector<ZXing::Barcode> barcodes;
    try {
        ZXing::ImageView image(reinterpret_cast<const uint8_t*>(pixels), width, height, ZXing::ImageFormat::Lum);
        barcodes = ZXing::ReadBarcodes(image, options);
    } catch (...) {
        // A decoder that throws on a strange picture has found nothing in it; the camera must not crash for that.
        barcodes.clear();
    }
    env->ReleaseByteArrayElements(luma, pixels, JNI_ABORT);

    std::vector<ZXing::Barcode> valid;
    for (const auto& barcode : barcodes) {
        if (barcode.isValid()) valid.push_back(barcode);
    }

    jobjectArray result = env->NewObjectArray(static_cast<jsize>(valid.size()) * kFieldsPerCode, object_class, nullptr);
    // Out of Java memory: the exception is pending, and no JNI call may follow it (M2-017).
    if (result == nullptr) return nullptr;
    jsize slot = 0;
    for (const auto& barcode : valid) {
        if (env->ExceptionCheck()) break;
        const std::string name = ZXing::ToString(barcode.format());
        const std::string text = barcode.text();
        const auto& bytes = barcode.bytes();

        // Each allocation waits for the one before it, and a failed one ends the walk: its exception is pending (M2-017).
        jstring jname = env->NewStringUTF(name.c_str());
        jbyteArray jtext = jname != nullptr ? env->NewByteArray(static_cast<jsize>(text.size())) : nullptr;
        jbyteArray jbytes = jtext != nullptr ? env->NewByteArray(static_cast<jsize>(bytes.size())) : nullptr;
        jfloatArray jcorners = jbytes != nullptr ? env->NewFloatArray(8) : nullptr;
        if (jcorners == nullptr) {
            if (jname != nullptr) env->DeleteLocalRef(jname);
            if (jtext != nullptr) env->DeleteLocalRef(jtext);
            if (jbytes != nullptr) env->DeleteLocalRef(jbytes);
            break;
        }
        env->SetByteArrayRegion(jtext, 0, static_cast<jsize>(text.size()), reinterpret_cast<const jbyte*>(text.data()));
        env->SetByteArrayRegion(jbytes, 0, static_cast<jsize>(bytes.size()), reinterpret_cast<const jbyte*>(bytes.data()));

        const auto& position = barcode.position();
        float corners[8];
        for (int i = 0; i < 4; ++i) {
            corners[i * 2] = static_cast<float>(position[i].x) / static_cast<float>(width);
            corners[i * 2 + 1] = static_cast<float>(position[i].y) / static_cast<float>(height);
        }
        env->SetFloatArrayRegion(jcorners, 0, 8, corners);

        env->SetObjectArrayElement(result, slot++, jname);
        env->SetObjectArrayElement(result, slot++, jtext);
        env->SetObjectArrayElement(result, slot++, jbytes);
        env->SetObjectArrayElement(result, slot++, jcorners);
        env->DeleteLocalRef(jname);
        env->DeleteLocalRef(jtext);
        env->DeleteLocalRef(jbytes);
        env->DeleteLocalRef(jcorners);
    }
    return result;
}
