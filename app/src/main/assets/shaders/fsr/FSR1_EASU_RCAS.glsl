// AMD FidelityFX Super Resolution 1.0 – EASU (edge adaptive upsampling) + RCAS (sharpening),
// RGB, 32-bit float path of ffx_fsr1.h ported to GLSL ES 3.00 in mpv hook format for Hikari.
// Copyright (c) 2021 Advanced Micro Devices, Inc. – MIT License, see LICENSE in this folder.
// Differences to the reference: the gather4 loads are 12 texelFetch taps (GLSL ES 3.00 has no
// textureGather); the approximations (APrxLoRcp etc.) are the same bit tricks as in ffx_a.h.

//!DESC FSR1-EASU
//!HOOK MAIN
//!BIND MAIN
//!SAVE MAIN
//!WIDTH OUTPUT.w
//!HEIGHT OUTPUT.h
//!WHEN OUTPUT.w MAIN.w / 1.0 >
float APrxLoRcp(float a) { return uintBitsToFloat(0x7ef07ebbu - floatBitsToUint(a)); }
float APrxLoRsq(float a) { return uintBitsToFloat(0x5f347d74u - (floatBitsToUint(a) >> 1u)); }
float ASat(float a) { return clamp(a, 0.0, 1.0); }

vec3 easuLoad(ivec2 p) {
    return texelFetch(MAIN_raw, clamp(p, ivec2(0), ivec2(MAIN_size) - 1), 0).rgb;
}

// FsrEasuSetF: accumulate direction and length for one bilinear corner.
void easuSet(inout vec2 dir, inout float len, float w, float lA, float lB, float lC, float lD, float lE) {
    float dc = lD - lC;
    float cb = lC - lB;
    float lenX = max(abs(dc), abs(cb));
    lenX = APrxLoRcp(lenX);
    float dirX = lD - lB;
    dir.x += dirX * w;
    lenX = ASat(abs(dirX) * lenX);
    lenX *= lenX;
    len += lenX * w;
    float ec = lE - lC;
    float ca = lC - lA;
    float lenY = max(abs(ec), abs(ca));
    lenY = APrxLoRcp(lenY);
    float dirY = lE - lA;
    dir.y += dirY * w;
    lenY = ASat(abs(dirY) * lenY);
    lenY *= lenY;
    len += lenY * w;
}

// FsrEasuTapF: lanczos2 approximation for one tap.
void easuTap(inout vec3 aC, inout float aW, vec2 off, vec2 dir, vec2 len, float lob, float clp, vec3 c) {
    vec2 v;
    v.x = (off.x * dir.x) + (off.y * dir.y);
    v.y = (off.x * (-dir.y)) + (off.y * dir.x);
    v *= len;
    float d2 = v.x * v.x + v.y * v.y;
    d2 = min(d2, clp);
    float wB = (2.0 / 5.0) * d2 - 1.0;
    float wA = lob * d2 - 1.0;
    wB *= wB;
    wA *= wA;
    wB = (25.0 / 16.0) * wB - (25.0 / 16.0 - 1.0);
    float w = wB * wA;
    aC += c * w;
    aW += w;
}

float luma2(vec3 c) { return c.b * 0.5 + (c.r * 0.5 + c.g); }

