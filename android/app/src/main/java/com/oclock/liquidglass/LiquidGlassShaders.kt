package com.oclock.liquidglass

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.os.Looper
import androidx.annotation.RequiresApi
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

object LiquidGlassShaders {
    // Pure GPU card & pill Liquid Glass (Snell convex squircle + optical blur + Fresnel rim)
    private const val CARD_AGSL = """
        uniform shader uBackdrop;
        uniform shader uBlurBackdrop;
        uniform float2 uCardOrigin;
        uniform float2 uCardSize;
        uniform float uRadius;
        uniform float uBezel;
        uniform float uThick;
        uniform float uIor;
        uniform float4 uGlassBg;
        uniform float uShadowInt;
        uniform float2 uLightDir;
        uniform float uInnerShadow;
        uniform float uPreBlurred;
        uniform float uCrystalMode;
        uniform float uDensity;
        uniform float uClockInnerOp;
        uniform float uClockInnerThick;
        uniform float uClockInnerFade;
        uniform float2 uClockInnerDir;
        uniform float4 uClockInnerColor;
        uniform float uCrystalBlur;

        float sdRoundBox(float2 p, float2 b, float r) {
            float2 q = abs(p) - b + r;
            return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
        }

        half4 main(float2 fragCoord) {
            float2 halfSz = uCardSize * 0.5;
            float r = min(uRadius, min(halfSz.x, halfSz.y));
            float2 p = fragCoord - halfSz;
            float dd = sdRoundBox(p, halfSz, r);
            if (dd > 1.2) return half4(0.0);

            float depthPx = max(0.0, -dd);
            float dens = max(1.0, uDensity);
            float fallLimit = uClockInnerThick > 0.01 ? max(0.75 * dens, (uClockInnerThick * 4.8 + 0.45) * dens) : 0.0;
            float innerSpan = clamp(uBezel * 0.095, 4.2, 9.5);
            // Bit-identical interior fast path for pre-blurred sheets/cards (>90% of pixels):
            // skips 4x RGSS, analytical normal normalize(), Snell pow/sqrt, and all 3 rim blocks.
            if (uCrystalMode <= 0.5 && uPreBlurred > 0.5 &&
                depthPx >= max(2.5, max(uBezel, max(fallLimit, innerSpan) + 0.75))) {
                float3 col = uBackdrop.eval(uCardOrigin + fragCoord).rgb;
                float lum = dot(col, float3(0.2126, 0.7152, 0.0722));
                col = clamp((lum + (col - lum) * 1.15 - 0.5) * 1.06 + 0.5, 0.0, 1.0);
                col = mix(col, uGlassBg.rgb, uGlassBg.a);
                return half4(half3(col), 1.0);
            }

            float maskA = 1.0;
            float mSum = 4.0;
            float d0 = dd; float d1 = dd; float d2 = dd; float d3 = dd;
            float m0 = 1.0; float m1 = 1.0; float m2 = 1.0; float m3 = 1.0;
            bool nearEdge = dd > -2.5;
            if (nearEdge) {
                // 4-tap Rotated-Grid Supersampling (RGSS) strictly along curved outer edge — eliminates stair-steps
                d0 = sdRoundBox(p + float2( 0.375,  0.125), halfSz, r);
                d1 = sdRoundBox(p + float2(-0.375, -0.125), halfSz, r);
                d2 = sdRoundBox(p + float2( 0.125, -0.375), halfSz, r);
                d3 = sdRoundBox(p + float2(-0.125,  0.375), halfSz, r);
                m0 = smoothstep(0.65, -0.65, d0);
                m1 = smoothstep(0.65, -0.65, d1);
                m2 = smoothstep(0.65, -0.65, d2);
                m3 = smoothstep(0.65, -0.65, d3);
                mSum = m0 + m1 + m2 + m3;
                maskA = mSum * 0.25;
                if (maskA <= 0.0005) return half4(0.0);
            }

            // Analytical unit SDF normal (mathematically exact, zero extra sdRoundBox evaluations)
            float2 bEff = max(float2(0.0), halfSz - r);
            float2 qN = abs(p) - bEff;
            float2 sgn = float2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);
            float2 n = (qN.x > 0.0 && qN.y > 0.0)
                ? sgn * normalize(qN)
                : (qN.x > qN.y ? float2(sgn.x, 0.0) : float2(0.0, sgn.y));

            float disp = 0.0;
            if (dd < 0.0 && -dd < uBezel) {
                float u = clamp(-dd / max(1.0, uBezel), 0.0, 0.996);
                float omU = 1.0 - u;
                float omU3 = omU * omU * omU;
                float base4 = max(0.0001, 1.0 - omU3 * omU);
                float hVal = pow(base4, 0.25) * uThick;
                float slope = (omU3 / pow(base4, 0.75)) * uThick / max(1.0, uBezel);
                float sl = length(float2(-slope, 1.0));
                float snx = -slope / sl;
                float snz = 1.0 / sl;
                float eta = 1.0 / max(1.01, uIor);
                float sin2 = eta * eta * (1.0 - snz * snz);
                if (sin2 <= 1.0) {
                    float fac = eta * snz - sqrt(1.0 - sin2);
                    float tx = fac * snx;
                    float ty = -eta + fac * snz;
                    if (abs(ty) > 0.0001) disp = (-hVal / ty) * tx;
                }
            }

            float3 col;
            if (uCrystalMode > 0.5) {
                // Crystal Liquid Glass: sharp Snell curved bezel refraction + gentle frosted bokeh + zero dark inner shadow
                float2 dispVec = -n * (disp * 1.85) - n * (2.6 * dens * smoothstep(0.0, 8.0 * dens, depthPx));
                float2 samplePos = uCardOrigin + fragCoord + dispVec;
                float2 prism = dispVec * 0.055;
                float3 sharpCol = float3(
                    uBackdrop.eval(samplePos + prism).r,
                    uBackdrop.eval(samplePos).g,
                    uBackdrop.eval(samplePos - prism).b
                );

                float baseFrost = clamp(uCrystalBlur, 0.0, 1.0);
                float2 blurPos = uCardOrigin + fragCoord + dispVec * 0.45;
                float bRad = mix(4.5, 11.5, baseFrost) * dens;
                float3 blurCol = uBlurBackdrop.eval(blurPos).rgb * 0.36
                    + uBlurBackdrop.eval(blurPos + float2(bRad, 0.0)).rgb * 0.16
                    + uBlurBackdrop.eval(blurPos + float2(-bRad, 0.0)).rgb * 0.16
                    + uBlurBackdrop.eval(blurPos + float2(0.0, bRad)).rgb * 0.16
                    + uBlurBackdrop.eval(blurPos + float2(0.0, -bRad)).rgb * 0.16;
                float interiorMask = smoothstep(1.5 * dens, 8.5 * dens, depthPx);
                float blurBlend = mix(baseFrost * 0.35, baseFrost, interiorMask);
                col = mix(sharpCol, blurCol, blurBlend);

                float lum = dot(col, float3(0.2126, 0.7152, 0.0722));
                col = clamp((lum + (col - lum) * 1.18) * 1.03, 0.0, 1.0);
                float whiteGuard = smoothstep(0.84, 1.0, lum);
                col = mix(col, float3(0.91, 0.94, 0.98), whiteGuard * 0.12);
                float uvY = clamp(fragCoord.y / max(1.0, uCardSize.y), 0.0, 1.0);
                float topGlow = pow(max(0.0001, 1.0 - clamp(uvY * 1.25, 0.0, 1.0)), 1.7) * 0.085;
                col = mix(col, float3(1.0), topGlow);

                col = mix(col, uGlassBg.rgb, uGlassBg.a);
            } else {
                float2 samplePos = uCardOrigin + fragCoord - n * disp;
                if (uPreBlurred > 0.5) {
                    // Backdrop is already 3-pass pre-blurred bokeh; single bilinear tap saves 80% texture bandwidth
                    col = uBackdrop.eval(samplePos).rgb;
                } else {
                    // Subtle 5-tap frosted optical softening over sharp wallpaper
                    col = uBackdrop.eval(samplePos).rgb * 0.40
                        + uBackdrop.eval(samplePos + float2(2.2, 2.2)).rgb * 0.15
                        + uBackdrop.eval(samplePos + float2(-2.2, 2.2)).rgb * 0.15
                        + uBackdrop.eval(samplePos + float2(2.2, -2.2)).rgb * 0.15
                        + uBackdrop.eval(samplePos + float2(-2.2, -2.2)).rgb * 0.15;
                }

                // saturate(1.15) contrast(1.06)
                float lum = dot(col, float3(0.2126, 0.7152, 0.0722));
                col = clamp((lum + (col - lum) * 1.15 - 0.5) * 1.06 + 0.5, 0.0, 1.0);

                // glass-bg tint
                col = mix(col, uGlassBg.rgb, uGlassBg.a);
            }

            // Clock-quality unified white inner shadow (identical thickness, softness & 4x RGSS precision to Clock)
            if (uClockInnerOp > 0.001 && uClockInnerThick > 0.01 && depthPx < fallLimit + 0.75) {
                float fillOp = clamp(uGlassBg.a, 0.0, 1.0);
                float expDec = mix(2.40, 1.72, fillOp);
                float decay;
                if (nearEdge) {
                    float dec0 = pow(max(0.0001, 1.0 - clamp(max(0.0, -d0) / fallLimit, 0.0, 1.0)), expDec) * m0;
                    float dec1 = pow(max(0.0001, 1.0 - clamp(max(0.0, -d1) / fallLimit, 0.0, 1.0)), expDec) * m1;
                    float dec2 = pow(max(0.0001, 1.0 - clamp(max(0.0, -d2) / fallLimit, 0.0, 1.0)), expDec) * m2;
                    float dec3 = pow(max(0.0001, 1.0 - clamp(max(0.0, -d3) / fallLimit, 0.0, 1.0)), expDec) * m3;
                    decay = (dec0 + dec1 + dec2 + dec3) / max(0.001, mSum);
                } else {
                    decay = pow(max(0.0001, 1.0 - clamp(depthPx / fallLimit, 0.0, 1.0)), expDec);
                }
                float fadeAmt = clamp(uClockInnerFade, 0.0, 1.0);
                float k = abs(dot(n, uClockInnerDir));
                float lit = pow(max(0.0001, clamp((k - 0.24) / 0.76, 0.0, 1.0)), 1.75);
                float dirTerm = mix(1.0, lit, fadeAmt);
                float gMode = clamp(uCrystalMode, 0.0, 1.0);
                float rimStrength = mix(mix(0.76, 0.96, gMode), 1.00, fillOp);
                float rimA = clamp(dirTerm * decay * uClockInnerOp * rimStrength, 0.0, 0.94);
                col = mix(col, uClockInnerColor.rgb, rimA);
                if (fillOp > 0.12 || gMode > 0.01) {
                    col = clamp(col + uClockInnerColor.rgb * (rimA * max(fillOp, gMode * 0.28) * 0.18), 0.0, 1.0);
                }
            }

            // Silky white inner shadow ONLY (legacy card inner shadow for sheet/controls when uClockInnerOp == 0)
            if (uInnerShadow > 0.001 && -dd < innerSpan + 0.75) {
                float fall;
                if (nearEdge) {
                    float f0 = pow(1.0 - clamp(max(0.0, -d0) / innerSpan, 0.0, 1.0), 2.15) * m0;
                    float f1 = pow(1.0 - clamp(max(0.0, -d1) / innerSpan, 0.0, 1.0), 2.15) * m1;
                    float f2 = pow(1.0 - clamp(max(0.0, -d2) / innerSpan, 0.0, 1.0), 2.15) * m2;
                    float f3 = pow(1.0 - clamp(max(0.0, -d3) / innerSpan, 0.0, 1.0), 2.15) * m3;
                    fall = (f0 + f1 + f2 + f3) / max(0.001, mSum);
                } else {
                    fall = pow(1.0 - clamp(-dd / innerSpan, 0.0, 1.0), 2.15);
                }
                float k = abs(dot(n, uLightDir));
                float lit = pow(max(0.0, k), 1.8);
                float innerGlow = clamp(lit * fall * uInnerShadow, 0.0, 0.78);
                col = mix(col, float3(1.0), innerGlow);
            }

            // 4x supersampled Fresnel specular rim shadow (exists strictly within outer 2.2px edge)
            if (uShadowInt > 0.001 && nearEdge) {
                float b0 = clamp((1.5 + d0) / 1.5, 0.0, 1.0) * m0;
                float b1 = clamp((1.5 + d1) / 1.5, 0.0, 1.0) * m1;
                float b2 = clamp((1.5 + d2) / 1.5, 0.0, 1.0) * m2;
                float b3 = clamp((1.5 + d3) / 1.5, 0.0, 1.0) * m3;
                float band = (b0 + b1 + b2 + b3) / max(0.001, mSum);
                if (band > 0.001) {
                    float k = abs(dot(n, uLightDir));
                    float rim = pow(band, 0.6) * pow(max(0.0, k), 1.8) * uShadowInt;
                    col = mix(col, float3(1.0), clamp(rim, 0.0, 1.0));
                }
            }
            return half4(half3(col * maskA), half(maskA));
        }
    """

