#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <vector>
#include <android/bitmap.h>
#include <jni.h>

namespace {

inline float clampf(float v, float lo, float hi) {
    return v < lo ? lo : (v > hi ? hi : v);
}

inline int clampi(int v, int lo, int hi) {
    return v < lo ? lo : (v > hi ? hi : v);
}

inline uint8_t clampU8(float v) {
    if (v <= 0.f) return 0;
    if (v >= 255.f) return 255;
    return static_cast<uint8_t>(v + 0.5f);
}

struct RgbFrame {
    int w = 0;
    int h = 0;
    std::vector<uint8_t> rgb; // packed RGBRGB...
};

// Score raw Y plane sharpness without allocating RGB buffers
float measureYSharpness(const uint8_t* yPlane, int w, int h) {
    if (!yPlane || w < 64 || h < 64) return 0.f;
    const int x0 = w / 4, x1 = (w * 3) / 4;
    const int y0 = h / 4, y1 = (h * 3) / 4;
    const int step = std::max(2, std::min(w, h) / 180);
    double sum = 0.0;
    int count = 0;
    for (int y = y0 + step; y < y1 - step; y += step) {
        const uint8_t* row = yPlane + size_t(y) * w;
        const uint8_t* rowD = yPlane + size_t(y + step) * w;
        for (int x = x0 + step; x < x1 - step; x += step) {
            const float yc = float(row[x]);
            sum += std::fabs(float(row[x + step]) - yc) + std::fabs(float(rowD[x]) - yc);
            count++;
        }
    }
    return count > 0 ? float(sum / count) : 0.f;
}

// Unpack tight YUV_420_888 buffer with rotation, selfie mirror, aspect crop, and maxDim cap
bool unpackYuvToRgb(
    const uint8_t* yPlane,
    const uint8_t* uPlane,
    const uint8_t* vPlane,
    int yStride,
    int uvStride,
    int uvPixStride,
    int srcW,
    int srcH,
    int rotDeg,
    bool mirrorX,
    float targetAspect,
    int maxDim,
    RgbFrame& out
) {
    if (!yPlane || !uPlane || !vPlane || srcW < 16 || srcH < 16) return false;
    const int rot = ((rotDeg % 360) + 360) % 360;
    const int rotW = (rot == 90 || rot == 270) ? srcH : srcW;
    const int rotH = (rot == 90 || rot == 270) ? srcW : srcH;

    int cropX = 0, cropY = 0, cropW = rotW, cropH = rotH;
    if (targetAspect > 0.1f) {
        const float desired = (rotW < rotH) ? (1.0f / targetAspect) : targetAspect;
        const float cur = float(rotW) / float(rotH);
        if (cur > desired * 1.01f) {
            cropW = std::max(16, int(std::round(rotH * desired)));
            cropX = (rotW - cropW) / 2;
        } else if (cur < desired * 0.99f) {
            cropH = std::max(16, int(std::round(rotW / desired)));
            cropY = (rotH - cropH) / 2;
        }
    }

    float scale = 1.0f;
    if (maxDim > 0 && std::max(cropW, cropH) > maxDim) {
        scale = float(maxDim) / float(std::max(cropW, cropH));
    }
    const int outW = std::max(16, int(std::round(cropW * scale)) & ~1);
    const int outH = std::max(16, int(std::round(cropH * scale)) & ~1);

    out.w = outW;
    out.h = outH;
    out.rgb.resize(size_t(outW) * outH * 3);

    const float invScale = 1.0f / scale;
    const int cw = srcW / 2;
    const int ch = srcH / 2;

    for (int dy = 0; dy < outH; ++dy) {
        const int ry = clampi(cropY + int((dy + 0.5f) * invScale), 0, rotH - 1);
        uint8_t* dstRow = out.rgb.data() + size_t(dy) * outW * 3;
        for (int dx = 0; dx < outW; ++dx) {
            int rx = clampi(cropX + int((dx + 0.5f) * invScale), 0, rotW - 1);
            if (mirrorX) rx = rotW - 1 - rx;

            int sx = 0, sy = 0;
            switch (rot) {
                case 90:
                    sx = ry;
                    sy = srcH - 1 - rx;
                    break;
                case 180:
                    sx = srcW - 1 - rx;
                    sy = srcH - 1 - ry;
                    break;
                case 270:
                    sx = srcW - 1 - ry;
                    sy = rx;
                    break;
                default:
                    sx = rx;
                    sy = ry;
                    break;
            }
            sx = clampi(sx, 0, srcW - 1);
            sy = clampi(sy, 0, srcH - 1);
            const int ux = clampi(sx >> 1, 0, cw - 1);
            const int uy = clampi(sy >> 1, 0, ch - 1);

            const float Y = float(yPlane[size_t(sy) * yStride + sx]);
            const float U = float(uPlane[size_t(uy) * uvStride + size_t(ux) * uvPixStride]) - 128.0f;
            const float V = float(vPlane[size_t(uy) * uvStride + size_t(ux) * uvPixStride]) - 128.0f;

            dstRow[dx * 3 + 0] = clampU8(Y + 1.40200f * V);
            dstRow[dx * 3 + 1] = clampU8(Y - 0.34414f * U - 0.71414f * V);
            dstRow[dx * 3 + 2] = clampU8(Y + 1.77200f * U);
        }
    }
    return true;
}

inline float lumaOf(const uint8_t* p) {
    return 0.299f * p[0] + 0.587f * p[1] + 0.114f * p[2];
}

// Fast 3x3 patch median translation alignment (search +/- 12px) between ref and cand
void estimateGlobalShift(const RgbFrame& ref, const RgbFrame& cand, int& bestDx, int& bestDy) {
    bestDx = 0;
    bestDy = 0;
    const int w = ref.w, h = ref.h;
    if (w < 120 || h < 120 || cand.w != w || cand.h != h) return;

    const int step = 2;
    const int search = 12;
    const int patchHalf = 20;
    std::vector<int> dxs, dys;
    const float fracs[3] = {0.32f, 0.50f, 0.68f};

    for (int py = 0; py < 3; ++py) {
        for (int px = 0; px < 3; ++px) {
            const int cx = int(w * fracs[px]);
            const int cy = int(h * fracs[py]);
            int pDx = 0, pDy = 0;
            double bestErr = 1e18;

            for (int dy = -search; dy <= search; dy += 2) {
                for (int dx = -search; dx <= search; dx += 2) {
                    double err = 0.0;
                    for (int oy = -patchHalf; oy <= patchHalf; oy += step * 2) {
                        const int ry = cy + oy;
                        const int cy2 = clampi(ry + dy, 0, h - 1);
                        for (int ox = -patchHalf; ox <= patchHalf; ox += step * 2) {
                            const int rx = cx + ox;
                            const int cx2 = clampi(rx + dx, 0, w - 1);
                            const float l1 = lumaOf(ref.rgb.data() + (size_t(ry) * w + rx) * 3);
                            const float l2 = lumaOf(cand.rgb.data() + (size_t(cy2) * w + cx2) * 3);
                            err += std::fabs(l1 - l2);
                        }
                    }
                    if (err < bestErr) {
                        bestErr = err;
                        pDx = dx;
                        pDy = dy;
                    }
                }
            }
            int fDx = pDx, fDy = pDy;
            for (int dy = pDy - 1; dy <= pDy + 1; ++dy) {
                for (int dx = pDx - 1; dx <= pDx + 1; ++dx) {
                    double err = 0.0;
                    for (int oy = -patchHalf; oy <= patchHalf; oy += step * 2) {
                        const int ry = cy + oy;
                        const int cy2 = clampi(ry + dy, 0, h - 1);
                        for (int ox = -patchHalf; ox <= patchHalf; ox += step * 2) {
                            const int rx = cx + ox;
                            const int cx2 = clampi(rx + dx, 0, w - 1);
                            const float l1 = lumaOf(ref.rgb.data() + (size_t(ry) * w + rx) * 3);
                            const float l2 = lumaOf(cand.rgb.data() + (size_t(cy2) * w + cx2) * 3);
                            err += std::fabs(l1 - l2);
                        }
                    }
                    if (err < bestErr) {
                        bestErr = err;
                        fDx = dx;
                        fDy = dy;
                    }
                }
            }
            dxs.push_back(fDx);
            dys.push_back(fDy);
        }
    }
    std::sort(dxs.begin(), dxs.end());
    std::sort(dys.begin(), dys.end());
    bestDx = dxs[dxs.size() / 2];
    bestDy = dys[dys.size() / 2];
}

void separableBoxBlurFloat(const float* src, float* tmp, float* dst, int w, int h, int r) {
    if (r <= 0) {
        std::memcpy(dst, src, size_t(w) * h * sizeof(float));
        return;
    }
    const float invK = 1.0f / float(2 * r + 1);
    for (int y = 0; y < h; ++y) {
        const float* row = src + size_t(y) * w;
        float* out = tmp + size_t(y) * w;
        float sum = row[0] * float(r + 1);
        for (int k = 1; k <= r; ++k) sum += row[std::min(w - 1, k)];
        for (int x = 0; x < w; ++x) {
            out[x] = sum * invK;
            sum += row[std::min(w - 1, x + r + 1)] - row[std::max(0, x - r)];
        }
    }
    for (int x = 0; x < w; ++x) {
        float sum = tmp[x] * float(r + 1);
        for (int k = 1; k <= r; ++k) sum += tmp[size_t(std::min(h - 1, k)) * w + x];
        for (int y = 0; y < h; ++y) {
            dst[size_t(y) * w + x] = sum * invK;
            sum += tmp[size_t(std::min(h - 1, y + r + 1)) * w + x] - tmp[size_t(std::max(0, y - r)) * w + x];
        }
    }
}

// Fast 1D separable edge-aware bilateral pass for chroma (eliminates color speckles without smearing edges!)
void edgeAwareChromaDenoise(const float* Y, std::vector<float>& C, std::vector<float>& scratch, int w, int h, int r) {
    const size_t n = size_t(w) * h;
    if (scratch.size() < n) scratch.resize(n);
    // Horizontal
    for (int y = 0; y < h; ++y) {
        const size_t rowOff = size_t(y) * w;
        for (int x = 0; x < w; ++x) {
            const float yc = Y[rowOff + x];
            float sc = C[rowOff + x], sw = 1.0f;
            const int x0 = std::max(0, x - r), x1 = std::min(w - 1, x + r);
            for (int nx = x0; nx <= x1; ++nx) {
                if (nx == x) continue;
                const float dy = std::fabs(Y[rowOff + nx] - yc);
                if (dy < 22.0f) {
                    const float wt = 1.0f - dy / 22.0f;
                    sc += C[rowOff + nx] * wt;
                    sw += wt;
                }
            }
            scratch[rowOff + x] = sc / sw;
        }
    }
    // Vertical
    for (int y = 0; y < h; ++y) {
        const int y0 = std::max(0, y - r), y1 = std::min(h - 1, y + r);
        for (int x = 0; x < w; ++x) {
            const float yc = Y[size_t(y) * w + x];
            float sc = scratch[size_t(y) * w + x], sw = 1.0f;
            for (int ny = y0; ny <= y1; ++ny) {
                if (ny == y) continue;
                const size_t nIdx = size_t(ny) * w + x;
                const float dy = std::fabs(Y[nIdx] - yc);
                if (dy < 22.0f) {
                    const float wt = 1.0f - dy / 22.0f;
                    sc += scratch[nIdx] * wt;
                    sw += wt;
                }
            }
            C[size_t(y) * w + x] = sc / sw;
        }
    }
}

} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_oclock_liquidglass_NativeGlass_blurRgbaBitmap(
    JNIEnv* env, jclass, jobject srcBmp, jobject dstBmp, jint radius
) {
    if (!srcBmp || !dstBmp) return JNI_FALSE;
    AndroidBitmapInfo sInfo{}, dInfo{};
    if (AndroidBitmap_getInfo(env, srcBmp, &sInfo) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    if (AndroidBitmap_getInfo(env, dstBmp, &dInfo) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    if (sInfo.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || dInfo.format != ANDROID_BITMAP_FORMAT_RGBA_8888) return JNI_FALSE;
    if (sInfo.width != dInfo.width || sInfo.height != dInfo.height) return JNI_FALSE;

    const int w = int(sInfo.width), h = int(sInfo.height);
    if (w < 4 || h < 4 || int64_t(w) * h > 2000000) return JNI_FALSE;
    const int r = clampi(radius, 1, 24);

    void* sPtr = nullptr;
    void* dPtr = nullptr;
    if (AndroidBitmap_lockPixels(env, srcBmp, &sPtr) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    if (AndroidBitmap_lockPixels(env, dstBmp, &dPtr) != ANDROID_BITMAP_RESULT_SUCCESS) {
        AndroidBitmap_unlockPixels(env, srcBmp);
        return JNI_FALSE;
    }

    const size_t n = size_t(w) * h;
    std::vector<uint8_t> tmp(n * 4);
    auto* src = static_cast<const uint8_t*>(sPtr);
    auto* dst = static_cast<uint8_t*>(dPtr);
    const int k = 2 * r + 1;

    for (int pass = 0; pass < 2; ++pass) {
        const uint8_t* inBuf = (pass == 0) ? src : dst;
        const uint32_t inStride = (pass == 0) ? sInfo.stride : dInfo.stride;

        for (int y = 0; y < h; ++y) {
            const uint8_t* row = inBuf + size_t(y) * inStride;
            uint8_t* out = tmp.data() + size_t(y) * w * 4;
            int sr = row[0] * (r + 1), sg = row[1] * (r + 1), sb = row[2] * (r + 1);
            for (int i = 1; i <= r; ++i) {
                const uint8_t* p = row + size_t(std::min(w - 1, i)) * 4;
                sr += p[0]; sg += p[1]; sb += p[2];
            }
            for (int x = 0; x < w; ++x) {
                out[x * 4 + 0] = uint8_t(sr / k);
                out[x * 4 + 1] = uint8_t(sg / k);
                out[x * 4 + 2] = uint8_t(sb / k);
                out[x * 4 + 3] = 255;
                const uint8_t* pAdd = row + size_t(std::min(w - 1, x + r + 1)) * 4;
                const uint8_t* pRem = row + size_t(std::max(0, x - r)) * 4;
                sr += int(pAdd[0]) - int(pRem[0]);
                sg += int(pAdd[1]) - int(pRem[1]);
                sb += int(pAdd[2]) - int(pRem[2]);
            }
        }
        for (int x = 0; x < w; ++x) {
            const uint8_t* p0 = tmp.data() + size_t(x) * 4;
            int sr = p0[0] * (r + 1), sg = p0[1] * (r + 1), sb = p0[2] * (r + 1);
            for (int i = 1; i <= r; ++i) {
                const uint8_t* p = tmp.data() + (size_t(std::min(h - 1, i)) * w + x) * 4;
                sr += p[0]; sg += p[1]; sb += p[2];
            }
            for (int y = 0; y < h; ++y) {
                uint8_t* out = dst + size_t(y) * dInfo.stride + size_t(x) * 4;
                out[0] = uint8_t(sr / k);
                out[1] = uint8_t(sg / k);
                out[2] = uint8_t(sb / k);
                out[3] = 255;
                const uint8_t* pAdd = tmp.data() + (size_t(std::min(h - 1, y + r + 1)) * w + x) * 4;
                const uint8_t* pRem = tmp.data() + (size_t(std::max(0, y - r)) * w + x) * 4;
                sr += int(pAdd[0]) - int(pRem[0]);
                sg += int(pAdd[1]) - int(pRem[1]);
                sb += int(pAdd[2]) - int(pRem[2]);
            }
        }
    }

    AndroidBitmap_unlockPixels(env, dstBmp);
    AndroidBitmap_unlockPixels(env, srcBmp);
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_oclock_liquidglass_NativeGlass_computeHistogram(
    JNIEnv* env, jclass, jobject sampleBmp, jintArray outBins256
) {
    if (!sampleBmp || !outBins256 || env->GetArrayLength(outBins256) < 256) return;
    AndroidBitmapInfo info{};
    if (AndroidBitmap_getInfo(env, sampleBmp, &info) != ANDROID_BITMAP_RESULT_SUCCESS) return;
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) return;
    void* ptr = nullptr;
    if (AndroidBitmap_lockPixels(env, sampleBmp, &ptr) != ANDROID_BITMAP_RESULT_SUCCESS) return;

    jint bins[256];
    std::memset(bins, 0, sizeof(bins));
    const int w = int(info.width), h = int(info.height);
    auto* bytes = static_cast<const uint8_t*>(ptr);
    for (int y = 0; y < h; ++y) {
        const uint8_t* row = bytes + size_t(y) * info.stride;
        for (int x = 0; x < w; ++x) {
            const uint8_t r = row[x * 4 + 0];
            const uint8_t g = row[x * 4 + 1];
            const uint8_t b = row[x * 4 + 2];
            const int lum = (77 * r + 150 * g + 29 * b) >> 8;
            bins[r >> 2]++;
            bins[64 + (g >> 2)]++;
            bins[128 + (b >> 2)]++;
            bins[192 + (lum >> 2)]++;
        }
    }
    AndroidBitmap_unlockPixels(env, sampleBmp);
    env->SetIntArrayRegion(outBins256, 0, 256, bins);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_oclock_liquidglass_NativeGlass_extractYuv420Tight(
    JNIEnv* env, jclass,
    jobject yBuf, jint yRowStride,
    jobject uBuf, jobject vBuf, jint uvRowStride, jint uvPixStride,
    jint w, jint h,
    jbyteArray outPacked
) {
    if (!yBuf || !uBuf || !vBuf || !outPacked || w < 16 || h < 16) return JNI_FALSE;
    auto* yPtr = static_cast<const uint8_t*>(env->GetDirectBufferAddress(yBuf));
    auto* uPtr = static_cast<const uint8_t*>(env->GetDirectBufferAddress(uBuf));
    auto* vPtr = static_cast<const uint8_t*>(env->GetDirectBufferAddress(vBuf));
    if (!yPtr || !uPtr || !vPtr) return JNI_FALSE;

    const size_t ySize = size_t(w) * h;
    const int cw = w / 2, ch = h / 2;
    const size_t uvSize = size_t(cw) * ch;
    const size_t totalNeed = ySize + uvSize * 2;
    if (size_t(env->GetArrayLength(outPacked)) < totalNeed) return JNI_FALSE;

    std::vector<uint8_t> tight(totalNeed);
    for (int r = 0; r < h; ++r) {
        std::memcpy(tight.data() + size_t(r) * w, yPtr + size_t(r) * yRowStride, size_t(w));
    }
    uint8_t* uDst = tight.data() + ySize;
    uint8_t* vDst = tight.data() + ySize + uvSize;
    if (uvPixStride == 1) {
        for (int r = 0; r < ch; ++r) {
            std::memcpy(uDst + size_t(r) * cw, uPtr + size_t(r) * uvRowStride, size_t(cw));
            std::memcpy(vDst + size_t(r) * cw, vPtr + size_t(r) * uvRowStride, size_t(cw));
        }
    } else {
        for (int r = 0; r < ch; ++r) {
            const uint8_t* ur = uPtr + size_t(r) * uvRowStride;
            const uint8_t* vr = vPtr + size_t(r) * uvRowStride;
            uint8_t* uo = uDst + size_t(r) * cw;
            uint8_t* vo = vDst + size_t(r) * cw;
            for (int c = 0; c < cw; ++c) {
                uo[c] = ur[size_t(c) * uvPixStride];
                vo[c] = vr[size_t(c) * uvPixStride];
            }
        }
    }
    env->SetByteArrayRegion(outPacked, 0, jsize(totalNeed), reinterpret_cast<const jbyte*>(tight.data()));
    return JNI_TRUE;
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_oclock_liquidglass_NativeGlass_processPhotonicBurst(
    JNIEnv* env, jclass,
    jobjectArray packedFrames,
    jint srcW, jint srcH,
    jint rotDeg, jboolean mirrorX,
    jfloatArray evOffsetsArr,
    jobject subjectMaskBmp,
    jint mode,        // 0=PHOTO, 1=PORTRAIT, 2=NIGHT, 3=PRO
    jint style,       // 0=STD, 1=RICH_CONTRAST, 2=VIBRANT, 3=WARM, 4=COOL, 5=MONO
    jfloat aiStrength,
    jfloat bokehStrength,
    jfloat targetAspect,
    jint maxOutDim,
    jobject outOriginalPreviewBmp
) {
    if (!packedFrames || srcW < 16 || srcH < 16) return nullptr;
    const int frameCount = env->GetArrayLength(packedFrames);
    if (frameCount <= 0) return nullptr;

    std::vector<float> evOffsets(frameCount, 0.f);
    if (evOffsetsArr) {
        const int nEv = std::min(frameCount, int(env->GetArrayLength(evOffsetsArr)));
        env->GetFloatArrayRegion(evOffsetsArr, 0, nEv, evOffsets.data());
    }

    const size_t ySize = size_t(srcW) * srcH;
    const int cw = srcW / 2, ch = srcH / 2;
    const size_t uvSize = size_t(cw) * ch;
    const size_t minFrameBytes = ySize + uvSize * 2;

    // 1. Pick sharpest 0-EV reference frame using raw Y plane directly (zero RGB allocation!)
    int refIdx = -1;
    float bestSharp = -1.f;
    std::vector<uint8_t> rawBuf;
    for (int i = 0; i < frameCount; ++i) {
        auto arr = static_cast<jbyteArray>(env->GetObjectArrayElement(packedFrames, i));
        if (!arr) continue;
        const jsize len = env->GetArrayLength(arr);
        if (size_t(len) >= minFrameBytes && std::fabs(evOffsets[i]) < 0.15f) {
            rawBuf.resize(size_t(len));
            env->GetByteArrayRegion(arr, 0, len, reinterpret_cast<jbyte*>(rawBuf.data()));
            float s = measureYSharpness(rawBuf.data(), srcW, srcH);
            if (s > bestSharp) {
                bestSharp = s;
                refIdx = i;
            }
        }
        env->DeleteLocalRef(arr);
    }
    if (refIdx < 0) refIdx = 0;

    // Unpack ONLY the reference frame
    RgbFrame ref;
    {
        auto refArr = static_cast<jbyteArray>(env->GetObjectArrayElement(packedFrames, refIdx));
        if (!refArr) return nullptr;
        const jsize len = env->GetArrayLength(refArr);
        if (size_t(len) < minFrameBytes) { env->DeleteLocalRef(refArr); return nullptr; }
        rawBuf.resize(size_t(len));
        env->GetByteArrayRegion(refArr, 0, len, reinterpret_cast<jbyte*>(rawBuf.data()));
        env->DeleteLocalRef(refArr);
        if (!unpackYuvToRgb(
            rawBuf.data(), rawBuf.data() + ySize, rawBuf.data() + ySize + uvSize,
            srcW, cw, 1, srcW, srcH, rotDeg, mirrorX == JNI_TRUE, targetAspect, maxOutDim, ref
        )) return nullptr;
    }

    const int w = ref.w;
    const int h = ref.h;
    const size_t nPix = size_t(w) * h;

    // Populate untouched Before/After reference preview bitmap
    if (outOriginalPreviewBmp) {
        AndroidBitmapInfo oInfo{};
        if (AndroidBitmap_getInfo(env, outOriginalPreviewBmp, &oInfo) == ANDROID_BITMAP_RESULT_SUCCESS &&
            oInfo.format == ANDROID_BITMAP_FORMAT_RGBA_8888) {
            void* oPtr = nullptr;
            if (AndroidBitmap_lockPixels(env, outOriginalPreviewBmp, &oPtr) == ANDROID_BITMAP_RESULT_SUCCESS) {
                const int ow = int(oInfo.width), oh = int(oInfo.height);
                auto* dst = static_cast<uint8_t*>(oPtr);
                for (int y = 0; y < oh; ++y) {
                    const int sy = clampi((y * h) / oh, 0, h - 1);
                    uint8_t* row = dst + size_t(y) * oInfo.stride;
                    for (int x = 0; x < ow; ++x) {
                        const int sx = clampi((x * w) / ow, 0, w - 1);
                        const uint8_t* p = ref.rgb.data() + (size_t(sy) * w + sx) * 3;
                        row[x * 4 + 0] = p[0];
                        row[x * 4 + 1] = p[1];
                        row[x * 4 + 2] = p[2];
                        row[x * 4 + 3] = 255;
                    }
                }
                AndroidBitmap_unlockPixels(env, outOriginalPreviewBmp);
            }
        }
    }

    // 2. Streaming Multi-Frame Alignment & Fusion into hdrR/G/B (reuses ONE cand buffer!)
    std::vector<float> hdrR(nPix), hdrG(nPix), hdrB(nPix), hdrW(nPix, 1.0f);
    for (size_t i = 0; i < nPix; ++i) {
        hdrR[i] = float(ref.rgb[i * 3 + 0]);
        hdrG[i] = float(ref.rgb[i * 3 + 1]);
        hdrB[i] = float(ref.rgb[i * 3 + 2]);
    }

    const bool nightMode = (mode == 2);
    RgbFrame cand;
    for (int f = 0; f < frameCount; ++f) {
        if (f == refIdx) continue;
        auto arr = static_cast<jbyteArray>(env->GetObjectArrayElement(packedFrames, f));
        if (!arr) continue;
        const jsize len = env->GetArrayLength(arr);
        if (size_t(len) < minFrameBytes) { env->DeleteLocalRef(arr); continue; }
        rawBuf.resize(size_t(len));
        env->GetByteArrayRegion(arr, 0, len, reinterpret_cast<jbyte*>(rawBuf.data()));
        env->DeleteLocalRef(arr);

        if (!unpackYuvToRgb(
            rawBuf.data(), rawBuf.data() + ySize, rawBuf.data() + ySize + uvSize,
            srcW, cw, 1, srcW, srcH, rotDeg, mirrorX == JNI_TRUE, targetAspect, maxOutDim, cand
        ) || cand.w != w || cand.h != h) continue;

        int dx = 0, dy = 0;
        estimateGlobalShift(ref, cand, dx, dy);
        const float ev = (f < int(evOffsets.size())) ? evOffsets[f] : 0.f;
        const float baseSigma = nightMode ? 24.0f : 16.0f;

        // Measure actual exposure brightness ratio between ref and cand so we handle both
        // hardware AE-bracketed frames AND hardware that keeps 0 EV across rapid bursts!
        float autoGain = 1.0f;
        if (std::fabs(ev) > 0.25f) {
            double sRef = 0.0, sCand = 0.0;
            int cnt = 0;
            const int stepM = std::max(4, std::min(w, h) / 64);
            for (int y = h / 4; y < (h * 3) / 4; y += stepM) {
                const int cy = clampi(y + dy, 0, h - 1);
                for (int x = w / 4; x < (w * 3) / 4; x += stepM) {
                    const int cx = clampi(x + dx, 0, w - 1);
                    const float ry = lumaOf(ref.rgb.data() + (size_t(y) * w + x) * 3);
                    const float cyv = lumaOf(cand.rgb.data() + (size_t(cy) * w + cx) * 3);
                    if (ry > 12.f && ry < 238.f && cyv > 12.f && cyv < 238.f) {
                        sRef += ry;
                        sCand += cyv;
                        cnt++;
                    }
                }
            }
            if (cnt > 24 && sCand > 1.0) {
                autoGain = clampf(float(sRef / sCand), 0.45f, 2.25f);
            }
        }
        const bool isHighlightFrame = (ev < -0.25f && autoGain > 1.25f);
        const bool isShadowFrame = (ev > 0.25f && autoGain < 0.82f);

        for (int y = 0; y < h; ++y) {
            const int cy = clampi(y + dy, 0, h - 1);
            for (int x = 0; x < w; ++x) {
                const int cx = clampi(x + dx, 0, w - 1);
                const size_t iRef = size_t(y) * w + x;
                const size_t iCand = size_t(cy) * w + cx;

                const float rr = ref.rgb[iRef * 3 + 0], rg = ref.rgb[iRef * 3 + 1], rb = ref.rgb[iRef * 3 + 2];
                const float cr = cand.rgb[iCand * 3 + 0], cg = cand.rgb[iCand * 3 + 1], cb = cand.rgb[iCand * 3 + 2];

                const float yr = 0.299f * rr + 0.587f * rg + 0.114f * rb;
                const float yc = 0.299f * cr + 0.587f * cg + 0.114f * cb;

                float expWeight = 1.0f;
                const float gain = autoGain;
                if (isHighlightFrame) {
                    const float clipT = clampf((yr - 195.0f) / 55.0f, 0.f, 1.f);
                    expWeight = 0.20f + 2.4f * clipT;
                } else if (isShadowFrame) {
                    const float darkT = clampf((65.0f - yr) / 55.0f, 0.f, 1.f);
                    expWeight = 0.20f + 2.0f * darkT;
                }

                const float corrCr = clampf(cr * gain, 0.f, 255.f);
                const float corrCg = clampf(cg * gain, 0.f, 255.f);
                const float corrCb = clampf(cb * gain, 0.f, 255.f);
                const float corrYc = clampf(yc * gain, 0.f, 255.f);

                const float diff = std::fabs(corrYc - yr);
                const float sigma = baseSigma + (255.0f - yr) * 0.04f;
                const float wGhost = std::exp(-(diff * diff) / (2.0f * sigma * sigma));
                const float wTotal = wGhost * expWeight;

                hdrR[iRef] += corrCr * wTotal;
                hdrG[iRef] += corrCg * wTotal;
                hdrB[iRef] += corrCb * wTotal;
                hdrW[iRef] += wTotal;
            }
        }
    }
    // Release raw & reference RGB buffers immediately before tone/detail passes!
    std::vector<uint8_t>().swap(rawBuf);
    std::vector<uint8_t>().swap(ref.rgb);
    std::vector<uint8_t>().swap(cand.rgb);

    // Normalize fused RGB into Y, Cb, Cr and free hdrW immediately
    double sumLuma = 0.0, sumR = 0.0, sumG = 0.0, sumB = 0.0;
    int darkCount = 0, brightCount = 0;

    std::vector<float> Y(nPix), Cb(nPix), Cr(nPix);
    for (size_t i = 0; i < nPix; ++i) {
        const float inv = 1.0f / std::max(1.0f, hdrW[i]);
        const float r = clampf(hdrR[i] * inv, 0.f, 255.f);
        const float g = clampf(hdrG[i] * inv, 0.f, 255.f);
        const float b = clampf(hdrB[i] * inv, 0.f, 255.f);

        const float yv = 0.299f * r + 0.587f * g + 0.114f * b;
        Y[i] = yv;
        Cb[i] = -0.168736f * r - 0.331264f * g + 0.5f * b;
        Cr[i] = 0.5f * r - 0.418688f * g - 0.081312f * b;

        sumLuma += yv;
        sumR += r; sumG += g; sumB += b;
        if (yv < 45.f) darkCount++;
        if (yv > 215.f) brightCount++;
    }
    std::vector<float>().swap(hdrW);

    const float meanLuma = float(sumLuma / std::max<size_t>(1, nPix));
    const float darkFrac = float(darkCount) / float(std::max<size_t>(1, nPix));
    const float brightFrac = float(brightCount) / float(std::max<size_t>(1, nPix));
    const float strength = clampf(aiStrength, 0.f, 1.3f);

    // Reuse hdrR/G/B as blur/scratch buffers during denoise + tone + detail, then write final RGB back into hdrR/G/B!
    // 3. Separable Edge-Aware Chroma Denoise
    if (strength > 0.05f) {
        const int crRadius = (nightMode || meanLuma < 85.f) ? 4 : 3;
        edgeAwareChromaDenoise(Y.data(), Cb, hdrR, w, h, crRadius);
        edgeAwareChromaDenoise(Y.data(), Cr, hdrR, w, h, crRadius);
    }

    // 4. Optional ML Kit Subject Mask Upsampling
    std::vector<float> subjAlpha;
    bool hasSubjectMask = false;
    if (subjectMaskBmp) {
        AndroidBitmapInfo mInfo{};
        if (AndroidBitmap_getInfo(env, subjectMaskBmp, &mInfo) == ANDROID_BITMAP_RESULT_SUCCESS &&
            mInfo.format == ANDROID_BITMAP_FORMAT_RGBA_8888) {
            void* mPtr = nullptr;
            if (AndroidBitmap_lockPixels(env, subjectMaskBmp, &mPtr) == ANDROID_BITMAP_RESULT_SUCCESS) {
                const int mw = int(mInfo.width), mh = int(mInfo.height);
                const auto* mb = static_cast<const uint8_t*>(mPtr);
                subjAlpha.resize(nPix, 0.f);
                for (int y = 0; y < h; ++y) {
                    const float fy = (y + 0.5f) * float(mh) / float(h) - 0.5f;
                    const int y0 = clampi(int(std::floor(fy)), 0, mh - 1);
                    const int y1 = std::min(mh - 1, y0 + 1);
                    const float wy = clampf(fy - y0, 0.f, 1.f);
                    for (int x = 0; x < w; ++x) {
                        const float fx = (x + 0.5f) * float(mw) / float(w) - 0.5f;
                        const int x0 = clampi(int(std::floor(fx)), 0, mw - 1);
                        const int x1 = std::min(mw - 1, x0 + 1);
                        const float wx = clampf(fx - x0, 0.f, 1.f);
                        const float a00 = mb[size_t(y0) * mInfo.stride + size_t(x0) * 4 + 3] / 255.f;
                        const float a10 = mb[size_t(y0) * mInfo.stride + size_t(x1) * 4 + 3] / 255.f;
                        const float a01 = mb[size_t(y1) * mInfo.stride + size_t(x0) * 4 + 3] / 255.f;
                        const float a11 = mb[size_t(y1) * mInfo.stride + size_t(x1) * 4 + 3] / 255.f;
                        const float a0 = a00 + (a10 - a00) * wx;
                        const float a1 = a01 + (a11 - a01) * wx;
                        subjAlpha[size_t(y) * w + x] = a0 + (a1 - a0) * wy;
                    }
                }
                AndroidBitmap_unlockPixels(env, subjectMaskBmp);
                hasSubjectMask = true;
            }
        }
    }

    // 5. Multi-Scale Smart HDR Local Tone Mapping + Halo-Clamped Deep Fusion Micro-Detail
    // Reuse hdrR as tmp, hdrG as blur3, hdrB as blurBase (blur9 stored separately only briefly)
    std::vector<float> blur9(nPix);
    separableBoxBlurFloat(Y.data(), hdrR.data(), hdrG.data(), w, h, 1);
    separableBoxBlurFloat(Y.data(), hdrR.data(), blur9.data(), w, h, 4);
    const int baseRad = clampi(std::min(w, h) / 48, 8, 28);
    separableBoxBlurFloat(Y.data(), hdrR.data(), hdrB.data(), w, h, baseRad);

    const float autoShadowLift = clampf((118.f - meanLuma) / 95.f + darkFrac * 0.45f, 0.08f, nightMode ? 0.58f : 0.40f) * strength;
    const float autoHighlightPull = clampf(brightFrac * 1.4f + 0.12f, 0.10f, 0.36f) * strength;
    const float contrastBoost = (style == 1 ? 0.16f : 0.08f) * strength;

    const double avgG = std::max(1.0, sumG / nPix);
    const double avgR = std::max(1.0, sumR / nPix);
    const double avgB = std::max(1.0, sumB / nPix);
    const double lumAvg = (avgR + avgG + avgB) / 3.0;
    const float awbBlend = 0.20f * strength;
    const float wbR = 1.0f + awbBlend * clampf(float(lumAvg / avgR - 1.0), -0.14f, 0.14f);
    const float wbG = 1.0f + awbBlend * clampf(float(lumAvg / avgG - 1.0), -0.09f, 0.09f);
    const float wbB = 1.0f + awbBlend * clampf(float(lumAvg / avgB - 1.0), -0.14f, 0.14f);

    for (int y = 0; y < h; ++y) {
        const int ym = std::max(0, y - 1), yp = std::min(h - 1, y + 1);
        for (int x = 0; x < w; ++x) {
            const size_t idx = size_t(y) * w + x;
            const float yOrig = Y[idx];
            const float yNorm = clampf(yOrig / 255.0f, 0.f, 1.f);
            const float b3 = hdrG[idx];
            const float baseNorm = clampf(hdrB[idx] / 255.0f, 0.f, 1.f);

            float toneGain = 1.0f;
            if (baseNorm < 0.42f) {
                const float st = 1.0f - baseNorm / 0.42f;
                toneGain += autoShadowLift * st * st * 0.65f;
            }
            if (baseNorm > 0.68f) {
                const float ht = (baseNorm - 0.68f) / 0.32f;
                toneGain -= autoHighlightPull * ht * ht * 0.30f;
            }
            if (hasSubjectMask && mode != 1) {
                const float sa = subjAlpha[idx];
                if (sa > 0.1f && yNorm < 0.55f) {
                    toneGain += sa * 0.14f * strength * (1.0f - yNorm / 0.55f);
                }
            }

            float yMapped = clampf(yOrig * toneGain, 0.f, 255.f);
            const float yn = yMapped / 255.0f;
            const float sCurve = yn * yn * (3.0f - 2.0f * yn);
            yMapped = (yn + (sCurve - yn) * contrastBoost) * 255.0f;

            const float fine = yOrig - b3;
            const float med = b3 - blur9[idx];

            const int xm = std::max(0, x - 1), xp = std::min(w - 1, x + 1);
            const float yL = Y[size_t(y) * w + xm], yR = Y[size_t(y) * w + xp];
            const float yU = Y[size_t(ym) * w + x], yD = Y[size_t(yp) * w + x];
            const float grad = std::fabs(yR - yL) + std::fabs(yD - yU);

            const float noiseGate = clampf((grad - 4.5f) / 10.0f, 0.08f, 1.0f);
            const float edgeSuppress = clampf(1.0f - (grad - 42.0f) / 90.0f, 0.35f, 1.0f);
            const float subjSharpBoost = (hasSubjectMask && subjAlpha[idx] > 0.3f) ? 1.18f : 1.0f;

            const float detailScale = strength * noiseGate * edgeSuppress * subjSharpBoost;
            const float yDetailed = yMapped + fine * (0.44f * detailScale) + med * (0.16f * detailScale);

            const float yMin = std::min({yOrig, yL, yR, yU, yD});
            const float yMax = std::max({yOrig, yL, yR, yU, yD});
            const float scaleRatio = yMapped / std::max(1.0f, yOrig);
            const float loClamp = clampf(yMin * scaleRatio - 3.0f, 0.f, 255.f);
            const float hiClamp = clampf(yMax * scaleRatio + 3.0f, 0.f, 255.f);
            const float yFinal = clampf(yDetailed, loClamp, hiClamp);

            const float chromaScale = clampf(0.95f + 0.18f * (yFinal / std::max(12.0f, yOrig)), 0.72f, 1.24f);
            const float cb = Cb[idx] * chromaScale;
            const float cr = Cr[idx] * chromaScale;

            float r = (yFinal + 1.40200f * cr) * wbR;
            float g = (yFinal - 0.34414f * cb - 0.71414f * cr) * wbG;
            float b = (yFinal + 1.77200f * cb) * wbB;

            const float maxC = std::max({r, g, b});
            const float minC = std::min({r, g, b});
            const float sat = (maxC > 1.f) ? (maxC - minC) / maxC : 0.f;
            const float skinDist = std::hypot((Cb[idx] + 14.0f) / 14.0f, (Cr[idx] - 20.0f) / 16.0f);
            const float skinProtect = clampf((skinDist - 0.55f) / 0.75f, 0.20f, 1.0f);

            float vibranceAmt = 0.14f * strength;
            if (style == 2) vibranceAmt = 0.28f;
            else if (style == 1) vibranceAmt = 0.18f;

            const float vibScale = 1.0f + vibranceAmt * (1.0f - sat) * skinProtect;
            const float lumaF = 0.299f * r + 0.587f * g + 0.114f * b;
            r = lumaF + (r - lumaF) * vibScale;
            g = lumaF + (g - lumaF) * vibScale;
            b = lumaF + (b - lumaF) * vibScale;

            if (style == 3) {
                r *= 1.055f; g *= 1.015f; b *= 0.925f;
            } else if (style == 4) {
                r *= 0.945f; g *= 0.995f; b *= 1.065f;
            } else if (style == 5) {
                const float mono = clampf(0.34f * r + 0.56f * g + 0.10f * b, 0.f, 255.f);
                const float mn = mono / 255.0f;
                const float mCurve = mn * mn * (3.0f - 2.0f * mn);
                const float mOut = (mn + (mCurve - mn) * 0.24f) * 255.0f;
                r = mOut; g = mOut; b = mOut;
            }

            auto softKnee = [](float v) -> float {
                if (v <= 236.0f) return clampf(v, 0.f, 255.f);
                const float t = (v - 236.0f) / 48.0f;
                return clampf(236.0f + 19.0f * (t / (1.0f + t)), 0.f, 255.f);
            };
            hdrR[idx] = softKnee(r);
            hdrG[idx] = softKnee(g);
            hdrB[idx] = softKnee(b);
        }
    }

    // Free Y, Cb, Cr, blur9 before optional Portrait Bokeh so peak RAM stays super low!
    std::vector<float>().swap(Y);
    std::vector<float>().swap(Cb);
    std::vector<float>().swap(Cr);
    std::vector<float>().swap(blur9);

    // 6. Portrait Mode Optical Disc Bokeh (reuses two temporary buffers per channel)
    if (mode == 1 && hasSubjectMask && bokehStrength > 0.05f) {
        const int maxBokehR = clampi(int(std::round(bokehStrength * (std::min(w, h) / 140.0f))), 4, 24);
        std::vector<float> tmp(nPix), bok(nPix);
        auto applyBokehChannel = [&](std::vector<float>& chBuf) {
            separableBoxBlurFloat(chBuf.data(), tmp.data(), bok.data(), w, h, maxBokehR);
            separableBoxBlurFloat(bok.data(), tmp.data(), bok.data(), w, h, std::max(2, maxBokehR / 2));
            for (size_t i = 0; i < nPix; ++i) {
                const float fg = clampf(subjAlpha[i], 0.f, 1.f);
                chBuf[i] = chBuf[i] * fg + bok[i] * (1.0f - fg);
            }
        };
        applyBokehChannel(hdrR);
        applyBokehChannel(hdrG);
        applyBokehChannel(hdrB);
    }

    // Create output ARGB_8888 Bitmap cleanly
    jclass bmpCls = env->FindClass("android/graphics/Bitmap");
    jclass cfgCls = env->FindClass("android/graphics/Bitmap$Config");
    jfieldID argbField = env->GetStaticFieldID(cfgCls, "ARGB_8888", "Landroid/graphics/Bitmap$Config;");
    jobject argbCfg = env->GetStaticObjectField(cfgCls, argbField);
    jmethodID createMid = env->GetStaticMethodID(
        bmpCls, "createBitmap", "(IILandroid/graphics/Bitmap$Config;)Landroid/graphics/Bitmap;"
    );
    jobject outBmp = env->CallStaticObjectMethod(bmpCls, createMid, w, h, argbCfg);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return nullptr;
    }
    if (!outBmp) return nullptr;

    AndroidBitmapInfo outInfo{};
    if (AndroidBitmap_getInfo(env, outBmp, &outInfo) != ANDROID_BITMAP_RESULT_SUCCESS) return nullptr;
    void* outPtr = nullptr;
    if (AndroidBitmap_lockPixels(env, outBmp, &outPtr) != ANDROID_BITMAP_RESULT_SUCCESS) return nullptr;

    auto* dst = static_cast<uint8_t*>(outPtr);
    for (int y = 0; y < h; ++y) {
        uint8_t* row = dst + size_t(y) * outInfo.stride;
        for (int x = 0; x < w; ++x) {
            const size_t idx = size_t(y) * w + x;
            row[x * 4 + 0] = clampU8(hdrR[idx]);
            row[x * 4 + 1] = clampU8(hdrG[idx]);
            row[x * 4 + 2] = clampU8(hdrB[idx]);
            row[x * 4 + 3] = 255;
        }
    }
    AndroidBitmap_unlockPixels(env, outBmp);
    return outBmp;
}
