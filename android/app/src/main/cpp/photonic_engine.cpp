#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <thread>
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

inline float lumaOf(const uint8_t* p) {
    return 0.299f * p[0] + 0.587f * p[1] + 0.114f * p[2];
}

int getWorkerCount() {
    unsigned int hw = std::thread::hardware_concurrency();
    if (hw == 0) hw = 4;
    return clampi(int(hw), 2, 6);
}

template <typename Fn>
void parallelForRows(int total, int maxWorkers, Fn&& fn) {
    if (total <= 0) return;
    const int workers = std::min(total, std::max(1, maxWorkers));
    if (workers <= 1 || total < 32) {
        fn(0, total);
        return;
    }
    std::vector<std::thread> threads;
    threads.reserve(size_t(workers - 1));
    const int chunk = (total + workers - 1) / workers;
    for (int t = 0; t < workers - 1; ++t) {
        const int y0 = t * chunk;
        const int y1 = std::min(total, y0 + chunk);
        if (y0 >= y1) break;
        threads.emplace_back([&, y0, y1]() { fn(y0, y1); });
    }
    const int lastStart = (workers - 1) * chunk;
    if (lastStart < total) fn(lastStart, total);
    for (auto& th : threads) {
        if (th.joinable()) th.join();
    }
}

struct RgbFrame {
    int w = 0;
    int h = 0;
    std::vector<uint8_t> rgb;
};

struct CriticPlan {
    float exposureScale = 1.0f;
    float highlightPull = 0.0f;
    float shadowLift = 0.0f;
    float contrastAmt = 0.0f;
    float castR = 1.0f;
    float castG = 1.0f;
    float castB = 1.0f;
    float flatSmoothAmt = 0.0f;
    float noiseGateThresh = 12.0f;
    bool needed = false;
};

struct NeuralPhotonicSession {
    int baseW = 0;
    int baseH = 0;
    int outW = 0;
    int outH = 0;
    int srInW = 0;
    int srInH = 0;
    int srOutW = 0;
    int srOutH = 0;
    bool hasSrOutput = false;

    std::vector<uint8_t> baseRgb;   // 6-frame fused RGB at native baseW x baseH
    std::vector<float> srPadY;      // Reflect-padded [srInH + 16][srInW + 16] normalized [0..1]
    std::vector<float> srOutY;      // FSRCNN_x2 neural output [srOutH][srOutW] in [0..1]
    std::vector<uint8_t> stage2Rgb; // Output of AI Stage 1 (SR) + Stage 2 (Zero-DCE++ + 3D LUT) at outW x outH

    float postMeanY = 0.45f;
    float postClipHi = 0.0f;
    float postCrushLo = 0.0f;
    float postAvgR = 0.45f;
    float postAvgG = 0.45f;
    float postAvgB = 0.45f;
    float postNoiseSigma = 2.0f;
    CriticPlan criticPlan{};
};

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

inline float samplePlaneBilinear(const uint8_t* plane, int stride, int w, int h, float fx, float fy) {
    const float cx = clampf(fx, 0.f, float(w - 1));
    const float cy = clampf(fy, 0.f, float(h - 1));
    const int x0 = int(cx);
    const int y0 = int(cy);
    const int x1 = std::min(w - 1, x0 + 1);
    const int y1 = std::min(h - 1, y0 + 1);
    const float wx = cx - x0;
    const float wy = cy - y0;

    const float p00 = float(plane[size_t(y0) * stride + x0]);
    const float p10 = float(plane[size_t(y0) * stride + x1]);
    const float p01 = float(plane[size_t(y1) * stride + x0]);
    const float p11 = float(plane[size_t(y1) * stride + x1]);
    const float r0 = p00 + (p10 - p00) * wx;
    const float r1 = p01 + (p11 - p01) * wx;
    return r0 + (r1 - r0) * wy;
}

void resolveBaseAndTargetDims(
    int srcW, int srcH, int rotDeg, float targetAspect,
    int maxOutDim, bool enableAiSr,
    int& cropX, int& cropY, int& cropW, int& cropH,
    int& baseW, int& baseH, int& outW, int& outH
) {
    const int rot = ((rotDeg % 360) + 360) % 360;
    const int rotW = (rot == 90 || rot == 270) ? srcH : srcW;
    const int rotH = (rot == 90 || rot == 270) ? srcW : srcH;

    cropX = 0; cropY = 0; cropW = rotW; cropH = rotH;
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

    const int cappedMax = maxOutDim > 0 ? std::min(maxOutDim, 4200) : 4032;
    const int longCrop = std::max(cropW, cropH);

    // Native fusion always preserves clean 1:1 sensor pixels up to cappedMax
    float baseScale = (longCrop > cappedMax) ? (float(cappedMax) / float(longCrop)) : 1.0f;
    baseW = std::max(16, int(std::round(cropW * baseScale)) & ~1);
    baseH = std::max(16, int(std::round(cropH * baseScale)) & ~1);

    // Output resolution with FSRCNN_x2 Super-Resolution upgrades < 3650px sensors cleanly toward ~4032px
    float outScale = baseScale;
    if (enableAiSr && longCrop >= 320 && longCrop < 3650) {
        const float targetSr = float(std::min(cappedMax, 4032));
        outScale = clampf(targetSr / float(longCrop), 1.0f, 2.0f);
    }
    outW = std::max(16, int(std::round(cropW * outScale)) & ~1);
    outH = std::max(16, int(std::round(cropH * outScale)) & ~1);
}

// Multi-threaded fast YUV420 -> RGB unpack with exact sensor rotation, mirror, aspect crop & bilinear chroma
bool unpackYuvToRgbMT(
    const uint8_t* yPlane,
    const uint8_t* uPlane,
    const uint8_t* vPlane,
    int yStride,
    int uvStride,
    int srcW,
    int srcH,
    int rotDeg,
    bool mirrorX,
    int cropX, int cropY, int cropW, int cropH,
    int outW, int outH,
    int workers,
    RgbFrame& out
) {
    if (!yPlane || !uPlane || !vPlane || srcW < 16 || srcH < 16) return false;
    const int rot = ((rotDeg % 360) + 360) % 360;
    const int rotW = (rot == 90 || rot == 270) ? srcH : srcW;
    const int rotH = (rot == 90 || rot == 270) ? srcW : srcH;
    const int cw = srcW / 2;
    const int ch = srcH / 2;

    out.w = outW;
    out.h = outH;
    out.rgb.resize(size_t(outW) * outH * 3);

    const float scaleX = float(cropW) / float(outW);
    const float scaleY = float(cropH) / float(outH);
    const bool oneToOne = (std::fabs(scaleX - 1.0f) < 1e-3f && std::fabs(scaleY - 1.0f) < 1e-3f);

    parallelForRows(outH, workers, [&](int y0, int y1) {
        for (int dy = y0; dy < y1; ++dy) {
            const float ryf = oneToOne
                ? clampf(float(cropY + dy), 0.f, float(rotH - 1))
                : clampf(float(cropY) + (dy + 0.5f) * scaleY - 0.5f, 0.f, float(rotH - 1));
            uint8_t* dstRow = out.rgb.data() + size_t(dy) * outW * 3;
            for (int dx = 0; dx < outW; ++dx) {
                float rxf = oneToOne
                    ? clampf(float(cropX + dx), 0.f, float(rotW - 1))
                    : clampf(float(cropX) + (dx + 0.5f) * scaleX - 0.5f, 0.f, float(rotW - 1));
                if (mirrorX) rxf = float(rotW - 1) - rxf;

                float sxf = 0.f, syf = 0.f;
                switch (rot) {
                    case 90:
                        sxf = ryf;
                        syf = float(srcH - 1) - rxf;
                        break;
                    case 180:
                        sxf = float(srcW - 1) - rxf;
                        syf = float(srcH - 1) - ryf;
                        break;
                    case 270:
                        sxf = float(srcW - 1) - ryf;
                        syf = rxf;
                        break;
                    default:
                        sxf = rxf;
                        syf = ryf;
                        break;
                }
                sxf = clampf(sxf, 0.f, float(srcW - 1));
                syf = clampf(syf, 0.f, float(srcH - 1));

                const float Y = oneToOne
                    ? float(yPlane[size_t(int(syf + 0.5f)) * yStride + int(sxf + 0.5f)])
                    : samplePlaneBilinear(yPlane, yStride, srcW, srcH, sxf, syf);

                const float ufx = sxf * 0.5f - 0.25f;
                const float ufy = syf * 0.5f - 0.25f;
                const float U = samplePlaneBilinear(uPlane, uvStride, cw, ch, ufx, ufy) - 128.0f;
                const float V = samplePlaneBilinear(vPlane, uvStride, cw, ch, ufx, ufy) - 128.0f;

                dstRow[dx * 3 + 0] = clampU8(Y + 1.40200f * V);
                dstRow[dx * 3 + 1] = clampU8(Y - 0.34414f * U - 0.71414f * V);
                dstRow[dx * 3 + 2] = clampU8(Y + 1.77200f * U);
            }
        }
    });
    return true;
}