    // Pure GPU Clock Liquid Glass (reads C++ EDT Field + Mask, computes Snell refraction + tint + dynamic inner rim)
    private const val CLOCK_AGSL = """
        uniform shader uBackdrop;
        uniform shader uBlurBackdrop;
        uniform shader uField;
        uniform shader uMask;
        uniform float2 uClockOrigin;
        uniform float2 uDstSize;
        uniform float2 uClockScale;
        uniform float2 uFieldSize;
        uniform float uMaxAbsPx;
        uniform float uSS;
        uniform float uGlassAmt;
        uniform float uGlassMode;
        uniform float uBevelWidth;
        uniform float4 uTintTop;
        uniform float4 uTintBot;
        uniform float4 uShadowTop;
        uniform float4 uInnerColor;
        uniform float uInnerThick;
        uniform float uInnerOp;
        uniform float uInnerFade;
        uniform float2 uInnerDir;

        half4 main(float2 fragCoord) {
            float2 uv = fragCoord / max(float2(1.0), uDstSize);
            float2 fp = uv * uFieldSize;

            // 4-tap Rotated-Grid Supersampling (RGSS) eliminates texture-minification aliasing & 8-bit SDF jaggies
            float2 pxScale = uFieldSize / max(float2(1.0), uDstSize);
            float2 rg = max(float2(0.38), pxScale * 0.56);
            float4 m0 = uMask.eval(fp + float2( 0.75 * rg.x,  0.25 * rg.y));
            float4 m1 = uMask.eval(fp + float2(-0.75 * rg.x, -0.25 * rg.y));
            float4 m2 = uMask.eval(fp + float2(-0.25 * rg.x,  0.75 * rg.y));
            float4 m3 = uMask.eval(fp + float2( 0.25 * rg.x, -0.75 * rg.y));
            float alpha = (m0.r + m1.r + m2.r + m3.r) * 0.25;
            if (alpha <= 0.002) return half4(0.0);

            float4 f0 = uField.eval(fp + float2( 0.75 * rg.x,  0.25 * rg.y));
            float4 f1 = uField.eval(fp + float2(-0.75 * rg.x, -0.25 * rg.y));
            float4 f2 = uField.eval(fp + float2(-0.25 * rg.x,  0.75 * rg.y));
            float4 f3 = uField.eval(fp + float2( 0.25 * rg.x, -0.75 * rg.y));
            float4 fld = (f0 + f1 + f2 + f3) * 0.25;
            float2 dispNorm = (fld.rg * 255.0 - 128.0) / 127.0;

            float glassMode = clamp(uGlassMode, 0.0, 1.0);
            float glassAmt = clamp(uGlassAmt, 0.0, 1.0);
            float bevelW = clamp(uBevelWidth, 0.0, 2.2);
            float depthPx = max(0.0, fld.b * 255.0 / 1.5 - 1.0);
            float2 nRaw = ((m0.gb + m1.gb + m2.gb + m3.gb) * 0.25 * 255.0 - 128.0) / 127.0;
            float gl = length(nRaw);

            float bevelSpan = mix(3.0 * uSS, 22.5 * uSS, clamp(bevelW / 2.2, 0.0, 1.0));
            float bU = clamp(depthPx / max(1.0, bevelSpan), 0.0, 1.0);
            float bDomeSlope = (1.0 - bU) * sqrt(max(0.01, 1.0 - bU * 0.52));
            float wideMag = max(0.0, bevelW - 0.55) * 15.5 * uSS;
            float2 wideBevelDisp = -nRaw * (bDomeSlope * wideMag);

            float dispScale = mix(1.0, 2.85, glassMode);
            float2 bodyShift = -nRaw * (8.5 * uSS * smoothstep(0.0, 7.0 * uSS, depthPx) * glassMode);
            float2 disp = dispNorm * (uMaxAbsPx * dispScale) + wideBevelDisp + bodyShift;
            float2 localScaled = float2((fragCoord.x - uDstSize.x * 0.5) * uClockScale.x + uDstSize.x * 0.5, fragCoord.y * uClockScale.y);
            float2 samplePos = uClockOrigin + localScaled + disp;

            float spread = mix(0.0, mix(2.7, 4.6, glassMode), glassAmt);
            float wC = mix(1.0, 0.44, glassAmt);
            float wT = (1.0 - wC) * 0.25;

            float3 sharpCol;
            if (glassMode > 0.01) {
                float2 prism = disp * (0.072 * glassMode);
                float3 pR = uBackdrop.eval(samplePos + prism).rgb * wC
                    + uBackdrop.eval(samplePos + prism + float2(spread, 0.0)).rgb * wT
                    + uBackdrop.eval(samplePos + prism + float2(-spread, 0.0)).rgb * wT
                    + uBackdrop.eval(samplePos + prism + float2(0.0, spread)).rgb * wT
                    + uBackdrop.eval(samplePos + prism + float2(0.0, -spread)).rgb * wT;
                float3 pG = uBackdrop.eval(samplePos).rgb * wC
                    + uBackdrop.eval(samplePos + float2(spread, 0.0)).rgb * wT
                    + uBackdrop.eval(samplePos + float2(-spread, 0.0)).rgb * wT
                    + uBackdrop.eval(samplePos + float2(0.0, spread)).rgb * wT
                    + uBackdrop.eval(samplePos + float2(0.0, -spread)).rgb * wT;
                float3 pB = uBackdrop.eval(samplePos - prism).rgb * wC
                    + uBackdrop.eval(samplePos - prism + float2(spread, 0.0)).rgb * wT
                    + uBackdrop.eval(samplePos - prism + float2(-spread, 0.0)).rgb * wT
                    + uBackdrop.eval(samplePos - prism + float2(0.0, spread)).rgb * wT
                    + uBackdrop.eval(samplePos - prism + float2(0.0, -spread)).rgb * wT;
                sharpCol = float3(pR.r, pG.g, pB.b);
            } else {
                sharpCol = uBackdrop.eval(samplePos).rgb * wC
                    + uBackdrop.eval(samplePos + float2(spread, 0.0)).rgb * wT
                    + uBackdrop.eval(samplePos + float2(-spread, 0.0)).rgb * wT
                    + uBackdrop.eval(samplePos + float2(0.0, spread)).rgb * wT
                    + uBackdrop.eval(samplePos + float2(0.0, -spread)).rgb * wT;
            }

            float3 col = sharpCol;
            if (glassMode > 0.01) {
                // Wide creamy iOS 26 frosted crystal bokeh inside body vs wide bent optical caustics across bevelSpan
                float2 blurPos = uClockOrigin + localScaled + disp * 0.42;
                float bRad = 22.0 * glassMode;
                float3 blurCol = uBlurBackdrop.eval(blurPos).rgb * 0.28
                    + uBlurBackdrop.eval(blurPos + float2(bRad, 0.0)).rgb * 0.11
                    + uBlurBackdrop.eval(blurPos + float2(-bRad, 0.0)).rgb * 0.11
                    + uBlurBackdrop.eval(blurPos + float2(0.0, bRad)).rgb * 0.11
                    + uBlurBackdrop.eval(blurPos + float2(0.0, -bRad)).rgb * 0.11
                    + uBlurBackdrop.eval(blurPos + float2(bRad * 0.72, bRad * 0.72)).rgb * 0.07
                    + uBlurBackdrop.eval(blurPos + float2(-bRad * 0.72, bRad * 0.72)).rgb * 0.07
                    + uBlurBackdrop.eval(blurPos + float2(bRad * 0.72, -bRad * 0.72)).rgb * 0.07
                    + uBlurBackdrop.eval(blurPos + float2(-bRad * 0.72, -bRad * 0.72)).rgb * 0.07;
                float interiorMask = smoothstep(bevelSpan * 0.16, max(2.0 * uSS, bevelSpan * 0.78), depthPx);
                float blurBlend = mix(0.20, 0.96, interiorMask) * mix(0.60, 1.0, glassAmt) * glassMode;
                col = mix(sharpCol, blurCol, blurBlend);
            }

            // Liquid Glass crystal vibrancy & depth tone mapping
            float lum = dot(col, float3(0.2126, 0.7152, 0.0722));
            float satBoost = mix(1.0, mix(1.28, 1.24, glassMode), glassAmt);
            float brightBoost = mix(1.0, mix(1.055, 1.06, glassMode), glassAmt);
            col = clamp((lum + (col - lum) * satBoost) * brightBoost, 0.0, 1.0);

            if (glassMode > 0.01) {
                // Sleek translucent smoked-crystal floor over pitch-black space (keeps dark areas glassy, not flat brown-grey)
                col = mix(col, max(col, float3(0.085, 0.095, 0.115)), 0.36 * glassMode);
                // Subtle vertical light bloom across top of frosted crystal face (like sunlit glass in 3:47 & 4:58)
                float topGlow = pow(max(0.0001, 1.0 - clamp(uv.y * 1.15, 0.0, 1.0)), 1.6) * 0.10 * glassMode;
                col = mix(col, float3(1.0), topGlow);
                if (gl > 0.01) {
                    float2 nCrystal = nRaw / gl;
                    float kLit = abs(dot(nCrystal, uInnerDir));
                    float upFace = clamp(-nCrystal.y * 0.68 - nCrystal.x * uInnerDir.x * 0.32, 0.0, 1.0);
                    float litStrength = clamp(kLit * 0.70 + upFace * 0.55, 0.0, 1.0);
                    float wallBand = max(0.0001, 1.0 - clamp(depthPx / max(1.0, bevelSpan * 1.05), 0.0, 1.0));
                    float outerDarkLip = max(0.0001, 1.0 - clamp(depthPx / max(1.0, mix(1.5, 2.5, clamp(bevelW / 2.2, 0.0, 1.0)) * uSS), 0.0, 1.0));
                    // 3D curved glass bevel depth contour on shadowed rim (inner highlight/shadow comes exclusively from unified uInner* controls)
                    float shadowUndercut = (pow(wallBand, 1.45) * (1.0 - litStrength) * 0.42 + pow(outerDarkLip, 1.6) * (1.0 - litStrength * 0.65) * 0.24) * glassMode;
                    col *= (1.0 - shadowUndercut);
                }
            }

            // vertical clock tint gradient
            float4 tint = mix(uTintTop, uTintBot, clamp(uv.y, 0.0, 1.0));
            col = mix(col, tint.rgb, tint.a);

            // --clock-shadow-op subtle top ink glaze
            col = mix(col, uShadowTop.rgb, uShadowTop.a);

            // TOPMOST LAYER: Single unified inner shadow strictly driven by user Inner Shadow controls (both Glass & standard modes)
            float fallLimit = uInnerThick > 0.01 ? max(0.75 * uSS, (uInnerThick * 4.8 + 0.45) * uSS) : 0.0;
            if (uInnerOp > 0.001 && uInnerThick > 0.01 && depthPx < fallLimit) {
                if (gl > 0.01) {
                    float ridgeFade = clamp(gl * 1.40, 0.0, 1.0);
                    float2 n = nRaw / gl;
                    float k = abs(dot(n, uInnerDir));
                    float t = clamp(depthPx / fallLimit, 0.0, 1.0);
                    float fillOp = clamp(max(tint.a, uShadowTop.a), 0.0, 1.0);
                    float decay = pow(max(0.0001, 1.0 - t), mix(2.40, 1.72, fillOp));
                    float fadeAmt = clamp(uInnerFade, 0.0, 1.0);
                    float lit = pow(max(0.0001, clamp((k - 0.24) / 0.76, 0.0, 1.0)), 1.75);
                    float dirTerm = mix(1.0, lit, fadeAmt);
                    float rimStrength = mix(mix(0.76, 0.96, glassMode), 1.00, fillOp);
                    float glassBevelMod = mix(1.0, clamp(0.32 + 0.68 * clamp(-n.y * 0.68 - n.x * uInnerDir.x * 0.32 + k * 0.42, 0.0, 1.0), 0.25, 1.0), glassMode * fadeAmt);
                    float rimA = clamp(dirTerm * decay * ridgeFade * uInnerOp * rimStrength * glassBevelMod, 0.0, 0.96);
                    col = mix(col, uInnerColor.rgb, rimA);
                    if (fillOp > 0.12 || glassMode > 0.01) {
                        col = clamp(col + uInnerColor.rgb * (rimA * max(fillOp, glassMode * 0.45) * 0.22), 0.0, 1.0);
                    }
                }
            }

            return half4(half3(col * alpha), half(alpha));
        }
    """

