#version 150
#include "presence_common.glsl"

vec4 waveLight(vec2 q, float morph) {
    float idle = ShapeA.x, listen = ShapeA.y, think = ShapeA.z;
    float reply = ShapeB.x, error = ShapeB.y, reconnect = ShapeB.z;
    float t = Time;
    float closing = smoothstep(0.0, 0.5, morph);
    float scale = mix(1.0, HANDOFF_DOT / 0.40, closing);
    vec2 p = q / scale;
    float span = 0.91 - 0.32 * idle - 0.12 * error;
    float x = clamp(p.x / span, -1.0, 1.0);
    float taper = max(0.0, 1.0 - x * x);
    float gap = reconnect * (0.13 + 0.09 * sin(2.4 * t)) + error * 0.073
              - 0.24 * (1.0 - error - reconnect);
    float split = smoothstep(-0.09, 0.09, x);
    float syllable = 0.65 + 0.35 * sin(t * 3.8 - 2.0 * x);
    // All folds meet at the tips. Interpolate the spine, width and opening before shading.
    float spine = idle * 0.044 * sin(3.0 * x + 0.65 * t)
                + listen * 0.15 * cos(2.3 * x + 0.6 * sin(1.9 * t))
                + think * 0.13 * x
                + reply * 0.35 * syllable * sin(5.8 * x - 3.6 * t)
                + error * 0.23 * (split * 2.0 - 1.0)
                + reconnect * 0.13 * sin(2.8 * x + 1.7 * t);
    vec3 light = vec3(0.0);
    float density = 0.0;
    float aa = max(fwidth(p.y) * 0.68, 0.004);
    for (int i = 0; i < 3; ++i) {
        float f = float(i);
        float phase = 2.0944 * f;
        float arc = idle * 0.065 * sin(3.4 * x + phase + 0.6 * sin(t))
                  + listen * (0.19 + 0.08 * sin(1.8 * t)) * sin(3.3 * x + phase + 0.7 * sin(1.4 * t))
                  + think * 0.42 * sin(3.5 * x) * cos(phase + 1.7 * t)
                  + reply * 0.17 * cos(4.2 * x + phase - 3.1 * t)
                  + error * 0.055 * sin(2.0 * x + phase)
                  + reconnect * 0.12 * cos(3.0 * x + phase + t);
        float mid = taper * (spine + arc);
        float width = taper * (0.048 + 0.058 * listen + 0.040 * reply + 0.027 * think)
                    * (1.0 + 0.39 * sin(3.0 * x + phase)) + 0.014;
        float side = p.y - mid;
        float band = length(vec2(max(abs(p.x) - span, 0.0), side)) - width;
        band = max(band, gap - abs(p.x));
        float edge = mix(band, length(p) - 0.40, closing);
        float cover = 1.0 - smoothstep(-aa, aa, edge);
        float bloom = exp(-26.0 * max(edge, 0.0));
        float sheen = exp(-abs(side / width + 0.64) * 3.1);
        vec3 ink = i == 0 ? vec3(0.04, 0.87, 0.82)
                 : i == 1 ? vec3(0.30, 0.36, 1.0) : vec3(1.0, 0.19, 0.54);
        ink = mix(ink, mix(vec3(1.0, 0.18, 0.21), vec3(1.0, 0.60, 0.24), 0.5 * f), error);
        ink = mix(ink, mix(vec3(0.16, 0.54, 0.98), vec3(0.43, 0.99, 0.88), split), reconnect);
        float emission = cover * (0.65 + 0.60 * sheen) + 0.12 * bloom;
        light += emission * mix(ink, vec3(1.0), 0.24 * sheen);
        density += 1.75 * cover + 0.30 * bloom;
    }
    float alpha = 1.0 - exp(-density);
    vec3 rgb = 1.0 - exp(-1.42 * light / max(alpha, 0.001));
    return vec4(mix(rgb, vec3(1.0), closing), alpha);
}

void main() {
    vec2 q = texCoord0 * 2.0 - 1.0;
    float morph = clamp(Morph, 0.0, 1.0);
    vec4 color;
    if (morph >= 0.5) {
        color = loadingColorAt(q, morph);
    } else {
        color = waveLight(q, morph);
        if (morph > 0.36) color = mix(color, loadingColorAt(q, 0.5), smoothstep(0.36, 0.5, morph));
    }
    fragColor = overlay(color, q, Time * (0.7 + Speed * 0.3));
}
