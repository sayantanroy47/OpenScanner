// SPDX-License-Identifier: AGPL-3.0-or-later
//
// The JNI side of the barcode reader (M1 plan 1.7-07).
//
// One call: a grey picture in, every barcode in it out. The result crosses the boundary as a flat Object[] of
// [name:String, text:String, bytes:byte[], corners:float[8]] groups, which is the least that has to cross and needs no
// per-result class on the native side. Corners are fractions of the picture, clockwise from the top-left.

#include <jni.h>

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
    if (luma == nullptr || width <= 0 || height <= 0 ||
        env->GetArrayLength(luma) < static_cast<jsize>(width) * height) {
        return env->NewObjectArray(0, object_class, nullptr);
    }

    jbyte* pixels = env->GetByteArrayElements(luma, nullptr);
    if (pixels == nullptr) return env->NewObjectArray(0, object_class, nullptr);

    ZXing::ReaderOptions options;
    options.setFormats(ZXing::BarcodeFormat::All);
    options.setTryHarder(tryHarder == JNI_TRUE);
    // Rotated and downscaled passes cost a full extra scan of the frame, so the live reader, which runs on every
    // analysis frame, only makes them when the caller asks for the thorough search.
    options.setTryRotate(tryHarder == JNI_TRUE);
    options.setTryInvert(tryHarder == JNI_TRUE);
    options.setTryDownscale(tryHarder == JNI_TRUE);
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
    jsize slot = 0;
    for (const auto& barcode : valid) {
        const std::string name = ZXing::ToString(barcode.format());
        const std::string text = barcode.text();
        const auto& bytes = barcode.bytes();

        jstring jname = env->NewStringUTF(name.c_str());
        jbyteArray jtext = env->NewByteArray(static_cast<jsize>(text.size()));
        env->SetByteArrayRegion(jtext, 0, static_cast<jsize>(text.size()), reinterpret_cast<const jbyte*>(text.data()));
        jbyteArray jbytes = env->NewByteArray(static_cast<jsize>(bytes.size()));
        env->SetByteArrayRegion(jbytes, 0, static_cast<jsize>(bytes.size()), reinterpret_cast<const jbyte*>(bytes.data()));

        const auto& position = barcode.position();
        float corners[8];
        for (int i = 0; i < 4; ++i) {
            corners[i * 2] = static_cast<float>(position[i].x) / static_cast<float>(width);
            corners[i * 2 + 1] = static_cast<float>(position[i].y) / static_cast<float>(height);
        }
        jfloatArray jcorners = env->NewFloatArray(8);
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