    class BackdropState {
        var wallBitmap: Bitmap? = null
        var compositedBitmap: Bitmap? = null
        var blurredBitmap: Bitmap? = null
        var wallShader: BitmapShader? = null
        var compositedShader: BitmapShader? = null
        var blurredShader: BitmapShader? = null
        var wallLeft = 0f
        var wallTop = 0f
        var wallScaleX = 1f
        var wallScaleY = 1f
        var blurredLeft = 0f
        var blurredTop = 0f
        var blurredScaleX = 1f
        var blurredScaleY = 1f
        private var lastWallGeneration = -1
        private var lastSubjectGeneration = -1
        private var lastDepthEnabled = false
        private val matrix = Matrix()
        private var lastZoomW = -1
        private var lastZoomH = -1
        private var lastZoomVal = Float.NaN
        private var lastZoomWall: Bitmap? = null
        private var lastZoomComp: Bitmap? = null
        private var lastZoomBlur: Bitmap? = null

        fun updateWallAndSubject(
            wall: Bitmap,
            subject: Bitmap?,
            depthEnabled: Boolean,
            screenW: Int,
            screenH: Int,
            pullZoom: Float
        ) {
            if (screenW <= 0 || screenH <= 0) return
            val subjectGeneration = if (depthEnabled) subject?.generationId ?: -1 else -1
            if (wallBitmap !== wall || lastWallGeneration != wall.generationId ||
                lastSubjectGeneration != subjectGeneration || lastDepthEnabled != depthEnabled
            ) {
                // Show the new sharp source immediately; never keep the previous wallpaper's blur.
                blurredBitmap = null
                blurredShader = null
                lastWallGeneration = wall.generationId
                lastSubjectGeneration = subjectGeneration
                lastDepthEnabled = depthEnabled
            }
            val bw = wall.width.toFloat().coerceAtLeast(1f)
            val bh = wall.height.toFloat().coerceAtLeast(1f)
            val baseScale = max(screenW / bw, screenH / bh)
            val finalScale = baseScale * pullZoom
            val drawnW = bw * finalScale
            val drawnH = bh * finalScale
            wallLeft = (screenW - drawnW) * 0.5f
            wallTop = (screenH - drawnH) * 0.5f
            wallScaleX = finalScale
            wallScaleY = finalScale

            if (wallBitmap !== wall || wallShader == null) {
                wallBitmap = wall
                wallShader = BitmapShader(wall, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).also {
                    if (Build.VERSION.SDK_INT >= 33) it.filterMode = BitmapShader.FILTER_MODE_LINEAR
                }
            }
            matrix.reset()
            matrix.setScale(wallScaleX, wallScaleY)
            matrix.postTranslate(wallLeft, wallTop)
            wallShader?.setLocalMatrix(matrix)

            if (depthEnabled && subject != null) {
                // Keep a lightweight 0.5x screen composited backdrop for cards sitting in front of subject
                val cw = (screenW / 2).coerceAtLeast(64)
                val ch = (screenH / 2).coerceAtLeast(64)
                val comp = compositedBitmap?.takeIf { it.width == cw && it.height == ch }
                    ?: Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888).also { compositedBitmap = it }
                val c = android.graphics.Canvas(comp)
                c.drawColor(Color.BLACK)
                val filterPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
                val m = Matrix()
                val s = max(cw / bw, ch / bh)
                m.setScale(s, s)
                m.postTranslate((cw - bw * s) * 0.5f, (ch - bh * s) * 0.5f)
                c.drawBitmap(wall, m, filterPaint)
                val sw = subject.width.toFloat().coerceAtLeast(1f)
                val sh = subject.height.toFloat().coerceAtLeast(1f)
                val ss = max(cw / sw, ch / sh)
                m.reset()
                m.setScale(ss, ss)
                m.postTranslate((cw - sw * ss) * 0.5f, (ch - sh * ss) * 0.5f)
                c.drawBitmap(subject, m, filterPaint)
                if (compositedShader == null) {
                    compositedShader = BitmapShader(comp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).also {
                        if (Build.VERSION.SDK_INT >= 33) it.filterMode = BitmapShader.FILTER_MODE_LINEAR
                    }
                }
                matrix.reset()
                val scX = (screenW.toFloat() / cw) * pullZoom
                val scY = (screenH.toFloat() / ch) * pullZoom
                matrix.setScale(scX, scY)
                matrix.postTranslate((screenW - cw * scX) * 0.5f, (screenH - ch * scY) * 0.5f)
                compositedShader?.setLocalMatrix(matrix)
            } else {
                compositedBitmap = null
                compositedShader = null
            }

