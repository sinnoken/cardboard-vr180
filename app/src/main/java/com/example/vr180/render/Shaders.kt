package com.example.vr180.render

/**
 * Single pass: each screen pixel
 *   screen coords → tan angle relative to lens center → lens distortion correction → gaze direction → head rotation → sample.
 * No intermediate framebuffer is needed; the 8K video texture is sampled only once here.
 * Distortion formula is the same as the Cardboard SDK: t_scene = t_screen · (1 + k1·r² + k2·r⁴).
 */
object Shaders {
    const val VERTEX = """#version 300 es
layout(location = 0) in vec2 aPos;
void main() { gl_Position = vec4(aPos, 0.0, 1.0); }
"""

    const val FRAGMENT = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;

uniform samplerExternalOES uVideo;
uniform sampler2D uUi;
uniform mat4 uTexMatrix;
uniform mat3 uWorldFromEye;     // head rotation (incl. recenter and drift compensation)
uniform mat3 uContentFromEye;   // plus scene calibration and per-eye correction
uniform vec2 uLensCenter;       // viewport pixel coordinates
uniform float uPxPerTan;
uniform vec2 uK;                // k1, k2
uniform float uMaxTan;
uniform float uVideoOffset;     // 0.0 = left half, 0.5 = right half
uniform int uEye;               // 0 left eye, 1 right eye
uniform int uMode;              // 0 video, 1 grid wall, 2 IPD alignment chart, 3 center chart
uniform bool uHasVideo;
uniform bool uGuide;            // horizontal guide line
uniform bool uUiOn;
uniform vec3 uUiF;
uniform vec3 uUiR;
uniform vec3 uUiU;
uniform vec2 uUiHalf;
uniform float uVideoGain;        // fades video dim on switch, then back up (0..1)
uniform float uVideoZoom;        // 1.0 = default; bounds keep the source within its 180° eye region
uniform int uLayout;             // 0 VR180 hemisphere, 1 theater (flat), 2 theater (side-by-side 3D)
uniform vec2 uScreenHalf;        // theater screen half width/height (tan angle; screen is straight ahead after recenter)

out vec4 fragColor;
const float PI = 3.14159265;

// Anti-aliased lines in pixel units: coord is on the line where it is an integer
float gridLine(float coord, float widthPx) {
    float d = abs(fract(coord + 0.5) - 0.5);
    float w = max(fwidth(coord), 1e-5) * widthPx;
    return 1.0 - smoothstep(0.5 * w, 1.5 * w, d);
}

float band(float v, float widthPx) {
    float w = max(fwidth(v), 1e-5) * widthPx;
    return 1.0 - smoothstep(0.5 * w, 1.5 * w, abs(v));
}

void main() {
    vec2 t = (gl_FragCoord.xy - uLensCenter) / uPxPerTan;
    float r2 = dot(t, t);
    vec2 te = t * (1.0 + uK.x * r2 + uK.y * r2 * r2);
    bool inside = max(abs(te.x), abs(te.y)) <= uMaxTan;

    vec3 eyeDir = normalize(vec3(te, -1.0));
    vec3 w = uWorldFromEye * eyeDir;
    vec3 col = vec3(0.0);

        // uMode, uGuide, and uUiOn are uniforms: branches on them are uniform control flow,
        // so the branches can still use fwidth and implicit-derivative sampling. Each mode computes only what it needs; video mode does not pay for the test pattern.
    if (uMode == 0 && uLayout != 0) {
                // Theater mode: a screen on the z=-1 plane straight ahead (at infinity, both eyes see the same spot); the rest is a dark background
        col = vec3(0.03);
        float front = -w.z;
        if (uHasVideo && front > 0.0) {
            vec2 p = w.xy / front / uScreenHalf;
            if (abs(p.x) <= 1.0 && abs(p.y) <= 1.0) {
                float u = p.x * 0.5 + 0.5;
                if (uLayout == 2) u = uVideoOffset + u * 0.5;
                vec2 uv = vec2(u, p.y * 0.5 + 0.5);
                col = texture(uVideo, (uTexMatrix * vec4(uv, 0.0, 1.0)).xy).rgb * uVideoGain;
            }
        }
    } else if (uMode == 0) {
        vec3 c = uContentFromEye * eyeDir;
        float lon = atan(c.x, -c.z);
        float lat = asin(clamp(c.y, -1.0, 1.0));
        float videoLon = lon / uVideoZoom;
        float videoLat = lat / uVideoZoom;
        if (uHasVideo && abs(videoLon) <= 0.5 * PI && abs(videoLat) <= 0.5 * PI) {
            vec2 uv = vec2(uVideoOffset + (videoLon / PI + 0.5) * 0.5, videoLat / PI + 0.5);
            col = texture(uVideo, (uTexMatrix * vec4(uv, 0.0, 1.0)).xy).rgb * uVideoGain;
        }
        if (uGuide) {
            float horizon = band(asin(clamp(w.y, -1.0, 1.0)), 2.5);
            col = mix(col, vec3(1.0, 0.25, 0.2), horizon * 0.8);
        }
    } else if (uMode == 1) {
                // Grid wall: lines must look straight after the correct distortion, and must stay fixed when the head turns
        float front = -w.z;
        vec2 plane = w.xy / max(front, 0.05);           // coords on the z=-1 plane straight ahead
        float ax = atan(w.x, -w.z);
        float horizon = band(asin(clamp(w.y, -1.0, 1.0)), 2.5);
        float gridA = max(gridLine(plane.x * 4.0, 1.6), gridLine(plane.y * 4.0, 1.6));
        float gridB = max(gridLine(plane.x * 20.0, 1.0), gridLine(plane.y * 20.0, 1.0));
        float centerV = band(ax, 2.5) * step(0.0, front);
        if (front > 0.05) {
            col = vec3(0.10);
            col = mix(col, vec3(0.35), gridB * 0.6);
            col = mix(col, vec3(0.92), gridA);
            col = mix(col, vec3(0.2, 0.9, 0.3), centerV);
        } else {
            col = vec3(0.04);
        }
        col = mix(col, vec3(1.0, 0.25, 0.2), horizon);
    } else if (uMode == 3) {
                // Center chart (fixed to the screen, not the head): the circle center must sit at the lens center, and the frame must be cut equally on all four sides by the lens edge
        float cRings = gridLine(length(te) * 10.0, 1.5);
        float cCross = max(band(te.x, 2.5), band(te.y, 2.5));
        float cEdge = band(max(abs(te.x), abs(te.y)) - uMaxTan * 0.97, 4.0);
        col = vec3(0.06);
        col = mix(col, vec3(0.55), cRings);
        col = mix(col, vec3(0.2, 0.9, 0.3), cCross);
        col = mix(col, vec3(1.0, 0.8, 0.2), cEdge);
    } else {
                // IPD alignment chart (nonius): the left eye sees only the top and left halves of the cross, the right eye only the bottom and right halves.
                // When the lens spacing is correct, the two halves join into one full cross at infinity.
        float front = -w.z;
        vec2 plane = w.xy / max(front, 0.05);
        float ax = atan(w.x, -w.z);
        float ay = asin(clamp(w.y, -1.0, 1.0));
        float gridA = max(gridLine(plane.x * 4.0, 1.6), gridLine(plane.y * 4.0, 1.6));
        float lineAx = band(ax, 3.0);
        float lineAy = band(ay, 3.0);
        float ring = band(length(vec2(ax, ay)) - 0.30, 2.5);
        col = vec3(0.08);
        col = mix(col, vec3(0.25), gridA * 0.5);
        col = mix(col, vec3(0.9, 0.9, 0.3), ring);      // fusion reference ring, visible to both eyes
        float vSeg = (uEye == 0) ? step(0.015, ay) * step(ay, 0.22)
                                 : step(-0.22, ay) * step(ay, -0.015);
        float hSeg = (uEye == 0) ? step(-0.22, ax) * step(ax, -0.015)
                                 : step(0.015, ax) * step(ax, 0.22);
        col = mix(col, vec3(1.0), lineAx * vSeg);
        col = mix(col, vec3(1.0), lineAy * hSeg);
    }

        // ---- Menu panel (world-fixed; added with premultiplied alpha) and gaze reticle: not computed or sampled while the menu is closed ----
    if (uUiOn) {
        float df = dot(w, uUiF);
        vec3 qp = w / max(df, 1e-3);
        vec2 pl = vec2(dot(qp, uUiR), dot(qp, uUiU)) / uUiHalf;
        vec4 ui = texture(uUi, vec2(pl.x * 0.5 + 0.5, 0.5 - pl.y * 0.5));
        if (df > 0.0 && abs(pl.x) <= 1.0 && abs(pl.y) <= 1.0) {
            col = col * (1.0 - ui.a) + ui.rgb;
        }
        float rr = length(te);
        if (rr < 0.007) col = vec3(1.0);
        else if (rr < 0.011) col = vec3(0.0);
    }

    if (!inside) col = vec3(0.0);
    fragColor = vec4(col, 1.0);
}
"""
}