void estimateGlobalShift(const RgbFrame& ref, const RgbFrame& cand, float gain, int& bestDx, int& bestDy) {
    bestDx = 0;
    bestDy = 0;
    const int w = ref.w, h = ref.h;
    if (w < 120 || h < 120 || cand.w != w || cand.h != h) return;

    const int step = 2;
    const int search = 16;
    const int patchHalf = 22;
    std::vector<int> dxs, dys;
    const float fracs[3] = {0.30f, 0.50f, 0.70f};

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
                            const float l2 = clampf(lumaOf(cand.rgb.data() + (size_t(cy2) * w + cx2) * 3) * gain, 0.f, 255.f);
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
                            const float l2 = clampf(lumaOf(cand.rgb.data() + (size_t(cy2) * w + cx2) * 3) * gain, 0.f, 255.f);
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

void buildSubpixelFlowGridMT(
    const RgbFrame& ref, const RgbFrame& cand, float gain,
    int gDx, int gDy, int tileSz, int workers,
    int& gridW, int& gridH,
    std::vector<float>& flowDx, std::vector<float>& flowDy
) {
    const int w = ref.w, h = ref.h;
    gridW = std::max(1, (w + tileSz - 1) / tileSz);
    gridH = std::max(1, (h + tileSz - 1) / tileSz);
    flowDx.assign(size_t(gridW) * gridH, float(gDx));
    flowDy.assign(size_t(gridW) * gridH, float(gDy));

    auto evalTileSad = [&](int x0, int y0, int x1, int y1, float sdx, float sdy) -> double {
        double err = 0.0;
        const int ix = int(std::floor(sdx));
        const int iy = int(std::floor(sdy));
        const float wx = sdx - ix;
        const float wy = sdy - iy;
        const bool sub = (wx > 0.05f || wy > 0.05f);
        for (int y = y0; y < y1; y += 4) {
            const int cy0 = clampi(y + iy, 0, h - 1);
            const int cy1 = clampi(cy0 + 1, 0, h - 1);
            for (int x = x0; x < x1; x += 4) {
                const float lRef = lumaOf(ref.rgb.data() + (size_t(y) * w + x) * 3);
                float lCand;
                if (!sub) {
                    const int cx = clampi(x + ix, 0, w - 1);
                    lCand = lumaOf(cand.rgb.data() + (size_t(cy0) * w + cx) * 3);
                } else {
                    const int cx0 = clampi(x + ix, 0, w - 1);
                    const int cx1 = clampi(cx0 + 1, 0, w - 1);
                    const float l00 = lumaOf(cand.rgb.data() + (size_t(cy0) * w + cx0) * 3);
                    const float l10 = lumaOf(cand.rgb.data() + (size_t(cy0) * w + cx1) * 3);
                    const float l01 = lumaOf(cand.rgb.data() + (size_t(cy1) * w + cx0) * 3);
                    const float l11 = lumaOf(cand.rgb.data() + (size_t(cy1) * w + cx1) * 3);
                    const float r0 = l00 + (l10 - l00) * wx;
                    const float r1 = l01 + (l11 - l01) * wx;
                    lCand = r0 + (r1 - r0) * wy;
                }
                err += std::fabs(lRef - clampf(lCand * gain, 0.f, 255.f));
            }
        }
        return err;
    };

    parallelForRows(gridH, workers, [&](int ty0, int ty1) {
        for (int ty = ty0; ty < ty1; ++ty) {
            const int y0 = ty * tileSz + 4;
            const int y1 = std::min(h - 4, (ty + 1) * tileSz - 4);
            if (y1 <= y0) continue;
            for (int tx = 0; tx < gridW; ++tx) {
                const int x0 = tx * tileSz + 4;
                const int x1 = std::min(w - 4, (tx + 1) * tileSz - 4);
                if (x1 <= x0) continue;

                int bestIx = gDx, bestIy = gDy;
                double bestErr = evalTileSad(x0, y0, x1, y1, float(gDx), float(gDy));
                for (int dy = -2; dy <= 2; ++dy) {
                    for (int dx = -2; dx <= 2; ++dx) {
                        if (dx == 0 && dy == 0) continue;
                        const double e = evalTileSad(x0, y0, x1, y1, float(gDx + dx), float(gDy + dy));
                        if (e < bestErr * 0.985) {
                            bestErr = e;
                            bestIx = gDx + dx;
                            bestIy = gDy + dy;
                        }
                    }
                }
                float bestFx = float(bestIx), bestFy = float(bestIy);
                for (int hy = -1; hy <= 1; ++hy) {
                    for (int hx = -1; hx <= 1; ++hx) {
                        if (hx == 0 && hy == 0) continue;
                        const float sfx = bestIx + hx * 0.5f;
                        const float sfy = bestIy + hy * 0.5f;
                        const double e = evalTileSad(x0, y0, x1, y1, sfx, sfy);
                        if (e < bestErr) {
                            bestErr = e;
                            bestFx = sfx;
                            bestFy = sfy;
                        }
                    }
                }
                const size_t gi = size_t(ty) * gridW + tx;
                flowDx[gi] = bestFx;
                flowDy[gi] = bestFy;
            }
        }
    });
}

float estimateRgbNoiseSigma(const uint8_t* rgb, int w, int h) {
    if (!rgb || w < 64 || h < 64) return 2.5f;
    std::vector<float> samples;
    samples.reserve(4096);
    const int step = std::max(4, std::min(w, h) / 64);
    for (int y = 8; y < h - 8; y += step) {
        const uint8_t* rU = rgb + size_t(y - 1) * w * 3;
        const uint8_t* rC = rgb + size_t(y) * w * 3;
        const uint8_t* rD = rgb + size_t(y + 1) * w * 3;
        for (int x = 8; x < w - 8; x += step) {
            const float yc = lumaOf(rC + size_t(x) * 3);
            if (yc < 14.f || yc > 240.f) continue;
            const float lap = std::fabs(
                4.0f * yc -
                (lumaOf(rC + size_t(x - 1) * 3) + lumaOf(rC + size_t(x + 1) * 3) +
                 lumaOf(rU + size_t(x) * 3) + lumaOf(rD + size_t(x) * 3))
            );
            samples.push_back(lap * 0.28f);
        }
    }
    if (samples.size() < 32) return 2.5f;
    const size_t pIdx = (samples.size() * 32) / 100;
    std::nth_element(samples.begin(), samples.begin() + pIdx, samples.end());
    return clampf(samples[pIdx], 1.2f, 16.0f);
}

inline void sampleRgbBilinear01(const uint8_t* rgb, int w, int h, float fx, float fy, float& r, float& g, float& b) {
    const float cx = clampf(fx, 0.f, float(w - 1));
    const float cy = clampf(fy, 0.f, float(h - 1));
    const int x0 = int(cx), y0 = int(cy);
    const int x1 = std::min(w - 1, x0 + 1), y1 = std::min(h - 1, y0 + 1);
    const float wx = cx - x0, wy = cy - y0;
    const float w00 = (1.f - wx) * (1.f - wy), w10 = wx * (1.f - wy);
    const float w01 = (1.f - wx) * wy, w11 = wx * wy;
    const uint8_t* p00 = rgb + (size_t(y0) * w + x0) * 3;
    const uint8_t* p10 = rgb + (size_t(y0) * w + x1) * 3;
    const uint8_t* p01 = rgb + (size_t(y1) * w + x0) * 3;
    const uint8_t* p11 = rgb + (size_t(y1) * w + x1) * 3;
    constexpr float inv255 = 1.0f / 255.0f;
    r = (p00[0] * w00 + p10[0] * w10 + p01[0] * w01 + p11[0] * w11) * inv255;
    g = (p00[1] * w00 + p10[1] * w10 + p01[1] * w01 + p11[1] * w11) * inv255;
    b = (p00[2] * w00 + p10[2] * w10 + p01[2] * w01 + p11[2] * w11) * inv255;
}

inline float sampleFloatBilinear(const float* buf, int w, int h, float fx, float fy) {
    const float cx = clampf(fx, 0.f, float(w - 1));
    const float cy = clampf(fy, 0.f, float(h - 1));
    const int x0 = int(cx), y0 = int(cy);
    const int x1 = std::min(w - 1, x0 + 1), y1 = std::min(h - 1, y0 + 1);
    const float wx = cx - x0, wy = cy - y0;
    const float p00 = buf[size_t(y0) * w + x0];
    const float p10 = buf[size_t(y0) * w + x1];
    const float p01 = buf[size_t(y1) * w + x0];
    const float p11 = buf[size_t(y1) * w + x1];
    const float r0 = p00 + (p10 - p00) * wx;
    const float r1 = p01 + (p11 - p01) * wx;
    return r0 + (r1 - r0) * wy;
}

// Exact Image-Adaptive-3DLUT Trilinear Interpolation (lut layout [3, 33, 33, 33]: c*35937 + b*1089 + g*33 + r)
inline void apply3dLutTrilinear(const float* lut, float& r, float& g, float& b) {
    constexpr int dim = 33;
    constexpr int shift = 33 * 33 * 33;
    constexpr float binSize = 1.0001f / 32.0f;
    constexpr float invBin = 1.0f / binSize;

    const float rf = clampf(r, 0.f, 0.9999f) * invBin;
    const float gf = clampf(g, 0.f, 0.9999f) * invBin;
    const float bf = clampf(b, 0.f, 0.9999f) * invBin;

    const int rId = clampi(int(rf), 0, dim - 2);
    const int gId = clampi(int(gf), 0, dim - 2);
    const int bId = clampi(int(bf), 0, dim - 2);

    const float rd = rf - rId;
    const float gd = gf - gId;
    const float bd = bf - bId;

    const int id000 = rId + gId * dim + bId * dim * dim;
    const int id100 = id000 + 1;
    const int id010 = id000 + dim;
    const int id110 = id000 + dim + 1;
    const int id001 = id000 + dim * dim;
    const int id101 = id001 + 1;
    const int id011 = id001 + dim;
    const int id111 = id001 + dim + 1;

    const float w000 = (1.f - rd) * (1.f - gd) * (1.f - bd);
    const float w100 = rd * (1.f - gd) * (1.f - bd);
    const float w010 = (1.f - rd) * gd * (1.f - bd);
    const float w110 = rd * gd * (1.f - bd);
    const float w001 = (1.f - rd) * (1.f - gd) * bd;
    const float w101 = rd * (1.f - gd) * bd;
    const float w011 = (1.f - rd) * gd * bd;
    const float w111 = rd * gd * bd;

    const float* lR = lut;
    const float* lG = lut + shift;
    const float* lB = lut + shift * 2;

    r = clampf(lR[id000]*w000 + lR[id100]*w100 + lR[id010]*w010 + lR[id110]*w110 +
               lR[id001]*w001 + lR[id101]*w101 + lR[id011]*w011 + lR[id111]*w111, 0.f, 1.f);
    g = clampf(lG[id000]*w000 + lG[id100]*w100 + lG[id010]*w010 + lG[id110]*w110 +
               lG[id001]*w001 + lG[id101]*w101 + lG[id011]*w011 + lG[id111]*w111, 0.f, 1.f);
    b = clampf(lB[id000]*w000 + lB[id100]*w100 + lB[id010]*w010 + lB[id110]*w110 +
               lB[id001]*w001 + lB[id101]*w101 + lB[id011]*w011 + lB[id111]*w111, 0.f, 1.f);
}

inline void computeStage2StatsAndCriticPlan(NeuralPhotonicSession* s) {
    const int w = s->outW, h = s->outH;
    const size_t nPix = size_t(w) * h;
    const uint8_t* rgb = s->stage2Rgb.data();
    const int step = std::max(2, std::min(w, h) / 160);

    double sumY = 0.0, sumR = 0.0, sumG = 0.0, sumB = 0.0;
    int cnt = 0, hiClip = 0, loCrush = 0;
    for (int y = 0; y < h; y += step) {
        const uint8_t* row = rgb + size_t(y) * w * 3;
        for (int x = 0; x < w; x += step) {
            const float r = row[x * 3 + 0] / 255.0f;
            const float g = row[x * 3 + 1] / 255.0f;
            const float b = row[x * 3 + 2] / 255.0f;
            const float yv = 0.299f * r + 0.587f * g + 0.114f * b;
            sumY += yv;
            sumR += r; sumG += g; sumB += b;
            if (yv > 0.96f) hiClip++;
            if (yv < 0.055f) loCrush++;
            cnt++;
        }
    }
    const double dCnt = std::max(1, cnt);
    s->postMeanY = float(sumY / dCnt);
    s->postClipHi = float(hiClip / dCnt);
    s->postCrushLo = float(loCrush / dCnt);
    s->postAvgR = float(sumR / dCnt);
    s->postAvgG = float(sumG / dCnt);
    s->postAvgB = float(sumB / dCnt);
    s->postNoiseSigma = estimateRgbNoiseSigma(rgb, w, h);

    CriticPlan plan{};
    // Case A: Highlight clip / over-brightened exposure (like DCE + 3DLUT on dark indoor or bright sky)
    if (s->postMeanY > 0.54f || s->postClipHi > 0.025f) {
        plan.exposureScale = clampf(0.51f / std::max(0.51f, s->postMeanY), 0.85f, 0.96f);
        plan.highlightPull = clampf(s->postClipHi * 2.2f + (s->postMeanY - 0.52f) * 0.8f, 0.08f, 0.30f);
        plan.contrastAmt = 0.08f;
        plan.needed = true;
    } else if (s->postCrushLo > 0.14f && s->postMeanY < 0.34f) {
        // Case B: Deep shadow crush -> clean shadow clarity lift
        plan.shadowLift = clampf((0.34f - s->postMeanY) * 0.75f + s->postCrushLo * 0.35f, 0.10f, 0.34f);
        plan.contrastAmt = 0.06f;
        plan.needed = true;
    }
    // Case C: Extreme tint cast -> gentle 25% cast neutralization while keeping warm/cool mood
    const float avgLum = (s->postAvgR + s->postAvgG + s->postAvgB) / 3.0f;
    if (avgLum > 0.06f &&
        (std::fabs(s->postAvgR - s->postAvgG) > 0.065f || std::fabs(s->postAvgB - s->postAvgG) > 0.065f)) {
        plan.castR = 1.0f + 0.24f * clampf(avgLum / std::max(0.05f, s->postAvgR) - 1.0f, -0.14f, 0.14f);
        plan.castG = 1.0f + 0.24f * clampf(avgLum / std::max(0.05f, s->postAvgG) - 1.0f, -0.08f, 0.08f);
        plan.castB = 1.0f + 0.24f * clampf(avgLum / std::max(0.05f, s->postAvgB) - 1.0f, -0.14f, 0.14f);
        plan.needed = true;
    }
    // Case D: Flat-zone residual noise polish only when sensor noise remains noticeable
    if (s->postNoiseSigma > 3.6f && nPix > 0) {
        plan.flatSmoothAmt = clampf((s->postNoiseSigma - 3.2f) / 4.5f, 0.15f, 0.65f);
        plan.noiseGateThresh = clampf(s->postNoiseSigma * 2.3f, 6.0f, 22.0f);
        plan.needed = true;
    }
    s->criticPlan = plan;
}

inline void applyCriticPixelTransform(const CriticPlan& p, float& r, float& g, float& b) {
    r *= p.castR;
    g *= p.castG;
    b *= p.castB;

    const float lum = clampf(0.299f * r + 0.587f * g + 0.114f * b, 0.f, 1.f);
    float gain = p.exposureScale;
    if (p.highlightPull > 0.01f && lum > 0.62f) {
        const float ht = (lum - 0.62f) / 0.38f;
        gain *= (1.0f - p.highlightPull * ht * ht * 0.45f);
    }
    if (p.shadowLift > 0.01f && lum < 0.38f) {
        const float st = 1.0f - lum / 0.38f;
        gain += p.shadowLift * st * st * 0.55f;
    }
    r = clampf(r * gain, 0.f, 1.f);
    g = clampf(g * gain, 0.f, 1.f);
    b = clampf(b * gain, 0.f, 1.f);

    if (p.contrastAmt > 0.005f) {
        auto sCurve = [&](float v) -> float {
            const float sc = v * v * (3.0f - 2.0f * v);
            return clampf(v + (sc - v) * p.contrastAmt, 0.f, 1.f);
        };
        r = sCurve(r);
        g = sCurve(g);
        b = sCurve(b);
    }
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

} // namespace

// ─────────────── Existing Live Viewfinder Blur / Histogram / Fast YUV Pack ───────────────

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

// ─────────────── Stage 0: Ultra-Fast Multi-Threaded 6-Frame Alignment & Burst Fusion ───────────────

extern "C" JNIEXPORT jlong JNICALL
Java_com_oclock_liquidglass_NativeGlass_fuseBurst6Frames(
    JNIEnv* env, jclass,
    jobjectArray packedFrames,
    jint srcW, jint srcH,
    jint rotDeg, jboolean mirrorX,
    jfloatArray evOffsetsArr,
    jint mode,
    jboolean aiEnabled,
    jfloat targetAspect,
    jint maxOutDim,
    jobject outOriginalPreviewBmp,
    jintArray outDims4,
    jfloatArray outStats4
) {
    if (!packedFrames || srcW < 16 || srcH < 16) return 0;
    const int frameCount = env->GetArrayLength(packedFrames);
    if (frameCount <= 0) return 0;

    std::vector<float> evOffsets(frameCount, 0.f);
    if (evOffsetsArr) {
        const int nEv = std::min(frameCount, int(env->GetArrayLength(evOffsetsArr)));
        env->GetFloatArrayRegion(evOffsetsArr, 0, nEv, evOffsets.data());
    }

    const size_t ySize = size_t(srcW) * srcH;
    const int cw = srcW / 2, ch = srcH / 2;
    const size_t uvSize = size_t(cw) * ch;
    const size_t minFrameBytes = ySize + uvSize * 2;
    const int workers = getWorkerCount();

    int cropX = 0, cropY = 0, cropW = 0, cropH = 0, baseW = 0, baseH = 0, outW = 0, outH = 0;
    resolveBaseAndTargetDims(
        srcW, srcH, rotDeg, targetAspect, maxOutDim, aiEnabled == JNI_TRUE,
        cropX, cropY, cropW, cropH, baseW, baseH, outW, outH
    );

    // 1. Pick sharpest 0-EV reference frame on raw Y plane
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

    RgbFrame ref;
    {
        auto refArr = static_cast<jbyteArray>(env->GetObjectArrayElement(packedFrames, refIdx));
        if (!refArr) return 0;
        const jsize len = env->GetArrayLength(refArr);
        if (size_t(len) < minFrameBytes) { env->DeleteLocalRef(refArr); return 0; }
        rawBuf.resize(size_t(len));
        env->GetByteArrayRegion(refArr, 0, len, reinterpret_cast<jbyte*>(rawBuf.data()));
        env->DeleteLocalRef(refArr);
        if (!unpackYuvToRgbMT(
            rawBuf.data(), rawBuf.data() + ySize, rawBuf.data() + ySize + uvSize,
            srcW, cw, srcW, srcH, rotDeg, mirrorX == JNI_TRUE,
            cropX, cropY, cropW, cropH, baseW, baseH, workers, ref
        )) return 0;
    }

    const size_t nBase = size_t(baseW) * baseH;

    // Populate untouched Before/After comparison bitmap
    if (outOriginalPreviewBmp) {
        AndroidBitmapInfo oInfo{};
        if (AndroidBitmap_getInfo(env, outOriginalPreviewBmp, &oInfo) == ANDROID_BITMAP_RESULT_SUCCESS &&
            oInfo.format == ANDROID_BITMAP_FORMAT_RGBA_8888) {
            void* oPtr = nullptr;
            if (AndroidBitmap_lockPixels(env, outOriginalPreviewBmp, &oPtr) == ANDROID_BITMAP_RESULT_SUCCESS) {
                const int ow = int(oInfo.width), oh = int(oInfo.height);
                auto* dst = static_cast<uint8_t*>(oPtr);
                for (int y = 0; y < oh; ++y) {
                    const int sy = clampi((y * baseH) / oh, 0, baseH - 1);
                    uint8_t* row = dst + size_t(y) * oInfo.stride;
                    for (int x = 0; x < ow; ++x) {
                        const int sx = clampi((x * baseW) / ow, 0, baseW - 1);
                        const uint8_t* p = ref.rgb.data() + (size_t(sy) * baseW + sx) * 3;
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

    auto* session = new NeuralPhotonicSession();
    session->baseW = baseW;
    session->baseH = baseH;
    session->outW = outW;
    session->outH = outH;
    session->baseRgb.resize(nBase * 3);

    if (frameCount == 1) {
        session->baseRgb.swap(ref.rgb);
    } else {
        std::vector<float> accR(nBase), accG(nBase), accB(nBase), accW(nBase, 1.0f);
        parallelForRows(baseH, workers, [&](int y0, int y1) {
            for (int y = y0; y < y1; ++y) {
                const size_t rowStart = size_t(y) * baseW;
                for (int x = 0; x < baseW; ++x) {
                    const size_t i = rowStart + x;
                    accR[i] = float(ref.rgb[i * 3 + 0]);
                    accG[i] = float(ref.rgb[i * 3 + 1]);
                    accB[i] = float(ref.rgb[i * 3 + 2]);
                }
            }
        });

        // Precompute fast 512-entry exp(-u^2 / 2) lookup table (eliminates ~48M std::exp calls!)
        float expLut[512];
        for (int k = 0; k < 512; ++k) {
            const float u = float(k) * (4.0f / 511.0f);
            expLut[k] = std::exp(-0.5f * u * u);
        }

        const bool nightMode = (mode == 2);
        const int tileSz = clampi(std::min(baseW, baseH) / 20, 96, 160);
        RgbFrame cand;
        std::vector<float> flowDx, flowDy;

        for (int f = 0; f < frameCount; ++f) {
            if (f == refIdx) continue;
            auto arr = static_cast<jbyteArray>(env->GetObjectArrayElement(packedFrames, f));
            if (!arr) continue;
            const jsize len = env->GetArrayLength(arr);
            if (size_t(len) < minFrameBytes) { env->DeleteLocalRef(arr); continue; }
            rawBuf.resize(size_t(len));
            env->GetByteArrayRegion(arr, 0, len, reinterpret_cast<jbyte*>(rawBuf.data()));
            env->DeleteLocalRef(arr);

            if (!unpackYuvToRgbMT(
                rawBuf.data(), rawBuf.data() + ySize, rawBuf.data() + ySize + uvSize,
                srcW, cw, srcW, srcH, rotDeg, mirrorX == JNI_TRUE,
                cropX, cropY, cropW, cropH, baseW, baseH, workers, cand
            ) || cand.w != baseW || cand.h != baseH) continue;

            const float ev = (f < int(evOffsets.size())) ? evOffsets[f] : 0.f;
            const float baseSigma = nightMode ? 22.0f : 14.0f;

            int gDx = 0, gDy = 0;
            estimateGlobalShift(ref, cand, 1.0f, gDx, gDy);

            float autoGain = 1.0f;
            if (std::fabs(ev) > 0.25f) {
                double sRef = 0.0, sCand = 0.0;
                int cnt = 0;
                const int stepM = std::max(4, std::min(baseW, baseH) / 64);
                for (int y = baseH / 4; y < (baseH * 3) / 4; y += stepM) {
                    const int cy = clampi(y + gDy, 0, baseH - 1);
                    for (int x = baseW / 4; x < (baseW * 3) / 4; x += stepM) {
                        const int cx = clampi(x + gDx, 0, baseW - 1);
                        const float ry = lumaOf(ref.rgb.data() + (size_t(y) * baseW + x) * 3);
                        const float cyv = lumaOf(cand.rgb.data() + (size_t(cy) * baseW + cx) * 3);
                        if (ry > 12.f && ry < 238.f && cyv > 12.f && cyv < 238.f) {
                            sRef += ry; sCand += cyv; cnt++;
                        }
                    }
                }
                if (cnt > 24 && sCand > 1.0) {
                    autoGain = clampf(float(sRef / sCand), 0.45f, 2.25f);
                }
                estimateGlobalShift(ref, cand, autoGain, gDx, gDy);
            }

            const bool isHighlightFrame = (ev < -0.25f && autoGain > 1.25f);
            const bool isShadowFrame = (ev > 0.25f && autoGain < 0.82f);

            int gridW = 1, gridH = 1;
            buildSubpixelFlowGridMT(ref, cand, autoGain, gDx, gDy, tileSz, workers, gridW, gridH, flowDx, flowDy);

            const float invTile = 1.0f / float(tileSz);
            parallelForRows(baseH, workers, [&](int y0, int y1) {
                for (int y = y0; y < y1; ++y) {
                    const float gfy = clampf((y + 0.5f) * invTile - 0.5f, 0.f, float(gridH - 1));
                    const int gy0 = int(gfy), gy1 = std::min(gridH - 1, gy0 + 1);
                    const float fwy = gfy - gy0;

                    for (int x = 0; x < baseW; ++x) {
                        const float gfx = clampf((x + 0.5f) * invTile - 0.5f, 0.f, float(gridW - 1));
                        const int gx0 = int(gfx), gx1 = std::min(gridW - 1, gx0 + 1);
                        const float fwx = gfx - gx0;

                        const size_t i00 = size_t(gy0) * gridW + gx0;
                        const size_t i10 = size_t(gy0) * gridW + gx1;
                        const size_t i01 = size_t(gy1) * gridW + gx0;
                        const size_t i11 = size_t(gy1) * gridW + gx1;
                        const float sdx = (flowDx[i00] + (flowDx[i10] - flowDx[i00]) * fwx) * (1.f - fwy) +
                                          (flowDx[i01] + (flowDx[i11] - flowDx[i01]) * fwx) * fwy;
                        const float sdy = (flowDy[i00] + (flowDy[i10] - flowDy[i00]) * fwx) * (1.f - fwy) +
                                          (flowDy[i01] + (flowDy[i11] - flowDy[i01]) * fwx) * fwy;

                        const float cxF = clampf(float(x) + sdx, 0.f, float(baseW - 1));
                        const float cyF = clampf(float(y) + sdy, 0.f, float(baseH - 1));
                        const int cx0 = int(cxF), cy0 = int(cyF);
                        const int cx1 = std::min(baseW - 1, cx0 + 1), cy1 = std::min(baseH - 1, cy0 + 1);
                        const float wx = cxF - cx0, wy = cyF - cy0;
                        const float w00 = (1.f - wx) * (1.f - wy), w10 = wx * (1.f - wy);
                        const float w01 = (1.f - wx) * wy, w11 = wx * wy;

                        const uint8_t* p00 = cand.rgb.data() + (size_t(cy0) * baseW + cx0) * 3;
                        const uint8_t* p10 = cand.rgb.data() + (size_t(cy0) * baseW + cx1) * 3;
                        const uint8_t* p01 = cand.rgb.data() + (size_t(cy1) * baseW + cx0) * 3;
                        const uint8_t* p11 = cand.rgb.data() + (size_t(cy1) * baseW + cx1) * 3;

                        const float cr = clampf((p00[0] * w00 + p10[0] * w10 + p01[0] * w01 + p11[0] * w11) * autoGain, 0.f, 255.f);
                        const float cg = clampf((p00[1] * w00 + p10[1] * w10 + p01[1] * w01 + p11[1] * w11) * autoGain, 0.f, 255.f);
                        const float cb = clampf((p00[2] * w00 + p10[2] * w10 + p01[2] * w01 + p11[2] * w11) * autoGain, 0.f, 255.f);

                        const size_t iRef = size_t(y) * baseW + x;
                        const float yr = lumaOf(ref.rgb.data() + iRef * 3);
                        const float yc = 0.299f * cr + 0.587f * cg + 0.114f * cb;

                        float expWeight = 1.0f;
                        if (isHighlightFrame) {
                            const float clipT = clampf((yr - 195.0f) / 55.0f, 0.f, 1.f);
                            expWeight = 0.18f + 2.5f * clipT;
                        } else if (isShadowFrame) {
                            const float darkT = clampf((70.0f - yr) / 60.0f, 0.f, 1.f);
                            expWeight = 0.22f + 2.2f * darkT;
                        }

                        const float diff = std::fabs(yc - yr);
                        const float sigma = baseSigma + (255.0f - yr) * 0.04f;
                        const float u = diff / sigma;
                        const int lutIdx = clampi(int(u * (511.0f / 4.0f) + 0.5f), 0, 511);
                        const float wTotal = expLut[lutIdx] * expWeight;

                        accR[iRef] += cr * wTotal;
                        accG[iRef] += cg * wTotal;
                        accB[iRef] += cb * wTotal;
                        accW[iRef] += wTotal;
                    }
                }
            });
        }

        parallelForRows(baseH, workers, [&](int y0, int y1) {
            for (int y = y0; y < y1; ++y) {
                const size_t rowOff = size_t(y) * baseW;
                for (int x = 0; x < baseW; ++x) {
                    const size_t i = rowOff + x;
                    const float inv = 1.0f / std::max(1.0f, accW[i]);
                    session->baseRgb[i * 3 + 0] = clampU8(accR[i] * inv);
                    session->baseRgb[i * 3 + 1] = clampU8(accG[i] * inv);
                    session->baseRgb[i * 3 + 2] = clampU8(accB[i] * inv);
                }
            }
        });
    }

    // Measure post-fusion scene brightness & noise telemetry
    double sumL = 0.0;
    int cnt = 0, darkCnt = 0, brightCnt = 0;
    const int step = std::max(2, std::min(baseW, baseH) / 140);
    for (int y = 0; y < baseH; y += step) {
        const uint8_t* row = session->baseRgb.data() + size_t(y) * baseW * 3;
        for (int x = 0; x < baseW; x += step) {
            const float yv = lumaOf(row + size_t(x) * 3) / 255.0f;
            sumL += yv;
            if (yv < 0.18f) darkCnt++;
            if (yv > 0.85f) brightCnt++;
            cnt++;
        }
    }
    const double dCnt = std::max(1, cnt);
    const float noise = estimateRgbNoiseSigma(session->baseRgb.data(), baseW, baseH);

    if (outDims4 && env->GetArrayLength(outDims4) >= 4) {
        jint d[4] = {baseW, baseH, outW, outH};
        env->SetIntArrayRegion(outDims4, 0, 4, d);
    }
    if (outStats4 && env->GetArrayLength(outStats4) >= 4) {
        jfloat st[4] = {float(sumL / dCnt), float(darkCnt / dCnt), float(brightCnt / dCnt), noise};
        env->SetFloatArrayRegion(outStats4, 0, 4, st);
    }

    return reinterpret_cast<jlong>(session);
}

// ─────────────── Stage 1 AI: FSRCNN_x2 Super-Resolution Tiling Buffers ───────────────

extern "C" JNIEXPORT jboolean JNICALL
Java_com_oclock_liquidglass_NativeGlass_prepareSrGrid(
    JNIEnv*, jclass, jlong sessionPtr, jint srInW, jint srInH
) {
    auto* s = reinterpret_cast<NeuralPhotonicSession*>(sessionPtr);
    if (!s || s->baseRgb.empty() || srInW < 32 || srInH < 32) return JNI_FALSE;

    s->srInW = srInW;
    s->srInH = srInH;
    s->srOutW = srInW * 2;
    s->srOutH = srInH * 2;
    s->hasSrOutput = false;

    const int padW = srInW + 16;
    const int padH = srInH + 16;
    s->srPadY.resize(size_t(padW) * padH);
    s->srOutY.assign(size_t(s->srOutW) * s->srOutH, 0.f);

    const int workers = getWorkerCount();
    const float sx = float(s->baseW) / float(srInW);
    const float sy = float(s->baseH) / float(srInH);
    const bool oneToOne = (srInW == s->baseW && srInH == s->baseH);

    parallelForRows(srInH, workers, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            float* dst = s->srPadY.data() + size_t(y + 8) * padW + 8;
            const float fy = oneToOne ? float(y) : ((y + 0.5f) * sy - 0.5f);
            for (int x = 0; x < srInW; ++x) {
                if (oneToOne) {
                    const uint8_t* p = s->baseRgb.data() + (size_t(y) * s->baseW + x) * 3;
                    dst[x] = (0.299f * p[0] + 0.587f * p[1] + 0.114f * p[2]) / 255.0f;
                } else {
                    float r, g, b;
                    sampleRgbBilinear01(s->baseRgb.data(), s->baseW, s->baseH, (x + 0.5f) * sx - 0.5f, fy, r, g, b);
                    dst[x] = 0.299f * r + 0.587f * g + 0.114f * b;
                }
            }
            // Mirror halo left & right 8px
            for (int k = 1; k <= 8; ++k) {
                dst[-k] = dst[std::min(srInW - 1, k)];
                dst[srInW - 1 + k] = dst[std::max(0, srInW - 1 - k)];
            }
        }
    });
    // Mirror halo top & bottom 8px rows
    for (int k = 1; k <= 8; ++k) {
        const int srcTop = std::min(srInH - 1, k) + 8;
        const int srcBot = std::max(0, srInH - 1 - k) + 8;
        std::memcpy(s->srPadY.data() + size_t(8 - k) * padW, s->srPadY.data() + size_t(srcTop) * padW, size_t(padW) * sizeof(float));
        std::memcpy(s->srPadY.data() + size_t(8 + srInH - 1 + k) * padW, s->srPadY.data() + size_t(srcBot) * padW, size_t(padW) * sizeof(float));
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_oclock_liquidglass_NativeGlass_copySrTileInput(
    JNIEnv* env, jclass, jlong sessionPtr, jint tileX, jint tileY, jobject outTile528FloatBuf
) {
    auto* s = reinterpret_cast<NeuralPhotonicSession*>(sessionPtr);
    if (!s || s->srPadY.empty() || !outTile528FloatBuf) return JNI_FALSE;
    auto* dst = static_cast<float*>(env->GetDirectBufferAddress(outTile528FloatBuf));
    if (!dst || env->GetDirectBufferCapacity(outTile528FloatBuf) < jlong(528 * 528 * 4)) return JNI_FALSE;

    const int padW = s->srInW + 16;
    const int padH = s->srInH + 16;
    for (int r = 0; r < 528; ++r) {
        const int py = tileY + r;
        const int sy = (py < padH) ? py : std::max(0, padH - 1 - (py - padH + 1));
        const float* srcRow = s->srPadY.data() + size_t(clampi(sy, 0, padH - 1)) * padW;
        float* dstRow = dst + size_t(r) * 528;
        if (tileX + 528 <= padW) {
            std::memcpy(dstRow, srcRow + tileX, 528 * sizeof(float));
        } else {
            for (int c = 0; c < 528; ++c) {
                const int px = tileX + c;
                const int sx = (px < padW) ? px : std::max(0, padW - 1 - (px - padW + 1));
                dstRow[c] = srcRow[clampi(sx, 0, padW - 1)];
            }
        }
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_oclock_liquidglass_NativeGlass_commitSrTileOutput(
    JNIEnv* env, jclass, jlong sessionPtr, jint tileX, jint tileY, jobject inTile1056FloatBuf
) {
    auto* s = reinterpret_cast<NeuralPhotonicSession*>(sessionPtr);
    if (!s || s->srOutY.empty() || !inTile1056FloatBuf) return JNI_FALSE;
    const auto* src = static_cast<const float*>(env->GetDirectBufferAddress(inTile1056FloatBuf));
    if (!src || env->GetDirectBufferCapacity(inTile1056FloatBuf) < jlong(1056 * 1056 * 4)) return JNI_FALSE;

    const int dstX0 = tileX * 2;
    const int dstY0 = tileY * 2;
    const int copyW = std::min(1024, s->srOutW - dstX0);
    const int copyH = std::min(1024, s->srOutH - dstY0);
    if (copyW <= 0 || copyH <= 0) return JNI_FALSE;

    for (int r = 0; r < copyH; ++r) {
        const float* srcRow = src + size_t(r + 16) * 1056 + 16;
        float* dstRow = s->srOutY.data() + size_t(dstY0 + r) * s->srOutW + dstX0;
        for (int c = 0; c < copyW; ++c) {
            dstRow[c] = clampf(srcRow[c], 0.f, 1.f);
        }
    }
    s->hasSrOutput = true;
    return JNI_TRUE;
}

// ─────────────── Stage 2 AI Sampling + Full-Res Zero-DCE++ Curves + 3D LUT Color ───────────────

extern "C" JNIEXPORT jboolean JNICALL
Java_com_oclock_liquidglass_NativeGlass_fillRgb256Sample(
    JNIEnv* env, jclass, jlong sessionPtr, jint fromStage, jobject out256FloatBuf, jfloatArray outStats4
) {
    auto* s = reinterpret_cast<NeuralPhotonicSession*>(sessionPtr);
    if (!s || !out256FloatBuf) return JNI_FALSE;
    auto* dst = static_cast<float*>(env->GetDirectBufferAddress(out256FloatBuf));
    if (!dst || env->GetDirectBufferCapacity(out256FloatBuf) < jlong(256 * 256 * 3 * 4)) return JNI_FALSE;

    const bool useStage2 = (fromStage >= 2 && !s->stage2Rgb.empty());
    const uint8_t* srcRgb = useStage2 ? s->stage2Rgb.data() : s->baseRgb.data();
    const int sw = useStage2 ? s->outW : s->baseW;
    const int sh = useStage2 ? s->outH : s->baseH;
    if (!srcRgb || sw <= 0 || sh <= 0) return JNI_FALSE;

    double sumY = 0.0, hi = 0.0, lo = 0.0;
    const float sx = float(sw) / 256.0f;
    const float sy = float(sh) / 256.0f;
    for (int y = 0; y < 256; ++y) {
        const float fy = (y + 0.5f) * sy - 0.5f;
        for (int x = 0; x < 256; ++x) {
            float r, g, b;
            sampleRgbBilinear01(srcRgb, sw, sh, (x + 0.5f) * sx - 0.5f, fy, r, g, b);
            const size_t idx = (size_t(y) * 256 + x) * 3;
            dst[idx + 0] = r;
            dst[idx + 1] = g;
            dst[idx + 2] = b;
            const float yv = 0.299f * r + 0.587f * g + 0.114f * b;
            sumY += yv;
            if (yv > 0.94f) hi += 1.0;
            if (yv < 0.06f) lo += 1.0;
        }
    }
    if (outStats4 && env->GetArrayLength(outStats4) >= 4) {
        jfloat st[4] = {float(sumY / 65536.0), float(hi / 65536.0), float(lo / 65536.0), s->postNoiseSigma};
        env->SetFloatArrayRegion(outStats4, 0, 4, st);
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_oclock_liquidglass_NativeGlass_applyStage2LightingAnd3dLut(
    JNIEnv* env, jclass,
    jlong sessionPtr,
    jobject dceCurves256FloatBuf, jfloat dceAlpha,
    jfloatArray fusedLut33Arr, jfloat lutBlend
) {
    auto* s = reinterpret_cast<NeuralPhotonicSession*>(sessionPtr);
    if (!s || s->baseRgb.empty()) return JNI_FALSE;

    const float* dceCurves = nullptr;
    if (dceCurves256FloatBuf && env->GetDirectBufferCapacity(dceCurves256FloatBuf) >= jlong(256 * 256 * 3 * 4)) {
        dceCurves = static_cast<const float*>(env->GetDirectBufferAddress(dceCurves256FloatBuf));
    }

    std::vector<float> lutStorage;
    const float* lutPtr = nullptr;
    if (fusedLut33Arr && env->GetArrayLength(fusedLut33Arr) >= 107811 && lutBlend > 0.005f) {
        lutStorage.resize(107811);
        env->GetFloatArrayRegion(fusedLut33Arr, 0, 107811, lutStorage.data());
        lutPtr = lutStorage.data();
    }

    const int outW = s->outW, outH = s->outH;
    const int baseW = s->baseW, baseH = s->baseH;
    s->stage2Rgb.resize(size_t(outW) * outH * 3);

    // Release SR padded buffer immediately once SR finishes
    std::vector<float>().swap(s->srPadY);

    const bool hasSr = s->hasSrOutput && !s->srOutY.empty();
    const bool srExact = hasSr && (s->srOutW == outW && s->srOutH == outH);
    const float srBlend = !hasSr ? 0.f : (srExact ? (baseW > s->srInW ? 0.78f : 1.0f) : 0.62f);

    const int workers = getWorkerCount();
    const float baseScaleX = float(baseW) / float(outW);
    const float baseScaleY = float(baseH) / float(outH);
    const float srScaleX = hasSr ? (float(s->srOutW) / float(outW)) : 1.0f;
    const float srScaleY = hasSr ? (float(s->srOutH) / float(outH)) : 1.0f;
    const float dceScaleX = 256.0f / float(outW);
    const float dceScaleY = 256.0f / float(outH);
    const float dAlpha = clampf(dceAlpha, 0.f, 1.15f);
    const float lBlend = clampf(lutBlend, 0.f, 1.0f);

    parallelForRows(outH, workers, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const float bfy = (y + 0.5f) * baseScaleY - 0.5f;
            const float sfy = (y + 0.5f) * srScaleY - 0.5f;
            const float dfy = clampf((y + 0.5f) * dceScaleY - 0.5f, 0.f, 255.0f);
            const int dy0 = int(dfy), dy1 = std::min(255, dy0 + 1);
            const float dwy = dfy - dy0;

            uint8_t* dstRow = s->stage2Rgb.data() + size_t(y) * outW * 3;
            for (int x = 0; x < outW; ++x) {
                float r, g, b;
                if (outW == baseW && outH == baseH) {
                    const uint8_t* p = s->baseRgb.data() + (size_t(y) * baseW + x) * 3;
                    r = p[0] / 255.0f;
                    g = p[1] / 255.0f;
                    b = p[2] / 255.0f;
                } else {
                    sampleRgbBilinear01(s->baseRgb.data(), baseW, baseH, (x + 0.5f) * baseScaleX - 0.5f, bfy, r, g, b);
                }

                // Stage 1: Inject FSRCNN_x2 Neural Super-Resolution luminance while preserving chroma
                if (hasSr) {
                    const float nativeY = 0.299f * r + 0.587f * g + 0.114f * b;
                    const float srY = srExact
                        ? s->srOutY[size_t(y) * outW + x]
                        : sampleFloatBilinear(s->srOutY.data(), s->srOutW, s->srOutH, (x + 0.5f) * srScaleX - 0.5f, sfy);
                    const float targetY = nativeY + (srY - nativeY) * srBlend;
                    const float deltaY = targetY - nativeY;
                    r = clampf(r + deltaY, 0.f, 1.f);
                    g = clampf(g + deltaY, 0.f, 1.f);
                    b = clampf(b + deltaY, 0.f, 1.f);
                }

                // Stage 2A: Zero-DCE++ 8-Iteration Spatial Illumination Curves
                if (dceCurves && dAlpha > 0.01f) {
                    const float dfx = clampf((x + 0.5f) * dceScaleX - 0.5f, 0.f, 255.0f);
                    const int dx0 = int(dfx), dx1 = std::min(255, dx0 + 1);
                    const float dwx = dfx - dx0;
                    const float w00 = (1.f - dwx) * (1.f - dwy), w10 = dwx * (1.f - dwy);
                    const float w01 = (1.f - dwx) * dwy, w11 = dwx * dwy;
                    const float* c00 = dceCurves + (size_t(dy0) * 256 + dx0) * 3;
                    const float* c10 = dceCurves + (size_t(dy0) * 256 + dx1) * 3;
                    const float* c01 = dceCurves + (size_t(dy1) * 256 + dx0) * 3;
                    const float* c11 = dceCurves + (size_t(dy1) * 256 + dx1) * 3;

                    const float rr = clampf(c00[0]*w00 + c10[0]*w10 + c01[0]*w01 + c11[0]*w11, -1.f, 1.f) * dAlpha;
                    const float rg = clampf(c00[1]*w00 + c10[1]*w10 + c01[1]*w01 + c11[1]*w11, -1.f, 1.f) * dAlpha;
                    const float rb = clampf(c00[2]*w00 + c10[2]*w10 + c01[2]*w01 + c11[2]*w11, -1.f, 1.f) * dAlpha;

                    for (int iter = 0; iter < 8; ++iter) {
                        r = r + rr * (r * r - r);
                        g = g + rg * (g * g - g);
                        b = b + rb * (b * b - b);
                    }
                    r = clampf(r, 0.f, 1.f);
                    g = clampf(g, 0.f, 1.f);
                    b = clampf(b, 0.f, 1.f);
                }

                // Stage 2B: Image-Adaptive-3DLUT Trilinear Color & Tone Grading
                if (lutPtr && lBlend > 0.005f) {
                    float lr = r, lg = g, lb = b;
                    apply3dLutTrilinear(lutPtr, lr, lg, lb);
                    r = r + (lr - r) * lBlend;
                    g = g + (lg - g) * lBlend;
                    b = b + (lb - b) * lBlend;
                }

                dstRow[x * 3 + 0] = clampU8(r * 255.0f);
                dstRow[x * 3 + 1] = clampU8(g * 255.0f);
                dstRow[x * 3 + 2] = clampU8(b * 255.0f);
            }
        }
    });

    // Free baseRgb & srOutY now that stage2Rgb is complete
    std::vector<uint8_t>().swap(s->baseRgb);
    std::vector<float>().swap(s->srOutY);

    computeStage2StatsAndCriticPlan(s);
    return JNI_TRUE;
}

// ─────────────── Stage 3 AI: Critic Inspection + Closed-Loop Refinement & Final Render ───────────────

extern "C" JNIEXPORT jboolean JNICALL
Java_com_oclock_liquidglass_NativeGlass_prepareCriticSample224(
    JNIEnv* env, jclass,
    jlong sessionPtr, jboolean applyRefinementCandidate, jobject out224FloatBuf
) {
    auto* s = reinterpret_cast<NeuralPhotonicSession*>(sessionPtr);
    if (!s || s->stage2Rgb.empty() || !out224FloatBuf) return JNI_FALSE;
    auto* dst = static_cast<float*>(env->GetDirectBufferAddress(out224FloatBuf));
    if (!dst || env->GetDirectBufferCapacity(out224FloatBuf) < jlong(224 * 224 * 3 * 4)) return JNI_FALSE;

    const bool doRefine = (applyRefinementCandidate == JNI_TRUE);
    if (doRefine && !s->criticPlan.needed) return JNI_FALSE;

    const int sw = s->outW, sh = s->outH;
    const float sx = float(sw) / 224.0f;
    const float sy = float(sh) / 224.0f;
    for (int y = 0; y < 224; ++y) {
        const float fy = (y + 0.5f) * sy - 0.5f;
        for (int x = 0; x < 224; ++x) {
            float r, g, b;
            sampleRgbBilinear01(s->stage2Rgb.data(), sw, sh, (x + 0.5f) * sx - 0.5f, fy, r, g, b);
            if (doRefine) applyCriticPixelTransform(s->criticPlan, r, g, b);
            const size_t idx = (size_t(y) * 224 + x) * 3;
            // NIMA MobileNet preprocessing: (rgb_u8 / 127.5) - 1.0 == rgb_01 * 2.0 - 1.0
            dst[idx + 0] = r * 2.0f - 1.0f;
            dst[idx + 1] = g * 2.0f - 1.0f;
            dst[idx + 2] = b * 2.0f - 1.0f;
        }
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_oclock_liquidglass_NativeGlass_finalizePhotonicOutput(
    JNIEnv* env, jclass,
    jlong sessionPtr,
    jboolean applyCriticRefinement,
    jobject subjectMaskBmp,
    jint mode,
    jint style,
    jfloat bokehStrength
) {
    auto* s = reinterpret_cast<NeuralPhotonicSession*>(sessionPtr);
    if (!s) return nullptr;

    // Fallback gracefully if Stage 2 wasn't called (e.g., AI off -> render baseRgb directly!)
    const bool useBaseDirectly = s->stage2Rgb.empty();
    const int w = useBaseDirectly ? s->baseW : s->outW;
    const int h = useBaseDirectly ? s->baseH : s->outH;
    const uint8_t* srcRgb = useBaseDirectly ? s->baseRgb.data() : s->stage2Rgb.data();
    if (!srcRgb || w <= 0 || h <= 0) {
        delete s;
        return nullptr;
    }

    const size_t nPix = size_t(w) * h;
    const int workers = getWorkerCount();
    const bool doRefine = (!useBaseDirectly && applyCriticRefinement == JNI_TRUE && s->criticPlan.needed);

    // Optional ML Kit Subject Mask upsampling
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
                parallelForRows(h, workers, [&](int y0, int y1) {
                    for (int y = y0; y < y1; ++y) {
                        const float fy = (y + 0.5f) * float(mh) / float(h) - 0.5f;
                        const int my0 = clampi(int(std::floor(fy)), 0, mh - 1);
                        const int my1 = std::min(mh - 1, my0 + 1);
                        const float wy = clampf(fy - my0, 0.f, 1.f);
                        for (int x = 0; x < w; ++x) {
                            const float fx = (x + 0.5f) * float(mw) / float(w) - 0.5f;
                            const int mx0 = clampi(int(std::floor(fx)), 0, mw - 1);
                            const int mx1 = std::min(mw - 1, mx0 + 1);
                            const float wx = clampf(fx - mx0, 0.f, 1.f);
                            const float a00 = mb[size_t(my0) * mInfo.stride + size_t(mx0) * 4 + 3] / 255.f;
                            const float a10 = mb[size_t(my0) * mInfo.stride + size_t(mx1) * 4 + 3] / 255.f;
                            const float a01 = mb[size_t(my1) * mInfo.stride + size_t(mx0) * 4 + 3] / 255.f;
                            const float a11 = mb[size_t(my1) * mInfo.stride + size_t(mx1) * 4 + 3] / 255.f;
                            const float a0 = a00 + (a10 - a00) * wx;
                            const float a1 = a01 + (a11 - a01) * wx;
                            subjAlpha[size_t(y) * w + x] = a0 + (a1 - a0) * wy;
                        }
                    }
                });
                AndroidBitmap_unlockPixels(env, subjectMaskBmp);
                hasSubjectMask = true;
            }
        }
    }

    jclass bmpCls = env->FindClass("android/graphics/Bitmap");
    jclass cfgCls = env->FindClass("android/graphics/Bitmap$Config");
    jfieldID argbField = env->GetStaticFieldID(cfgCls, "ARGB_8888", "Landroid/graphics/Bitmap$Config;");
    jobject argbCfg = env->GetStaticObjectField(cfgCls, argbField);
    jmethodID createMid = env->GetStaticMethodID(
        bmpCls, "createBitmap", "(IILandroid/graphics/Bitmap$Config;)Landroid/graphics/Bitmap;"
    );
    jobject outBmp = env->CallStaticObjectMethod(bmpCls, createMid, w, h, argbCfg);
    if (env->ExceptionCheck() || !outBmp) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        delete s;
        return nullptr;
    }

    AndroidBitmapInfo outInfo{};
    if (AndroidBitmap_getInfo(env, outBmp, &outInfo) != ANDROID_BITMAP_RESULT_SUCCESS) {
        delete s;
        return nullptr;
    }
    void* outPtr = nullptr;
    if (AndroidBitmap_lockPixels(env, outBmp, &outPtr) != ANDROID_BITMAP_RESULT_SUCCESS) {
        delete s;
        return nullptr;
    }

    const bool doBokeh = (mode == 1 && hasSubjectMask && bokehStrength > 0.05f);
    std::vector<float> bokR, bokG, bokB;
    if (doBokeh) {
        bokR.resize(nPix);
        bokG.resize(nPix);
        bokB.resize(nPix);
    }

    const CriticPlan plan = s->criticPlan;
    const bool doFlatSmooth = (doRefine && plan.flatSmoothAmt > 0.05f);

    parallelForRows(h, workers, [&](int y0, int y1) {
        constexpr float inv255 = 1.0f / 255.0f;
        for (int y = y0; y < y1; ++y) {
            const int ym = std::max(0, y - 1), yp = std::min(h - 1, y + 1);
            const uint8_t* rowU = srcRgb + size_t(ym) * w * 3;
            const uint8_t* rowC = srcRgb + size_t(y) * w * 3;
            const uint8_t* rowD = srcRgb + size_t(yp) * w * 3;
            uint8_t* dstRow = static_cast<uint8_t*>(outPtr) + size_t(y) * outInfo.stride;

            for (int x = 0; x < w; ++x) {
                float r = rowC[x * 3 + 0] * inv255;
                float g = rowC[x * 3 + 1] * inv255;
                float b = rowC[x * 3 + 2] * inv255;

                // Critic flat-area residual noise smoothing (never touches edges!)
                if (doFlatSmooth) {
                    const int xm = std::max(0, x - 1), xp = std::min(w - 1, x + 1);
                    const float yl = 0.299f * rowC[xm * 3] + 0.587f * rowC[xm * 3 + 1] + 0.114f * rowC[xm * 3 + 2];
                    const float yr = 0.299f * rowC[xp * 3] + 0.587f * rowC[xp * 3 + 1] + 0.114f * rowC[xp * 3 + 2];
                    const float yu = 0.299f * rowU[x * 3] + 0.587f * rowU[x * 3 + 1] + 0.114f * rowU[x * 3 + 2];
                    const float yd = 0.299f * rowD[x * 3] + 0.587f * rowD[x * 3 + 1] + 0.114f * rowD[x * 3 + 2];
                    const float grad = std::fabs(yr - yl) + std::fabs(yd - yu);
                    if (grad < plan.noiseGateThresh) {
                        const float blend = plan.flatSmoothAmt * (1.0f - grad / plan.noiseGateThresh);
                        const float sr = (rowC[xm * 3 + 0] + rowC[xp * 3 + 0] + rowU[x * 3 + 0] + rowD[x * 3 + 0] + rowC[x * 3 + 0]) * (0.2f * inv255);
                        const float sg = (rowC[xm * 3 + 1] + rowC[xp * 3 + 1] + rowU[x * 3 + 1] + rowD[x * 3 + 1] + rowC[x * 3 + 1]) * (0.2f * inv255);
                        const float sb = (rowC[xm * 3 + 2] + rowC[xp * 3 + 2] + rowU[x * 3 + 2] + rowD[x * 3 + 2] + rowC[x * 3 + 2]) * (0.2f * inv255);
                        r = r + (sr - r) * blend;
                        g = g + (sg - g) * blend;
                        b = b + (sb - b) * blend;
                    }
                }

                if (doRefine) {
                    applyCriticPixelTransform(plan, r, g, b);
                }

                // User Photographic Style finishing
                if (style == 1) { // RICH_CONTRAST
                    auto rich = [](float v) -> float {
                        const float sc = v * v * (3.0f - 2.0f * v);
                        return clampf(v + (sc - v) * 0.20f, 0.f, 1.f);
                    };
                    r = rich(r); g = rich(g); b = rich(b);
                } else if (style == 2) { // VIBRANT
                    const float lum = 0.299f * r + 0.587f * g + 0.114f * b;
                    r = clampf(lum + (r - lum) * 1.18f, 0.f, 1.f);
                    g = clampf(lum + (g - lum) * 1.18f, 0.f, 1.f);
                    b = clampf(lum + (b - lum) * 1.18f, 0.f, 1.f);
                } else if (style == 3) { // WARM
                    r = clampf(r * 1.055f, 0.f, 1.f);
                    g = clampf(g * 1.015f, 0.f, 1.f);
                    b = clampf(b * 0.925f, 0.f, 1.f);
                } else if (style == 4) { // COOL
                    r = clampf(r * 0.945f, 0.f, 1.f);
                    g = clampf(g * 0.995f, 0.f, 1.f);
                    b = clampf(b * 1.065f, 0.f, 1.f);
                } else if (style == 5) { // MONO
                    const float m = clampf(0.34f * r + 0.56f * g + 0.10f * b, 0.f, 1.f);
                    const float mc = m * m * (3.0f - 2.0f * m);
                    const float mOut = m + (mc - m) * 0.22f;
                    r = mOut; g = mOut; b = mOut;
                }

                if (doBokeh) {
                    const size_t idx = size_t(y) * w + x;
                    bokR[idx] = r * 255.0f;
                    bokG[idx] = g * 255.0f;
                    bokB[idx] = b * 255.0f;
                } else {
                    dstRow[x * 4 + 0] = clampU8(r * 255.0f);
                    dstRow[x * 4 + 1] = clampU8(g * 255.0f);
                    dstRow[x * 4 + 2] = clampU8(b * 255.0f);
                    dstRow[x * 4 + 3] = 255;
                }
            }
        }
    });

    // Release stage2Rgb/baseRgb before Portrait bokeh scratch allocation
    std::vector<uint8_t>().swap(s->stage2Rgb);
    std::vector<uint8_t>().swap(s->baseRgb);

    if (doBokeh) {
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
        applyBokehChannel(bokR);
        applyBokehChannel(bokG);
        applyBokehChannel(bokB);
        auto* dst = static_cast<uint8_t*>(outPtr);
        for (int y = 0; y < h; ++y) {
            uint8_t* row = dst + size_t(y) * outInfo.stride;
            for (int x = 0; x < w; ++x) {
                const size_t idx = size_t(y) * w + x;
                row[x * 4 + 0] = clampU8(bokR[idx]);
                row[x * 4 + 1] = clampU8(bokG[idx]);
                row[x * 4 + 2] = clampU8(bokB[idx]);
                row[x * 4 + 3] = 255;
            }
        }
    }

    AndroidBitmap_unlockPixels(env, outBmp);
    delete s;
    return outBmp;
}

extern "C" JNIEXPORT void JNICALL
Java_com_oclock_liquidglass_NativeGlass_releasePhotonicSession(JNIEnv*, jclass, jlong sessionPtr) {
    auto* s = reinterpret_cast<NeuralPhotonicSession*>(sessionPtr);
    delete s;
}