            blurredBitmap?.let { updateBlurredMatrix(it, screenW, screenH, pullZoom) }
        }

        fun updateBlurredBackdrop(blurBmp: Bitmap, screenW: Int, screenH: Int, pullZoom: Float) {
            if (screenW <= 0 || screenH <= 0) return
            if (blurredBitmap !== blurBmp || blurredShader == null) {
                blurredBitmap = blurBmp
                blurredShader = BitmapShader(blurBmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).also {
                    if (Build.VERSION.SDK_INT >= 33) it.filterMode = BitmapShader.FILTER_MODE_LINEAR
                }
            }
            updateBlurredMatrix(blurBmp, screenW, screenH, pullZoom)
        }

        private fun updateBlurredMatrix(blurBmp: Bitmap, screenW: Int, screenH: Int, pullZoom: Float) {
            val gw = blurBmp.width.toFloat().coerceAtLeast(1f)
            val gh = blurBmp.height.toFloat().coerceAtLeast(1f)
            blurredScaleX = (screenW / gw) * pullZoom
            blurredScaleY = (screenH / gh) * pullZoom
            blurredLeft = (screenW - gw * blurredScaleX) * 0.5f
            blurredTop = (screenH - gh * blurredScaleY) * 0.5f
            matrix.reset()
            matrix.setScale(blurredScaleX, blurredScaleY)
            matrix.postTranslate(blurredLeft, blurredTop)
            blurredShader?.setLocalMatrix(matrix)
        }

