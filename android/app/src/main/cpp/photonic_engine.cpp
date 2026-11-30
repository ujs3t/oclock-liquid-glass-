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

inline float samplePlaneBilinear(const uint8_t* plane, int stride, int pixStride, int w, int h, float fx, float fy) {
    const float cx = clampf(fx, 0.f, float(w - 1));
    const float cy = clampf(fy, 0.f, float(h - 1));
    const int x0 = int(cx);
    const int y0 = int(cy);
    const int x1 = std::min(w - 1, x0 + 1);
    const int y1 = std::min(h - 1, y0 + 1);
    const float wx = cx - x0;
    const float wy = cy - y0;

    const float p00 = float(plane[size_t(y0) * stride + size_t(x0) * pixStride]);
    const float p10 = float(plane[size_t(y0) * stride + size_t(x1) * pixStride]);
    const float p01 = float(plane[size_t(y1) * stride + size_t(x0) * pixStride]);
    const float p11 = float(plane[size_t(y1) * stride + size_t(x1) * pixStride]);
    const float r0 = p00 + (p10 - p00) * wx;
    const float r1 = p01 + (p11 - p01) * wx;
    return r0 + (r1 - r0) * wy;
}

inline float cubicWeight(float x) {
    // Catmull-Rom spline (a = -0.5) for crisp edge-preserving Y interpolation
    const float ax = std::fabs(x);
    if (ax <= 1.0f) return (1.5f * ax - 2.5f) * ax * ax + 1.0f;
    if (ax < 2.0f) return ((-0.5f * ax + 2.5f) * ax - 4.0f) * ax + 2.0f;
    return 0.f;
}

inline float sampleYCatmullRom(const uint8_t* yPlane, int stride, int w, int h, float fx, float fy) {
    const float cx = clampf(fx, 0.f, float(w - 1));
    const float cy = clampf(fy, 0.f, float(h - 1));
    const int ix = int(std::floor(cx));
    const int iy = int(std::floor(cy));
    const float dx = cx - ix;
    const float dy = cy - iy;

    // Fast path for exact 1:1 sensor pixel alignment
    if (dx < 1e-3f && dy < 1e-3f) {
        return float(yPlane[size_t(iy) * stride + ix]);
    }

    const float wx[4] = {cubicWeight(dx + 1.f), cubicWeight(dx), cubicWeight(dx - 1.f), cubicWeight(dx - 2.f)};
    float val = 0.f;
    float pMin = 255.f, pMax = 0.f;
    for (int j = -1; j <= 2; ++j) {
        const int yy = clampi(iy + j, 0, h - 1);
        const uint8_t* row = yPlane + size_t(yy) * stride;
        const float wyj = cubicWeight(dy - float(j));
        float rowSum = 0.f;
        for (int i = -1; i <= 2; ++i) {
            const float s = float(row[clampi(ix + i, 0, w - 1)]);
            if (j >= 0 && j <= 1 && i >= 0 && i <= 1) {
                pMin = std::min(pMin, s);
                pMax = std::max(pMax, s);
            }
            rowSum += s * wx[i + 1];
        }
        val += rowSum * wyj;
    }
    // Clamp Catmull-Rom overshoot strictly near local 2x2 range to eliminate ringing halos
    return clampf(val, pMin - 4.0f, pMax + 4.0f);
}

// Compute output dimensions matching target aspect ratio + optional Super-Res target for 8MP sensors
void resolveOutputDims(
    int srcW, int srcH, int rotDeg, float targetAspect,
    int maxOutDim, bool enableSuperRes,
    int& cropX, int& cropY, int& cropW, int& cropH, int& outW, int& outH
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

    const int longCrop = std::max(cropW, cropH);
    float scale = 1.0f;
    if (enableSuperRes && longCrop > 600 && longCrop < 3650) {
        // Smart 8MP -> ~13-14MP Super-Res grid (capped at 1.45x / 4032px for natural crispness)
        const float targetSr = float(std::min(maxOutDim > 0 ? maxOutDim : 4032, 4032));
        scale = clampf(targetSr / float(longCrop), 1.0f, 1.45f);
    } else if (maxOutDim > 0 && longCrop > maxOutDim) {
        scale = float(maxOutDim) / float(longCrop);
    }

    outW = std::max(16, int(std::round(cropW * scale)) & ~1);
    outH = std::max(16, int(std::round(cropH * scale)) & ~1);
}