vec4 hook() {
    // FsrEasuCon: output pixel → input pixel position
    vec2 scale = MAIN_size / target_size;
    vec2 ip = floor(gl_FragCoord.xy);
    vec2 pp = ip * scale + (0.5 * scale - 0.5);
    vec2 fp = floor(pp);
    pp -= fp;
    ivec2 f0 = ivec2(fp);
    //    b c
    //  e f g h
    //  i j k l
    //    n o
    vec3 b = easuLoad(f0 + ivec2(0, -1));
    vec3 c = easuLoad(f0 + ivec2(1, -1));
    vec3 e = easuLoad(f0 + ivec2(-1, 0));
    vec3 f = easuLoad(f0);
    vec3 g = easuLoad(f0 + ivec2(1, 0));
    vec3 h = easuLoad(f0 + ivec2(2, 0));
    vec3 i = easuLoad(f0 + ivec2(-1, 1));
    vec3 j = easuLoad(f0 + ivec2(0, 1));
    vec3 k = easuLoad(f0 + ivec2(1, 1));
    vec3 l = easuLoad(f0 + ivec2(2, 1));
    vec3 n = easuLoad(f0 + ivec2(0, 2));
    vec3 o = easuLoad(f0 + ivec2(1, 2));
    float bL = luma2(b), cL = luma2(c), eL = luma2(e), fL = luma2(f), gL = luma2(g), hL = luma2(h);
    float iL = luma2(i), jL = luma2(j), kL = luma2(k), lL = luma2(l), nL = luma2(n), oL = luma2(o);

    vec2 dir = vec2(0.0);
    float len = 0.0;
    easuSet(dir, len, (1.0 - pp.x) * (1.0 - pp.y), bL, eL, fL, gL, jL);
    easuSet(dir, len, pp.x * (1.0 - pp.y), cL, fL, gL, hL, kL);
    easuSet(dir, len, (1.0 - pp.x) * pp.y, fL, iL, jL, kL, nL);
    easuSet(dir, len, pp.x * pp.y, gL, jL, kL, lL, oL);

    vec2 dir2 = dir * dir;
    float dirR = dir2.x + dir2.y;
    bool zro = dirR < (1.0 / 32768.0);
    dirR = APrxLoRsq(dirR);
    dirR = zro ? 1.0 : dirR;
    dir.x = zro ? 1.0 : dir.x;
    dir *= vec2(dirR);
    len = len * 0.5;
    len *= len;
    float stretch = (dir.x * dir.x + dir.y * dir.y) * APrxLoRcp(max(abs(dir.x), abs(dir.y)));
    vec2 len2 = vec2(1.0 + (stretch - 1.0) * len, 1.0 - 0.5 * len);
    float lob = 0.5 + ((1.0 / 4.0 - 0.04) - 0.5) * len;
    float clp = APrxLoRcp(lob);

    vec3 min4 = min(min(f, g), min(j, k));
    vec3 max4 = max(max(f, g), max(j, k));
    vec3 aC = vec3(0.0);
    float aW = 0.0;
    easuTap(aC, aW, vec2(0.0, -1.0) - pp, dir, len2, lob, clp, b);
    easuTap(aC, aW, vec2(1.0, -1.0) - pp, dir, len2, lob, clp, c);
    easuTap(aC, aW, vec2(-1.0, 1.0) - pp, dir, len2, lob, clp, i);
    easuTap(aC, aW, vec2(0.0, 1.0) - pp, dir, len2, lob, clp, j);
    easuTap(aC, aW, vec2(0.0, 0.0) - pp, dir, len2, lob, clp, f);
    easuTap(aC, aW, vec2(-1.0, 0.0) - pp, dir, len2, lob, clp, e);
    easuTap(aC, aW, vec2(1.0, 1.0) - pp, dir, len2, lob, clp, k);
    easuTap(aC, aW, vec2(2.0, 1.0) - pp, dir, len2, lob, clp, l);
    easuTap(aC, aW, vec2(2.0, 0.0) - pp, dir, len2, lob, clp, h);
    easuTap(aC, aW, vec2(1.0, 0.0) - pp, dir, len2, lob, clp, g);
    easuTap(aC, aW, vec2(1.0, 2.0) - pp, dir, len2, lob, clp, o);
    easuTap(aC, aW, vec2(0.0, 2.0) - pp, dir, len2, lob, clp, n);
    vec3 pix = min(max4, max(min4, aC * vec3(1.0 / aW)));
    return vec4(pix, 1.0);
}

//!DESC FSR1-RCAS
//!HOOK MAIN
//!BIND MAIN
//!SAVE MAIN
//!PARAM sharpness
#define FSR_RCAS_LIMIT (0.25 - (1.0 / 16.0))
float APrxMedRcp(float a) { float b = uintBitsToFloat(0x7ef19fffu - floatBitsToUint(a)); return b * (-b * a + 2.0); }

vec3 rcasLoad(ivec2 p) {
    return texelFetch(MAIN_raw, clamp(p, ivec2(0), ivec2(MAIN_size) - 1), 0).rgb;
}

vec4 hook() {
    //    b
    //  d e f
    //    h
    ivec2 sp = ivec2(gl_FragCoord.xy);
    vec3 b = rcasLoad(sp + ivec2(0, -1));
    vec3 d = rcasLoad(sp + ivec2(-1, 0));
    vec3 e = rcasLoad(sp);
    vec3 f = rcasLoad(sp + ivec2(1, 0));
    vec3 h = rcasLoad(sp + ivec2(0, 1));
    vec3 mn4 = min(min(b, d), min(f, h));
    vec3 mx4 = max(max(b, d), max(f, h));
    vec2 peakC = vec2(1.0, -1.0 * 4.0);
    // guarded divisions: pure black / pure white must not produce NaN on GPUs without rcp(0) = inf
    vec3 hitMin = min(mn4, e) / max(4.0 * mx4, vec3(1.0e-5));
    vec3 hitMax = (peakC.x - max(mx4, e)) / min(4.0 * mn4 + peakC.y, vec3(-1.0e-5));
    vec3 lobeRGB = max(-hitMin, hitMax);
    float lobe = max(-FSR_RCAS_LIMIT, min(max(lobeRGB.r, max(lobeRGB.g, lobeRGB.b)), 0.0)) * sharpness;
    float rcpL = APrxMedRcp(4.0 * lobe + 1.0);
    vec3 pix = (lobe * b + lobe * d + lobe * h + lobe * f + e) * rcpL;
    return vec4(pix, 1.0);
}