        /** Install a user-approved screen sample in exact display coordinates for system overlays. */
        fun updateScreenCapture(capture: Bitmap, screenW: Int, screenH: Int) {
            if (capture.isRecycled || capture.width <= 0 || capture.height <= 0 || screenW <= 0 || screenH <= 0) return
            wallBitmap = capture
            compositedBitmap = null
            compositedShader = null
            blurredBitmap = null
            blurredShader = null
            wallLeft = 0f
            wallTop = 0f
            wallScaleX = screenW.toFloat() / capture.width.toFloat()
            wallScaleY = screenH.toFloat() / capture.height.toFloat()
            val shader = wallShader?.takeIf { wallShaderBitmap === capture }
                ?: BitmapShader(capture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).also {
                    wallShaderBitmap = capture
                    wallShader = it
                    if (Build.VERSION.SDK_INT >= 33) it.filterMode = BitmapShader.FILTER_MODE_LINEAR
                }
            matrix.reset()
            matrix.setScale(wallScaleX, wallScaleY)
            shader.setLocalMatrix(matrix)
            lastZoomW = -1
            lastZoomH = -1
            lastZoomVal = Float.NaN
        }

        fun clearScreenCapture() {
            wallBitmap = null
            wallShader = null
            wallShaderBitmap = null
            compositedBitmap = null
            compositedShader = null
            blurredBitmap = null
            blurredShader = null
            wallLeft = 0f
            wallTop = 0f
            wallScaleX = 1f
            wallScaleY = 1f
        }

        private var wallShaderBitmap: Bitmap? = null