// Unpack YUV_420_888 with Catmull-Rom Y + Bilinear Chroma U/V + rotation/mirror/crop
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
    int cropX, int cropY, int cropW, int cropH,
    int outW, int outH,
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
    const bool useCubicY = (std::fabs(scaleX - 1.0f) > 0.02f || std::fabs(scaleY - 1.0f) > 0.02f);

    for (int dy = 0; dy < outH; ++dy) {
        const float ryf = clampf(float(cropY) + (dy + 0.5f) * scaleY - 0.5f, 0.f, float(rotH - 1));
        uint8_t* dstRow = out.rgb.data() + size_t(dy) * outW * 3;
        for (int dx = 0; dx < outW; ++dx) {
            float rxf = clampf(float(cropX) + (dx + 0.5f) * scaleX - 0.5f, 0.f, float(rotW - 1));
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

            const float Y = useCubicY
                ? sampleYCatmullRom(yPlane, yStride, srcW, srcH, sxf, syf)
                : float(yPlane[size_t(int(syf + 0.5f)) * yStride + int(sxf + 0.5f)]);

            // Bilinear chroma interpolation removes 4:2:0 color jaggedness along edges!
            const float ufx = sxf * 0.5f - 0.25f;
            const float ufy = syf * 0.5f - 0.25f;
            const float U = samplePlaneBilinear(uPlane, uvStride, uvPixStride, cw, ch, ufx, ufy) - 128.0f;
            const float V = samplePlaneBilinear(vPlane, uvStride, uvPixStride, cw, ch, ufx, ufy) - 128.0f;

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

// Fast 3x3 patch median global translation alignment (search +/- 16px)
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

// Tile-based local alignment with sub-pixel (0.5px) refinement (Apple Deep Fusion / Super-Res alignment)
void buildSubpixelFlowGrid(
    const RgbFrame& ref, const RgbFrame& cand, float gain,
    int gDx, int gDy, int tileSz, int& gridW, int& gridH,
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

    for (int ty = 0; ty < gridH; ++ty) {
        const int y0 = ty * tileSz + 4;
        const int y1 = std::min(h - 4, (ty + 1) * tileSz - 4);
        if (y1 <= y0) continue;
        for (int tx = 0; tx < gridW; ++tx) {
            const int x0 = tx * tileSz + 4;
            const int x1 = std::min(w - 4, (tx + 1) * tileSz - 4);
            if (x1 <= x0) continue;

            int bestIx = gDx, bestIy = gDy;
            double bestErr = evalTileSad(x0, y0, x1, y1, float(gDx), float(gDy));
            // Local +/- 2px integer search around global alignment
            for (int dy = -2; dy <= 2; ++dy) {
                for (int dx = -2; dx <= 2; ++dx) {
                    if (dx == 0 && dy == 0) continue;
                    const double e = evalTileSad(x0, y0, x1, y1, float(gDx + dx), float(gDy + dy));
                    if (e < bestErr * 0.985) { // Slight bias toward global shift suppresses false match on flat sky
                        bestErr = e;
                        bestIx = gDx + dx;
                        bestIy = gDy + dy;
                    }
                }
            }
            // Sub-pixel 0.5px refinement around bestIx, bestIy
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

// Estimate sensor noise sigma from flat-patch 2nd-order Laplacian (robust percentile estimator)
float estimateLumaNoiseSigma(const float* Y, int w, int h) {
    if (w < 64 || h < 64) return 3.0f;
    std::vector<float> samples;
    samples.reserve(4096);
    const int step = std::max(4, std::min(w, h) / 64);
    for (int y = 8; y < h - 8; y += step) {
        const float* rU = Y + size_t(y - 1) * w;
        const float* rC = Y + size_t(y) * w;
        const float* rD = Y + size_t(y + 1) * w;
        for (int x = 8; x < w - 8; x += step) {
            const float yc = rC[x];
            if (yc < 14.f || yc > 240.f) continue;
            const float lap = std::fabs(4.0f * yc - (rC[x - 1] + rC[x + 1] + rU[x] + rD[x]));
            samples.push_back(lap * 0.28f);
        }
    }
    if (samples.size() < 32) return 3.2f;
    const size_t pIdx = (samples.size() * 32) / 100; // 32nd percentile cleanly isolates flat noise floor from edges
    std::nth_element(samples.begin(), samples.begin() + pIdx, samples.end());
    return clampf(samples[pIdx], 1.6f, 16.0f);
}

// Fast 1D separable edge-aware bilateral pass for chroma (eliminates color speckles without smearing edges!)
void edgeAwareChromaDenoise(const float* Y, std::vector<float>& C, std::vector<float>& scratch, int w, int h, int r) {
    const size_t n = size_t(w) * h;
    if (scratch.size() < n) scratch.resize(n);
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

// Separable edge-preserving bilateral luma denoiser driven by measured sensor noise floor
void edgeGuidedLumaDenoise(std::vector<float>& Y, std::vector<float>& scratch, int w, int h, float sigmaRange, int r) {
    const size_t n = size_t(w) * h;
    if (scratch.size() < n) scratch.resize(n);
    const float thresh = std::max(2.5f, sigmaRange * 2.5f);
    const float invThresh = 1.0f / thresh;
    // Horizontal
    for (int y = 0; y < h; ++y) {
        const size_t rowOff = size_t(y) * w;
        for (int x = 0; x < w; ++x) {
            const float yc = Y[rowOff + x];
            float sum = yc, wSum = 1.0f;
            const int x0 = std::max(0, x - r), x1 = std::min(w - 1, x + r);
            for (int nx = x0; nx <= x1; ++nx) {
                if (nx == x) continue;
                const float yn = Y[rowOff + nx];
                const float d = std::fabs(yn - yc);
                if (d < thresh) {
                    const float u = d * invThresh;
                    const float t = 1.0f - u * u;
                    const float wt = (t * t) * (1.0f - 0.14f * std::abs(nx - x));
                    sum += yn * wt;
                    wSum += wt;
                }
            }
            scratch[rowOff + x] = sum / wSum;
        }
    }
    // Vertical
    for (int y = 0; y < h; ++y) {
        const int y0 = std::max(0, y - r), y1 = std::min(h - 1, y + r);
        for (int x = 0; x < w; ++x) {
            const float yc = scratch[size_t(y) * w + x];
            float sum = yc, wSum = 1.0f;
            for (int ny = y0; ny <= y1; ++ny) {
                if (ny == y) continue;
                const float yn = scratch[size_t(ny) * w + x];
                const float d = std::fabs(yn - yc);
                if (d < thresh) {
                    const float u = d * invThresh;
                    const float t = 1.0f - u * u;
                    const float wt = (t * t) * (1.0f - 0.14f * std::abs(ny - y));
                    sum += yn * wt;
                    wSum += wt;
                }
            }
            Y[size_t(y) * w + x] = sum / wSum;
        }
    }
}

// 2-pass halo-clamped optical lens deconvolution (restores fine lens crispness cleanly with zero ringing)
void opticalDeconvolveLuma(std::vector<float>& Y, std::vector<float>& tmp, int w, int h, float strength, float noiseFloor) {
    const size_t n = size_t(w) * h;
    if (tmp.size() < n || strength <= 0.05f) return;
    const float gateMin = noiseFloor * 1.65f;
    for (int pass = 0; pass < 2; ++pass) {
        std::memcpy(tmp.data(), Y.data(), n * sizeof(float));
        const float gain = (pass == 0 ? 0.34f : 0.20f) * strength;
        for (int y = 1; y < h - 1; ++y) {
            const float* rU = tmp.data() + size_t(y - 1) * w;
            const float* rC = tmp.data() + size_t(y) * w;
            const float* rD = tmp.data() + size_t(y + 1) * w;
            float* outRow = Y.data() + size_t(y) * w;
            for (int x = 1; x < w - 1; ++x) {
                const float yc = rC[x];
                const float yL = rC[x - 1], yR = rC[x + 1];
                const float yU = rU[x], yD = rD[x];
                const float grad = std::fabs(yR - yL) + std::fabs(yD - yU);
                if (grad < gateMin) continue;

                // Smooth 3x3 Gaussian-like PSF kernel estimate (0.25 center + 0.125 cardinal + 0.0625 diag)
                const float blur3 = yc * 0.25f + (yL + yR + yU + yD) * 0.125f +
                    (rU[x - 1] + rU[x + 1] + rD[x - 1] + rD[x + 1]) * 0.0625f;
                const float diff = yc - blur3;
                const float gate = clampf((grad - gateMin) / std::max(4.f, gateMin), 0.f, 1.f);
                const float cand = yc + diff * gain * gate;
                const float minN = std::min({yc, yL, yR, yU, yD});
                const float maxN = std::max({yc, yL, yR, yU, yD});
                outRow[x] = clampf(cand, minN - 1.5f, maxN + 1.5f);
            }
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
    const float strength = clampf(aiStrength, 0.f, 1.3f);
    const bool enableSuperRes = (strength >= 0.45f);

    int cropX = 0, cropY = 0, cropW = 0, cropH = 0, w = 0, h = 0;
    resolveOutputDims(srcW, srcH, rotDeg, targetAspect, maxOutDim, enableSuperRes, cropX, cropY, cropW, cropH, w, h);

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

    // Unpack reference frame onto target Super-Res / native grid with Catmull-Rom Y + Bilinear UV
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
            srcW, cw, 1, srcW, srcH, rotDeg, mirrorX == JNI_TRUE,
            cropX, cropY, cropW, cropH, w, h, ref
        )) return nullptr;
    }

    const size_t nPix = size_t(w) * h;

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

    // 2. Streaming Tile-Aligned Sub-Pixel Multi-Frame Fusion (Apple Deep Fusion / Super-Res Burst)
    std::vector<float> hdrR(nPix), hdrG(nPix), hdrB(nPix), hdrW(nPix, 1.0f);
    for (size_t i = 0; i < nPix; ++i) {
        hdrR[i] = float(ref.rgb[i * 3 + 0]);
        hdrG[i] = float(ref.rgb[i * 3 + 1]);
        hdrB[i] = float(ref.rgb[i * 3 + 2]);
    }

    const bool nightMode = (mode == 2);
    const int tileSz = clampi(std::min(w, h) / 22, 96, 160);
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

        if (!unpackYuvToRgb(
            rawBuf.data(), rawBuf.data() + ySize, rawBuf.data() + ySize + uvSize,
            srcW, cw, 1, srcW, srcH, rotDeg, mirrorX == JNI_TRUE,
            cropX, cropY, cropW, cropH, w, h, cand
        ) || cand.w != w || cand.h != h) continue;

        const float ev = (f < int(evOffsets.size())) ? evOffsets[f] : 0.f;
        const float baseSigma = nightMode ? 22.0f : 14.0f;

        // First rough global shift so autoGain measures overlapping patches accurately
        int gDx = 0, gDy = 0;
        estimateGlobalShift(ref, cand, 1.0f, gDx, gDy);

        float autoGain = 1.0f;
        if (std::fabs(ev) > 0.25f) {
            double sRef = 0.0, sCand = 0.0;
            int cnt = 0;
            const int stepM = std::max(4, std::min(w, h) / 64);
            for (int y = h / 4; y < (h * 3) / 4; y += stepM) {
                const int cy = clampi(y + gDy, 0, h - 1);
                for (int x = w / 4; x < (w * 3) / 4; x += stepM) {
                    const int cx = clampi(x + gDx, 0, w - 1);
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
            estimateGlobalShift(ref, cand, autoGain, gDx, gDy);
        }

        const bool isHighlightFrame = (ev < -0.25f && autoGain > 1.25f);
        const bool isShadowFrame = (ev > 0.25f && autoGain < 0.82f);

        int gridW = 1, gridH = 1;
        buildSubpixelFlowGrid(ref, cand, autoGain, gDx, gDy, tileSz, gridW, gridH, flowDx, flowDy);

        const float invTile = 1.0f / float(tileSz);
        for (int y = 0; y < h; ++y) {
            const float gfy = clampf((y + 0.5f) * invTile - 0.5f, 0.f, float(gridH - 1));
            const int gy0 = int(gfy), gy1 = std::min(gridH - 1, gy0 + 1);
            const float fwy = gfy - gy0;

            for (int x = 0; x < w; ++x) {
                const float gfx = clampf((x + 0.5f) * invTile - 0.5f, 0.f, float(gridW - 1));
                const int gx0 = int(gfx), gx1 = std::min(gridW - 1, gx0 + 1);
                const float fwx = gfx - gx0;

                // Smooth bilinear flow field across tiles -> zero tile seam artifacts!
                const size_t i00 = size_t(gy0) * gridW + gx0;
                const size_t i10 = size_t(gy0) * gridW + gx1;
                const size_t i01 = size_t(gy1) * gridW + gx0;
                const size_t i11 = size_t(gy1) * gridW + gx1;
                const float sdx = (flowDx[i00] + (flowDx[i10] - flowDx[i00]) * fwx) * (1.f - fwy) +
                                  (flowDx[i01] + (flowDx[i11] - flowDx[i01]) * fwx) * fwy;
                const float sdy = (flowDy[i00] + (flowDy[i10] - flowDy[i00]) * fwx) * (1.f - fwy) +
                                  (flowDy[i01] + (flowDy[i11] - flowDy[i01]) * fwx) * fwy;

                // Bilinear sub-pixel sample from aligned candidate frame
                const float cxF = clampf(float(x) + sdx, 0.f, float(w - 1));
                const float cyF = clampf(float(y) + sdy, 0.f, float(h - 1));
                const int cx0 = int(cxF), cy0 = int(cyF);
                const int cx1 = std::min(w - 1, cx0 + 1), cy1 = std::min(h - 1, cy0 + 1);
                const float wx = cxF - cx0, wy = cyF - cy0;
                const float w00 = (1.f - wx) * (1.f - wy), w10 = wx * (1.f - wy);
                const float w01 = (1.f - wx) * wy, w11 = wx * wy;

                const uint8_t* p00 = cand.rgb.data() + (size_t(cy0) * w + cx0) * 3;
                const uint8_t* p10 = cand.rgb.data() + (size_t(cy0) * w + cx1) * 3;
                const uint8_t* p01 = cand.rgb.data() + (size_t(cy1) * w + cx0) * 3;
                const uint8_t* p11 = cand.rgb.data() + (size_t(cy1) * w + cx1) * 3;

                const float cr = p00[0] * w00 + p10[0] * w10 + p01[0] * w01 + p11[0] * w11;
                const float cg = p00[1] * w00 + p10[1] * w10 + p01[1] * w01 + p11[1] * w11;
                const float cb = p00[2] * w00 + p10[2] * w10 + p01[2] * w01 + p11[2] * w11;

                const size_t iRef = size_t(y) * w + x;
                const float rr = ref.rgb[iRef * 3 + 0], rg = ref.rgb[iRef * 3 + 1], rb = ref.rgb[iRef * 3 + 2];
                const float yr = 0.299f * rr + 0.587f * rg + 0.114f * rb;
                const float yc = 0.299f * cr + 0.587f * cg + 0.114f * cb;

                float expWeight = 1.0f;
                if (isHighlightFrame) {
                    const float clipT = clampf((yr - 195.0f) / 55.0f, 0.f, 1.f);
                    expWeight = 0.18f + 2.5f * clipT;
                } else if (isShadowFrame) {
                    const float darkT = clampf((70.0f - yr) / 60.0f, 0.f, 1.f);
                    expWeight = 0.22f + 2.2f * darkT;
                }

                const float corrCr = clampf(cr * autoGain, 0.f, 255.f);
                const float corrCg = clampf(cg * autoGain, 0.f, 255.f);
                const float corrCb = clampf(cb * autoGain, 0.f, 255.f);
                const float corrYc = clampf(yc * autoGain, 0.f, 255.f);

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
    // Release raw, reference, flow & candidate buffers immediately!
    std::vector<uint8_t>().swap(rawBuf);
    std::vector<uint8_t>().swap(ref.rgb);
    std::vector<uint8_t>().swap(cand.rgb);
    std::vector<float>().swap(flowDx);
    std::vector<float>().swap(flowDy);

    // Normalize fused RGB in-place into Y (hdrR), Cb (hdrG), Cr (hdrB) — saves ~140MB RAM at 12MP!
    double sumLuma = 0.0, sumR = 0.0, sumG = 0.0, sumB = 0.0;
    int darkCount = 0, brightCount = 0;
    for (size_t i = 0; i < nPix; ++i) {
        const float inv = 1.0f / std::max(1.0f, hdrW[i]);
        const float r = clampf(hdrR[i] * inv, 0.f, 255.f);
        const float g = clampf(hdrG[i] * inv, 0.f, 255.f);
        const float b = clampf(hdrB[i] * inv, 0.f, 255.f);

        const float yv = 0.299f * r + 0.587f * g + 0.114f * b;
        hdrR[i] = yv;
        hdrG[i] = -0.168736f * r - 0.331264f * g + 0.5f * b;
        hdrB[i] = 0.5f * r - 0.418688f * g - 0.081312f * b;

        sumLuma += yv;
        sumR += r; sumG += g; sumB += b;
        if (yv < 45.f) darkCount++;
        if (yv > 215.f) brightCount++;
    }
    std::vector<float>().swap(hdrW);

    // Alias readable names to in-place Y, Cb, Cr + allocate lightweight cleanY + scratch
    std::vector<float>& Y = hdrR;
    std::vector<float>& Cb = hdrG;
    std::vector<float>& Cr = hdrB;

    const float meanLuma = float(sumLuma / std::max<size_t>(1, nPix));
    const float darkFrac = float(darkCount) / float(std::max<size_t>(1, nPix));
    const float brightFrac = float(brightCount) / float(std::max<size_t>(1, nPix));

    // Measure post-fusion sensor noise floor automatically
    const float noiseSigma = estimateLumaNoiseSigma(Y.data(), w, h);

    // 3. Adaptive Edge-Preserving Chroma & Luma Denoise (clean silky surfaces, razor-sharp edges!)
    std::vector<float> scratch(nPix);
    if (strength > 0.05f) {
        const int crRadius = (nightMode || meanLuma < 85.f) ? 4 : 3;
        edgeAwareChromaDenoise(Y.data(), Cb, scratch, w, h, crRadius);
        edgeAwareChromaDenoise(Y.data(), Cr, scratch, w, h, crRadius);

        const float lumaSig = clampf(noiseSigma * (nightMode ? 2.5f : 2.15f) * strength, 2.2f, 24.0f);
        const int lumaRad = (nightMode || noiseSigma > 6.0f) ? 2 : 1;
        edgeGuidedLumaDenoise(Y, scratch, w, h, lumaSig, lumaRad);
    }

    // Re-measure residual noise after denoising for strict Deep Fusion Soft-Threshold Coring
    const float residNoise = estimateLumaNoiseSigma(Y.data(), w, h);

    // 4. Halo-Clamped Optical Lens Deconvolution (restores 8MP/12MP optical lens clarity cleanly)
    if (strength > 0.15f) {
        opticalDeconvolveLuma(Y, scratch, w, h, strength, residNoise);
    }

    // 5. Optional ML Kit Subject Mask Upsampling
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

    // 6. Multi-Scale Smart HDR Tone Mapping + Deep Fusion Soft-Threshold Detail & Color Science
    std::vector<float> blur3(nPix), blur9(nPix), blurBase(nPix);
    separableBoxBlurFloat(Y.data(), scratch.data(), blur3.data(), w, h, 1);
    separableBoxBlurFloat(Y.data(), scratch.data(), blur9.data(), w, h, 4);
    const int baseRad = clampi(std::min(w, h) / 48, 8, 28);
    separableBoxBlurFloat(Y.data(), scratch.data(), blurBase.data(), w, h, baseRad);
    std::vector<float>().swap(scratch);

    const float autoShadowLift = clampf((118.f - meanLuma) / 95.f + darkFrac * 0.45f, 0.08f, nightMode ? 0.56f : 0.38f) * strength;
    const float autoHighlightPull = clampf(brightFrac * 1.4f + 0.12f, 0.10f, 0.36f) * strength;
    const float contrastBoost = (style == 1 ? 0.16f : 0.08f) * strength;
    const float coringThresh = std::max(3.8f, residNoise * 1.95f);

    const double avgG = std::max(1.0, sumG / nPix);
    const double avgR = std::max(1.0, sumR / nPix);
    const double avgB = std::max(1.0, sumB / nPix);
    const double lumAvg = (avgR + avgG + avgB) / 3.0;
    const float awbBlend = 0.20f * strength;
    const float wbR = 1.0f + awbBlend * clampf(float(lumAvg / avgR - 1.0), -0.14f, 0.14f);
    const float wbG = 1.0f + awbBlend * clampf(float(lumAvg / avgG - 1.0), -0.09f, 0.09f);
    const float wbB = 1.0f + awbBlend * clampf(float(lumAvg / avgB - 1.0), -0.14f, 0.14f);

    // Output into outBmp directly after computing final RGB in Y/Cb/Cr arrays (zero extra full-res RGB buffer!)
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

    // Portrait bokeh uses Y/Cb/Cr buffer reuse if active, else writes directly to outBmp
    const bool doBokeh = (mode == 1 && hasSubjectMask && bokehStrength > 0.05f);
    for (int y = 0; y < h; ++y) {
        const int ym = std::max(0, y - 1), yp = std::min(h - 1, y + 1);
        for (int x = 0; x < w; ++x) {
            const size_t idx = size_t(y) * w + x;
            const float yOrig = Y[idx];
            const float yNorm = clampf(yOrig / 255.0f, 0.f, 1.f);
            const float b3 = blur3[idx];
            const float baseNorm = clampf(blurBase[idx] / 255.0f, 0.f, 1.f);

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

            // Deep Fusion Soft-Threshold Coring: flat areas below residual noise get ZERO sharpening!
            const float noiseGate = clampf((grad - coringThresh) / std::max(5.0f, coringThresh * 1.3f), 0.0f, 1.0f);
            const float edgeSuppress = clampf(1.0f - (grad - 46.0f) / 96.0f, 0.35f, 1.0f);
            const float subjSharpBoost = (hasSubjectMask && subjAlpha[idx] > 0.3f) ? 1.18f : 1.0f;

            const float detailScale = strength * noiseGate * edgeSuppress * subjSharpBoost;
            const float yDetailed = yMapped + fine * (0.50f * detailScale) + med * (0.20f * detailScale);

            const float yMin = std::min({yOrig, yL, yR, yU, yD});
            const float yMax = std::max({yOrig, yL, yR, yU, yD});
            const float scaleRatio = yMapped / std::max(1.0f, yOrig);
            const float loClamp = clampf(yMin * scaleRatio - 2.8f, 0.f, 255.f);
            const float hiClamp = clampf(yMax * scaleRatio + 2.8f, 0.f, 255.f);
            const float yFinal = clampf(yDetailed, loClamp, hiClamp);

            const float chromaScale = clampf(0.96f + 0.18f * (yFinal / std::max(12.0f, yOrig)), 0.75f, 1.24f);
            const float cbVal = Cb[idx] * chromaScale;
            const float crVal = Cr[idx] * chromaScale;

            float r = (yFinal + 1.40200f * crVal) * wbR;
            float g = (yFinal - 0.34414f * cbVal - 0.71414f * crVal) * wbG;
            float b = (yFinal + 1.77200f * cbVal) * wbB;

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
            if (doBokeh) {
                blur3[idx] = softKnee(r);
                blur9[idx] = softKnee(g);
                blurBase[idx] = softKnee(b);
            } else {
                uint8_t* px = static_cast<uint8_t*>(outPtr) + size_t(y) * outInfo.stride + size_t(x) * 4;
                px[0] = clampU8(softKnee(r));
                px[1] = clampU8(softKnee(g));
                px[2] = clampU8(softKnee(b));
                px[3] = 255;
            }
        }
    }

    if (doBokeh) {
        std::vector<float>().swap(Y);
        std::vector<float>().swap(Cb);
        std::vector<float>().swap(Cr);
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
        applyBokehChannel(blur3);
        applyBokehChannel(blur9);
        applyBokehChannel(blurBase);
        auto* dst = static_cast<uint8_t*>(outPtr);
        for (int y = 0; y < h; ++y) {
            uint8_t* row = dst + size_t(y) * outInfo.stride;
            for (int x = 0; x < w; ++x) {
                const size_t idx = size_t(y) * w + x;
                row[x * 4 + 0] = clampU8(blur3[idx]);
                row[x * 4 + 1] = clampU8(blur9[idx]);
                row[x * 4 + 2] = clampU8(blurBase[idx]);
                row[x * 4 + 3] = 255;
            }
        }
    }

    AndroidBitmap_unlockPixels(env, outBmp);
    return outBmp;
}