        fun updateZoomOnly(screenW: Int, screenH: Int, pullZoom: Float) {
            val wall = wallBitmap ?: return
            if (screenW == lastZoomW && screenH == lastZoomH &&
                wall === lastZoomWall && compositedBitmap === lastZoomComp && blurredBitmap === lastZoomBlur &&
                !lastZoomVal.isNaN() && kotlin.math.abs(pullZoom - lastZoomVal) < 0.0001f
            ) {
                return
            }
            lastZoomW = screenW
            lastZoomH = screenH
            lastZoomVal = pullZoom
            lastZoomWall = wall
            lastZoomComp = compositedBitmap
            lastZoomBlur = blurredBitmap
            val bw = wall.width.toFloat().coerceAtLeast(1f)
            val bh = wall.height.toFloat().coerceAtLeast(1f)
            val finalScale = max(screenW / bw, screenH / bh) * pullZoom
            wallLeft = (screenW - bw * finalScale) * 0.5f
            wallTop = (screenH - bh * finalScale) * 0.5f
            wallScaleX = finalScale
            wallScaleY = finalScale
            matrix.reset()
            matrix.setScale(wallScaleX, wallScaleY)
            matrix.postTranslate(wallLeft, wallTop)
            wallShader?.setLocalMatrix(matrix)

            val comp = compositedBitmap
            if (comp != null && compositedShader != null) {
                val cw = comp.width.toFloat()
                val ch = comp.height.toFloat()
                val scX = (screenW / cw) * pullZoom
                val scY = (screenH / ch) * pullZoom
                matrix.reset()
                matrix.setScale(scX, scY)
                matrix.postTranslate((screenW - cw * scX) * 0.5f, (screenH - ch * scY) * 0.5f)
                compositedShader?.setLocalMatrix(matrix)
            }

            blurredBitmap?.let { updateBlurredMatrix(it, screenW, screenH, pullZoom) }
        }
    }

    private val blurCacheLock = Any()
    private val blurGenerationLock = Any()
    private var cachedBlurKey: String = ""
    private var cachedBlurBmp: Bitmap? = null

    private fun blurCacheKeyFor(
        wall: Bitmap,
        subject: Bitmap?,
        depthEnabled: Boolean,
        screenW: Int,
        screenH: Int
    ): String {
        val safeW = max(1, screenW)
        val safeH = max(1, screenH)
        val targetW = 240
        val targetH = ((targetW.toFloat() * safeH / safeW).toInt()).coerceIn(140, 560)
        val subjGen = if (depthEnabled && subject != null && !subject.isRecycled) subject.generationId else -1
        return "${wall.generationId}|$subjGen|$depthEnabled|$targetW|$targetH"
    }

    /** Drops cached blurred backdrop so cache-clear/upgrades regenerate cleanly. */
    fun clearBlurredBackdropCache() {
        synchronized(blurCacheLock) {
            cachedBlurKey = ""
            cachedBlurBmp = null
        }
    }

    /** Instant RAM lookup so Activity reopen gets a live blurred shader on frame 0 without flashing. */
    fun peekSoftBlurredBackdrop(
        wall: Bitmap,
        subject: Bitmap?,
        depthEnabled: Boolean,
        screenW: Int,
        screenH: Int
    ): Bitmap? {
        val key = blurCacheKeyFor(wall, subject, depthEnabled, screenW, screenH)
        return synchronized(blurCacheLock) {
            if (cachedBlurKey == key) cachedBlurBmp?.takeIf { !it.isRecycled } else null
        }
    }

    fun createSoftBlurredBackdrop(
        wall: Bitmap,
        subject: Bitmap?,
        depthEnabled: Boolean,
        screenW: Int,
        screenH: Int
    ): Bitmap = synchronized(blurGenerationLock) outer@{
        val key = blurCacheKeyFor(wall, subject, depthEnabled, screenW, screenH)
        synchronized(blurCacheLock) {
            if (cachedBlurKey == key) {
                cachedBlurBmp?.takeIf { !it.isRecycled }?.let { return@outer it }
            }
        }
        val safeW = max(1, screenW)
        val safeH = max(1, screenH)
        val targetW = 240
        val targetH = ((targetW.toFloat() * safeH / safeW).toInt()).coerceIn(140, 560)
        val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        c.drawColor(Color.BLACK)

        val bw = wall.width.toFloat().coerceAtLeast(1f)
        val bh = wall.height.toFloat().coerceAtLeast(1f)
        val sc = max(targetW / bw, targetH / bh)
        val m = Matrix().apply {
            setScale(sc, sc)
            postTranslate((targetW - bw * sc) * 0.5f, (targetH - bh * sc) * 0.5f)
        }
        c.drawBitmap(wall, m, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))

        if (depthEnabled && subject != null) {
            val sw = subject.width.toFloat().coerceAtLeast(1f)
            val sh = subject.height.toFloat().coerceAtLeast(1f)
            val ss = max(targetW / sw, targetH / sh)
            m.reset()
            m.setScale(ss, ss)
            m.postTranslate((targetW - sw * ss) * 0.5f, (targetH - sh * ss) * 0.5f)
            c.drawBitmap(subject, m, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        }

        // Fast 3-pass separable sliding box blur (smooth medium iOS 26 bokeh with zero banding)
        val n = targetW * targetH
        val px = IntArray(n)
        val tmp = IntArray(n)
        bmp.getPixels(px, 0, targetW, 0, 0, targetW, targetH)
        val rad = 5
        val win = rad * 2 + 1
        repeat(3) {
            for (y in 0 until targetH) {
                val off = y * targetW
                var sr = 0; var sg = 0; var sb = 0
                for (dx in -rad..rad) {
                    val col = px[off + dx.coerceIn(0, targetW - 1)]
                    sr += (col ushr 16) and 0xff
                    sg += (col ushr 8) and 0xff
                    sb += col and 0xff
                }
                for (x in 0 until targetW) {
                    tmp[off + x] = (0xff shl 24) or ((sr / win) shl 16) or ((sg / win) shl 8) or (sb / win)
                    val outCol = px[off + (x - rad).coerceIn(0, targetW - 1)]
                    val inCol = px[off + (x + rad + 1).coerceIn(0, targetW - 1)]
                    sr += ((inCol ushr 16) and 0xff) - ((outCol ushr 16) and 0xff)
                    sg += ((inCol ushr 8) and 0xff) - ((outCol ushr 8) and 0xff)
                    sb += (inCol and 0xff) - (outCol and 0xff)
                }
            }
            for (x in 0 until targetW) {
                var sr = 0; var sg = 0; var sb = 0
                for (dy in -rad..rad) {
                    val col = tmp[dy.coerceIn(0, targetH - 1) * targetW + x]
                    sr += (col ushr 16) and 0xff
                    sg += (col ushr 8) and 0xff
                    sb += col and 0xff
                }
                for (y in 0 until targetH) {
                    px[y * targetW + x] = (0xff shl 24) or ((sr / win) shl 16) or ((sg / win) shl 8) or (sb / win)
                    val outCol = tmp[(y - rad).coerceIn(0, targetH - 1) * targetW + x]
                    val inCol = tmp[(y + rad + 1).coerceIn(0, targetH - 1) * targetW + x]
                    sr += ((inCol ushr 16) and 0xff) - ((outCol ushr 16) and 0xff)
                    sg += ((inCol ushr 8) and 0xff) - ((outCol ushr 8) and 0xff)
                    sb += (inCol and 0xff) - (outCol and 0xff)
                }
            }
        }
        bmp.setPixels(px, 0, targetW, 0, 0, targetW, targetH)
        synchronized(blurCacheLock) {
            cachedBlurKey = key
            cachedBlurBmp = bmp
        }
        bmp
    }

    private val COS_55 = cos(Math.toRadians(55.0)).toFloat()
    private val SIN_55 = sin(Math.toRadians(55.0)).toFloat()
    private val COS_76 = cos(Math.toRadians(76.0)).toFloat()
    private val SIN_76 = sin(Math.toRadians(76.0)).toFloat()
    private var mainCardShader: RuntimeShader? = null

    /**
     * Capsule-sized liquid glass for the sheet switches: the same Snell/Fresnel optics as the
     * cards, tuned for a small capsule the finger drags around. Unlike the card shader it does not
     * square anything off — the radius passed in is the capsule radius, so the glass keeps the
     * 146×92 capsule silhouette of the reference and never renders a rectangular lens.
     */
    private const val CAPSULE_AGSL = """
        uniform shader uBackdrop;
        uniform shader uBlurBackdrop;
        uniform float2 uCardOrigin;
        uniform float2 uCardSize;
        uniform float uRadius;
        uniform float uBezel;
        uniform float uThick;
        uniform float uIor;
        uniform float4 uGlassBg;
        uniform float uInnerShadow;
        uniform float2 uLightDir;
        uniform float uPreBlurred;
        uniform float uDensity;

        float sdRoundBox(float2 p, float2 b, float r) {
            float2 q = abs(p) - b + r;
            return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
        }

        half4 main(float2 fragCoord) {
            float2 halfSz = uCardSize * 0.5;
            float r = min(uRadius, min(halfSz.x, halfSz.y));
            float2 p = fragCoord - halfSz;
            float dd = sdRoundBox(p, halfSz, r);
            if (dd > 1.4) return half4(0.0);

            float depth = max(0.0, -dd);
            float dens = max(1.0, uDensity);
            float bezel = max(1.5, uBezel);

            // Snell-style normal on the rounded rim: the surface bends toward the centre.
            float2 n = float2(0.0);
            float edgeT = clamp(1.0 - depth / (bezel * 2.2), 0.0, 1.0);
            if (depth < bezel * 2.2) {
                float2 q = p;
                float2 c = clamp(q, -halfSz + r, halfSz - r);
                float2 dir = q - c;
                float len = max(length(dir), 0.0001);
                n = dir / len;
            }
            float bend = pow(edgeT, 1.6) * (uIor - 1.0) * uThick * 1.35;
            float2 offs = n * bend * bezel * 0.55;

            half4 base = uBackdrop.eval(uCardOrigin + fragCoord + offs);
            half4 soft = uBlurBackdrop.eval(uCardOrigin + fragCoord + offs);
            half3 col = mix(soft.rgb, base.rgb, mix(0.55, 0.92, uPreBlurred));

            // Fresnel rim + inner white shadow (the two things that make it read as glass).
            float light = dot(n, uLightDir) * 0.5 + 0.5;
            float fres = pow(edgeT, 3.0) * mix(0.82, 1.18, light);
            col += fres * 0.55;
            float inner = smoothstep(0.0, bezel * 2.6, depth);
            col = mix(col + uInnerShadow * 0.55, col, inner);

            // Colour wash from the track (off grey → on green).
            col = mix(col, uGlassBg.rgb, uGlassBg.a * 0.55);

            float alpha = clamp(uGlassBg.a * 0.55 + fres * 0.45, 0.0, 1.0);
            return half4(half3(col), alpha);
        }
    """

    @RequiresApi(33)
    fun createCapsuleShader(): RuntimeShader = RuntimeShader(CAPSULE_AGSL)

    private var mainCapsuleShader: RuntimeShader? = null

    @RequiresApi(33)
    fun acquireCapsuleShader(): RuntimeShader {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return mainCapsuleShader ?: RuntimeShader(CAPSULE_AGSL).also { mainCapsuleShader = it }
        }
        return createCapsuleShader()
    }

    @RequiresApi(33)
    fun configureCapsuleShader(
        shader: RuntimeShader,
        backdrop: BitmapShader,
        blurBackdrop: BitmapShader,
        cardX: Float,
        cardY: Float,
        cardW: Float,
        cardH: Float,
        radiusPx: Float,
        bezelPx: Float,
        thickPx: Float,
        ior: Float,
        glassBg: Int,
        innerShadow: Float,
        preBlurred: Boolean,
        density: Float
    ) {
        shader.setInputShader("uBackdrop", backdrop)
        shader.setInputShader("uBlurBackdrop", blurBackdrop)
        shader.setFloatUniform("uCardOrigin", cardX, cardY)
        shader.setFloatUniform("uCardSize", cardW, cardH)
        shader.setFloatUniform("uRadius", radiusPx)
        shader.setFloatUniform("uBezel", bezelPx)
        shader.setFloatUniform("uThick", thickPx)
        shader.setFloatUniform("uIor", ior)
        shader.setFloatUniform(
            "uGlassBg",
            Color.red(glassBg) / 255f,
            Color.green(glassBg) / 255f,
            Color.blue(glassBg) / 255f,
            Color.alpha(glassBg) / 255f
        )
        shader.setFloatUniform("uInnerShadow", innerShadow)
        shader.setFloatUniform("uLightDir", COS_55, SIN_55)
        shader.setFloatUniform("uPreBlurred", if (preBlurred) 1f else 0f)
        shader.setFloatUniform("uDensity", density)
    }

    @RequiresApi(33)
    fun createCardShader(): RuntimeShader = RuntimeShader(CARD_AGSL)

    /**
     * Reuses a single compiled SkRuntimeEffect-backed RuntimeShader on the UI thread.
     * Each draw configures all uniforms before Canvas.drawRect, which snapshots the uniform
     * buffer into the DisplayList immediately, avoiding redundant SkSL compilations per card.
     */
    @RequiresApi(33)
    fun acquireCardShader(): RuntimeShader {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return mainCardShader ?: RuntimeShader(CARD_AGSL).also { mainCardShader = it }
        }
        return createCardShader()
    }

    @RequiresApi(33)
    fun createClockShader(): RuntimeShader = RuntimeShader(CLOCK_AGSL)

    @RequiresApi(33)
    fun configureCardShader(
        shader: RuntimeShader,
        backdrop: BitmapShader,
        cardX: Float,
        cardY: Float,
        cardW: Float,
        cardH: Float,
        radiusPx: Float,
        bezelPx: Float,
        thickPx: Float,
        ior: Float,
        glassBg: Int,
        shadowInt: Float,
        innerShadow: Float = 0f,
        preBlurred: Boolean = false,
        blurBackdrop: BitmapShader = backdrop,
        crystalMode: Boolean = false,
        density: Float = 2f,
        clockInnerOp: Float = 0f,
        clockInnerThick: Float = 0.3f,
        clockInnerAngleDeg: Float = 76f,
        clockInnerFade: Float = 1f,
        clockInnerColor: Int = Color.WHITE,
        crystalBlur: Float = 0.22f
    ) {
        shader.setInputShader("uBackdrop", backdrop)
        shader.setInputShader("uBlurBackdrop", blurBackdrop)
        shader.setFloatUniform("uCardOrigin", cardX, cardY)
        shader.setFloatUniform("uCardSize", cardW, cardH)
        shader.setFloatUniform("uRadius", radiusPx)
        shader.setFloatUniform("uBezel", bezelPx)
        shader.setFloatUniform("uThick", thickPx)
        shader.setFloatUniform("uIor", ior)
        shader.setFloatUniform(
            "uGlassBg",
            Color.red(glassBg) / 255f,
            Color.green(glassBg) / 255f,
            Color.blue(glassBg) / 255f,
            Color.alpha(glassBg) / 255f
        )
        shader.setFloatUniform("uShadowInt", shadowInt)
        shader.setFloatUniform("uLightDir", COS_55, SIN_55)
        shader.setFloatUniform("uInnerShadow", innerShadow)
        shader.setFloatUniform("uPreBlurred", if (preBlurred) 1f else 0f)
        shader.setFloatUniform("uCrystalMode", if (crystalMode) 1f else 0f)
        shader.setFloatUniform("uDensity", density)
        shader.setFloatUniform("uClockInnerOp", clockInnerOp)
        shader.setFloatUniform("uClockInnerThick", clockInnerThick)
        shader.setFloatUniform("uClockInnerFade", clockInnerFade)
        if (clockInnerAngleDeg == 76f) {
            shader.setFloatUniform("uClockInnerDir", COS_76, SIN_76)
        } else {
            val innerRad = Math.toRadians(clockInnerAngleDeg.toDouble())
            shader.setFloatUniform("uClockInnerDir", cos(innerRad).toFloat(), sin(innerRad).toFloat())
        }
        shader.setFloatUniform(
            "uClockInnerColor",
            Color.red(clockInnerColor) / 255f,
            Color.green(clockInnerColor) / 255f,
            Color.blue(clockInnerColor) / 255f,
            Color.alpha(clockInnerColor) / 255f
        )
        shader.setFloatUniform("uCrystalBlur", crystalBlur)
    }

    // Single-input GPU card Liquid Glass for live RenderNode scene refraction (API 33+ RenderEffect).
    // Shares the exact lock-screen NotificationCardRow Snell convex squircle, 4x RGSS edge AA,
    // 5-tap optical softening, and clock-quality 76° white inner glow while refracting every
    // view behind the unlocked notification banner at full 1:1 native pixel resolution.
    private const val LIVE_CARD_AGSL = """
        uniform shader uBackdrop;
        uniform float2 uCardSize;
        uniform float2 uClampMin;
        uniform float2 uClampMax;
        uniform float uRadius;
        uniform float uBezel;
        uniform float uThick;
        uniform float uIor;
        uniform float4 uGlassBg;
        uniform float uDensity;
        uniform float uClockInnerOp;
        uniform float uClockInnerThick;
        uniform float uClockInnerFade;
        uniform float2 uClockInnerDir;
        uniform float4 uClockInnerColor;

        float sdRoundBox(float2 p, float2 b, float r) {
            float2 q = abs(p) - b + r;
            return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
        }

        half4 main(float2 fragCoord) {
            float2 halfSz = uCardSize * 0.5;
            float r = min(uRadius, min(halfSz.x, halfSz.y));
            float2 p = fragCoord - halfSz;
            float dd = sdRoundBox(p, halfSz, r);
            if (dd > 1.2) return half4(0.0);

            float depthPx = max(0.0, -dd);
            float dens = max(1.0, uDensity);
            float fallLimit = uClockInnerThick > 0.01 ? max(0.75 * dens, (uClockInnerThick * 4.8 + 0.45) * dens) : 0.0;
            // Bit-identical interior fast path: skips 4x RGSS, analytical normal, Snell pow/sqrt, and inner glow.
            if (depthPx >= max(2.5, max(uBezel, fallLimit + 0.75))) {
                float2 sp = clamp(fragCoord, uClampMin, uClampMax);
                float3 col = uBackdrop.eval(sp).rgb * 0.40
                    + (uBackdrop.eval(clamp(sp + float2( 2.2,  2.2), uClampMin, uClampMax)).rgb
                     + uBackdrop.eval(clamp(sp + float2(-2.2,  2.2), uClampMin, uClampMax)).rgb
                     + uBackdrop.eval(clamp(sp + float2( 2.2, -2.2), uClampMin, uClampMax)).rgb
                     + uBackdrop.eval(clamp(sp + float2(-2.2, -2.2), uClampMin, uClampMax)).rgb) * 0.15;
                float lum = dot(col, float3(0.2126, 0.7152, 0.0722));
                col = clamp((lum + (col - lum) * 1.15 - 0.5) * 1.06 + 0.5, 0.0, 1.0);
                col = mix(col, uGlassBg.rgb, uGlassBg.a);
                return half4(half3(col), 1.0);
            }

            float maskA = 1.0;
            float mSum = 4.0;
            float d0 = dd; float d1 = dd; float d2 = dd; float d3 = dd;
            float m0 = 1.0; float m1 = 1.0; float m2 = 1.0; float m3 = 1.0;
            bool nearEdge = dd > -2.5;
            if (nearEdge) {
                d0 = sdRoundBox(p + float2( 0.375,  0.125), halfSz, r);
                d1 = sdRoundBox(p + float2(-0.375, -0.125), halfSz, r);
                d2 = sdRoundBox(p + float2( 0.125, -0.375), halfSz, r);
                d3 = sdRoundBox(p + float2(-0.125,  0.375), halfSz, r);
                m0 = smoothstep(0.65, -0.65, d0);
                m1 = smoothstep(0.65, -0.65, d1);
                m2 = smoothstep(0.65, -0.65, d2);
                m3 = smoothstep(0.65, -0.65, d3);
                mSum = m0 + m1 + m2 + m3;
                maskA = mSum * 0.25;
                if (maskA <= 0.0005) return half4(0.0);
            }

            float2 bEff = max(float2(0.0), halfSz - r);
            float2 qN = abs(p) - bEff;
            float2 sgn = float2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);
            float2 n = (qN.x > 0.0 && qN.y > 0.0)
                ? sgn * normalize(qN)
                : (qN.x > qN.y ? float2(sgn.x, 0.0) : float2(0.0, sgn.y));

            float disp = 0.0;
            if (dd < 0.0 && -dd < uBezel) {
                float u = clamp(-dd / max(1.0, uBezel), 0.0, 0.996);
                float omU = 1.0 - u;
                float omU3 = omU * omU * omU;
                float base4 = max(0.0001, 1.0 - omU3 * omU);
                float hVal = pow(base4, 0.25) * uThick;
                float slope = (omU3 / pow(base4, 0.75)) * uThick / max(1.0, uBezel);
                float sl = length(float2(-slope, 1.0));
                float snx = -slope / sl;
                float snz = 1.0 / sl;
                float eta = 1.0 / max(1.01, uIor);
                float sin2 = eta * eta * (1.0 - snz * snz);
                if (sin2 <= 1.0) {
                    float fac = eta * snz - sqrt(1.0 - sin2);
                    float tx = fac * snx;
                    float ty = -eta + fac * snz;
                    if (abs(ty) > 0.0001) disp = (-hVal / ty) * tx;
                }
            }

            float2 samplePos = clamp(fragCoord - n * disp, uClampMin, uClampMax);
            float2 s1 = clamp(samplePos + float2( 2.2,  2.2), uClampMin, uClampMax);
            float2 s2 = clamp(samplePos + float2(-2.2,  2.2), uClampMin, uClampMax);
            float2 s3 = clamp(samplePos + float2( 2.2, -2.2), uClampMin, uClampMax);
            float2 s4 = clamp(samplePos + float2(-2.2, -2.2), uClampMin, uClampMax);
            float3 col = uBackdrop.eval(samplePos).rgb * 0.40
                + (uBackdrop.eval(s1).rgb + uBackdrop.eval(s2).rgb
                 + uBackdrop.eval(s3).rgb + uBackdrop.eval(s4).rgb) * 0.15;

            // saturate(1.15) contrast(1.06) matching lock-screen NotificationCardRow
            float lum = dot(col, float3(0.2126, 0.7152, 0.0722));
            col = clamp((lum + (col - lum) * 1.15 - 0.5) * 1.06 + 0.5, 0.0, 1.0);
            col = mix(col, uGlassBg.rgb, uGlassBg.a);

            // Clock-quality 4x RGSS directional white inner glow
            if (uClockInnerOp > 0.001 && uClockInnerThick > 0.01 && depthPx < fallLimit + 0.75) {
                float fillOp = clamp(uGlassBg.a, 0.0, 1.0);
                float expDec = mix(2.40, 1.72, fillOp);
                float decay;
                if (nearEdge) {
                    float dec0 = pow(max(0.0001, 1.0 - clamp(max(0.0, -d0) / fallLimit, 0.0, 1.0)), expDec) * m0;
                    float dec1 = pow(max(0.0001, 1.0 - clamp(max(0.0, -d1) / fallLimit, 0.0, 1.0)), expDec) * m1;
                    float dec2 = pow(max(0.0001, 1.0 - clamp(max(0.0, -d2) / fallLimit, 0.0, 1.0)), expDec) * m2;
                    float dec3 = pow(max(0.0001, 1.0 - clamp(max(0.0, -d3) / fallLimit, 0.0, 1.0)), expDec) * m3;
                    decay = (dec0 + dec1 + dec2 + dec3) / max(0.001, mSum);
                } else {
                    decay = pow(max(0.0001, 1.0 - clamp(depthPx / fallLimit, 0.0, 1.0)), expDec);
                }
                float fadeAmt = clamp(uClockInnerFade, 0.0, 1.0);
                float k = abs(dot(n, uClockInnerDir));
                float lit = pow(max(0.0001, clamp((k - 0.24) / 0.76, 0.0, 1.0)), 1.75);
                float dirTerm = mix(1.0, lit, fadeAmt);
                float rimStrength = mix(0.76, 1.00, fillOp);
                float rimA = clamp(dirTerm * decay * uClockInnerOp * rimStrength, 0.0, 0.94);
                col = mix(col, uClockInnerColor.rgb, rimA);
                if (fillOp > 0.12) {
                    col = clamp(col + uClockInnerColor.rgb * (rimA * fillOp * 0.18), 0.0, 1.0);
                }
            }
            return half4(half3(col * maskA), half(maskA));
        }
    """

    private var mainLiveCardShader: RuntimeShader? = null

    @RequiresApi(33)
    fun acquireLiveCardShader(): RuntimeShader {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return mainLiveCardShader ?: RuntimeShader(LIVE_CARD_AGSL).also { mainLiveCardShader = it }
        }
        return RuntimeShader(LIVE_CARD_AGSL)
    }

    @RequiresApi(33)
    fun configureLiveCardShader(
        shader: RuntimeShader,
        cardW: Float,
        cardH: Float,
        clampMinX: Float,
        clampMinY: Float,
        clampMaxX: Float,
        clampMaxY: Float,
        radiusPx: Float,
        bezelPx: Float,
        thickPx: Float,
        ior: Float,
        glassBg: Int,
        density: Float,
        clockInnerOp: Float = 1f,
        clockInnerThick: Float = 0.3f,
        clockInnerAngleDeg: Float = 76f,
        clockInnerFade: Float = 1f,
        clockInnerColor: Int = Color.WHITE
    ) {
        shader.setFloatUniform("uCardSize", cardW, cardH)
        shader.setFloatUniform("uClampMin", clampMinX, clampMinY)
        shader.setFloatUniform("uClampMax", clampMaxX, clampMaxY)
        shader.setFloatUniform("uRadius", radiusPx)
        shader.setFloatUniform("uBezel", bezelPx)
        shader.setFloatUniform("uThick", thickPx)
        shader.setFloatUniform("uIor", ior)
        shader.setFloatUniform(
            "uGlassBg",
            Color.red(glassBg) / 255f,
            Color.green(glassBg) / 255f,
            Color.blue(glassBg) / 255f,
            Color.alpha(glassBg) / 255f
        )
        shader.setFloatUniform("uDensity", density)
        shader.setFloatUniform("uClockInnerOp", clockInnerOp)
        shader.setFloatUniform("uClockInnerThick", clockInnerThick)
        shader.setFloatUniform("uClockInnerFade", clockInnerFade)
        if (clockInnerAngleDeg == 76f) {
            shader.setFloatUniform("uClockInnerDir", COS_76, SIN_76)
        } else {
            val innerRad = Math.toRadians(clockInnerAngleDeg.toDouble())
            shader.setFloatUniform("uClockInnerDir", cos(innerRad).toFloat(), sin(innerRad).toFloat())
        }
        shader.setFloatUniform(
            "uClockInnerColor",
            Color.red(clockInnerColor) / 255f,
            Color.green(clockInnerColor) / 255f,
            Color.blue(clockInnerColor) / 255f,
            Color.alpha(clockInnerColor) / 255f
        )
    }

    fun isGpuAgslAvailable(): Boolean = Build.VERSION.SDK_INT >= 33
}
