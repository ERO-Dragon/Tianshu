#version 150
#include "presence_common.glsl"

const float TAU = 6.28318530718;

float rand(vec2 n) {
    return fract(sin(dot(n, vec2(12.9898, 4.1414))) * 43758.5453);
}

float noise(vec2 p) {
    vec2 ip = floor(p);
    vec2 u = fract(p);
    u = u * u * (3.0 - 2.0 * u);
    float res = mix(
            mix(rand(ip), rand(ip + vec2(1.0, 0.0)), u.x),
            mix(rand(ip + vec2(0.0, 1.0)), rand(ip + vec2(1.0, 1.0)), u.x),
            u.y);
    return res * res;
}

float fbm(vec2 p, int octaves) {
    float sum = 0.0;
    float weight = 0.0;
    float amplitude = 0.5;
    for (int index = 0; index < 4; index++) {
        if (index >= octaves) {
            break;
        }
        sum += amplitude * noise(p);
        weight += amplitude;
        amplitude *= 0.5;
        p *= 2.0;
    }
    return sum / weight;
}

vec3 palette(float t) {
    return 0.3 + 0.5 * cos(TAU * (vec3(1.0) * t + vec3(0.0, 0.8, 0.8)));
}

float luma(vec3 color) {
    return dot(color, vec3(0.299, 0.587, 0.114));
}

vec4 shellColor(vec2 q, float t, vec2 uv, float l) {
    float sm = (1.0 - smoothstep(0.98, 1.02, l));
    float depth = sm * l * l * l * 2.0;
    vec3 normal = normalize(vec3(uv.x, uv.y, 0.7 - depth));
    float nx = fbm(uv * 2.0 + t * 0.4 + 25.69, 4);
    float ny = fbm(uv * 2.0 + t * 0.4 + 86.31, 4);
    float n = fbm(uv * 3.0 + 2.0 * vec2(nx, ny), 3);

    vec3 color = vec3(n * 0.5 + 0.25);
    float angle = atan(uv.y, uv.x) / TAU + t * 0.1;
    color *= palette(angle);
    color *= 2.0;

    vec3 tint = abs(color);
    vec3 lit = color * depth;
    lit += (lit * 0.5 + vec3(1.0) - luma(lit))
            * vec3(max(0.0, pow(dot(normal, vec3(0.0, 0.0, -1.0)), 5.0) * 3.0));
    lit += 1.5 * smoothstep(0.6, 1.0, fbm(normal.xy * 3.0 / (1.0 + normal.z), 2)) * depth;
    color = lit + color * pow(
            (smoothstep(0.98, 1.0, l) - pow(max(0.0, length(uv) - 1.0), 0.2)) * 2.0,
            4.0);

    float shell = fbm(normalize(uv) * 2.0 + t, 2) + 0.1;
    vec2 inner = uv * (shell + 0.1) * 0.5;
    vec3 sparkle = normalize(tint + 0.0001) + 0.1;
    float sparkleDepth = 0.2 + pow(smoothstep(0.0, 1.5, sqrt(dot(inner, inner))) * 48.0, 0.25);
    sparkleDepth *= sparkleDepth * sparkleDepth * sparkleDepth;
    sparkleDepth = 1.0 / sparkleDepth;
    sparkle *= sparkleDepth;
    color += sparkle * sparkle * sm * smoothstep(0.7, 1.0, sparkleDepth);
    color += abs(normal) * (1.0 - depth) * sm * 0.25;
    color = max(color, vec3(0.0));

    float gain = 0.6 + 0.9 * Intensity;
    float reveal = 1.0 - smoothstep(1.04, 1.36, length(q));
    float alpha = clamp(luma(color) * gain * 1.35, 0.0, 1.0)
            * (1.0 - smoothstep(1.35, 1.75, length(uv))) * reveal;
    return vec4(color * gain * (1.0 + 0.08 * ShapeA.y), alpha * Opacity);
}

// All six states deform one aurora boundary. Positive values are outside the inner light.
float auroraField(vec2 p, float angle, float r, float t) {
    float ripple = 0.051 * sin(3.0 * angle - 2.2 * t) + 0.030 * sin(5.0 * angle + 1.6 * t);
    float speech = sin(1.9 * t - 4.8 * p.x);
    float fault = p.x + 0.32 * p.y + 0.042 * sin(11.0 * p.y);
    float gap = 0.042 + 0.018 * sin(t * 2.4);
    float split = max(r - 0.48, gap - abs(fault));
    float seek = 0.5 + 0.5 * cos(t * 2.2);
    vec2 lobes = vec2(abs(p.x) - (0.15 + 0.21 * seek), p.y);
    return ShapeA.x * (r - 0.295)
         + ShapeA.y * (r - 0.49 - ripple)
         + ShapeA.z * (r - 0.25)
         + ShapeB.x * (length(vec2(p.x * 0.79, (p.y - 0.12 * speech) * 1.24)) - 0.46)
         + ShapeB.y * split
         + ShapeB.z * (length(lobes) - (0.225 + 0.055 * (1.0 - seek)));
}

vec4 auroraOrb(vec2 q, float morph) {
    float collapse = smoothstep(0.0, 0.5, morph);
    float shellRadius = mix(0.78, HANDOFF_DOT, collapse);
    vec2 p = q / shellRadius;
    float r = length(p);
    float aa = max(0.002, 0.6 * fwidth(p.x));
    if (r > 1.0 + aa) return vec4(0.0);
    float angle = atan(p.y, p.x + 0.00001);
    float t = Time;
    float depth = sqrt(max(0.0, 1.0 - r * r));
    float edge = auroraField(p, angle, r, t);

    // Preset one's fluid shell lives in the outer annulus. A translucent film continues across the core.
    float fresnel = pow(1.0 - depth, 1.6);
    float filmPhase = dot(p, vec2(0.28, 0.15)) + 0.30 * depth;
    vec3 film = 0.64 + 0.30 * cos(TAU * (filmPhase + vec3(0.0, 0.28, 0.53)));
    vec4 shell = vec4(mix(vec3(0.19, 0.31, 0.43), film, 0.78), 0.045 + 0.55 * fresnel);
    if (r > 0.64) {
        vec4 reference = shellColor(q, 0.22 * sin(t * 0.32), p, dot(p, p));
        reference.a *= 0.15 * smoothstep(0.70, 0.94, r);
        shell = over(reference, shell);
    }
    vec3 tint = ShapeA.x * vec3(0.25, 0.81, 0.91)
              + ShapeA.y * vec3(0.26, 0.91, 0.79)
              + ShapeA.z * vec3(0.57, 0.42, 1.00)
              + ShapeB.x * vec3(1.00, 0.60, 0.34)
              + ShapeB.y * vec3(1.00, 0.22, 0.28)
              + ShapeB.z * vec3(0.32, 0.66, 1.00);

    // One wide reflection sweeps across the curved membrane.
    float latitude = p.y + 0.32 * p.x + 0.23 * depth;
    latitude += ShapeA.y * 0.11 * sin(t * 1.4 + 2.2 * p.x);
    float thread = exp(-8.0 * latitude * latitude);
    float voice = 0.5 + 0.5 * cos(8.0 * p.x + 1.2 * p.y - t * 3.2);
    thread = mix(thread, voice, ShapeB.x * 0.78);
    float body = 1.0 - smoothstep(-aa, aa, edge);
    float rim = exp(-20.0 * abs(edge));
    vec3 interference = 0.67 + 0.31 * cos(TAU * (latitude * 0.64 + vec3(0.04, 0.58, 0.76)));
    vec3 aurora = mix(tint * 0.58, tint, thread);
    aurora = mix(aurora, interference, ShapeA.y * (0.24 + 0.48 * rim));
    aurora = mix(aurora, vec3(0.96, 1.0, 1.0), 0.55 * rim + 0.20 * thread);
    vec4 core = vec4(aurora, clamp(body * (0.48 + 0.32 * thread) + 0.35 * rim, 0.0, 1.0));
    float scatter = 0.12 * exp(-8.0 * max(edge, 0.0));
    shell = over(vec4(tint, scatter), shell);
    if (ShapeA.z > 0.0) {
        // A broad luminous curtain folds behind the seed. Light travels outward along its hem.
        vec2 sheet = vec2(dot(p, vec2(0.89, -0.46)), dot(p, vec2(0.46, 0.89)));
        float hem = 0.15 * sin(4.1 * sheet.x - 1.25 * t) + 0.12 * sin(2.0 * sheet.x + 0.81 * t);
        float height = sheet.y - hem + 0.08;
        float extent = 1.0 - smoothstep(0.64, 0.95, r);
        float crest = exp(-110.0 * height * height);
        float veil = exp(-10.0 * height * height) * smoothstep(-0.23, 0.08, height);
        float travel = 0.5 + 0.5 * cos(7.5 * abs(sheet.x) - 2.7 * t);
        vec3 silk = mix(vec3(0.54, 0.34, 0.95), vec3(0.40, 0.95, 0.90),
                        smoothstep(-0.36, 0.42, sheet.x + 0.18 * sin(t)));
        float light = extent * (0.47 + 0.41 * travel) * (0.75 * crest + 0.55 * veil);
        shell = over(vec4(mix(silk, vec3(1.0), 0.27 * crest), light * ShapeA.z), shell);
    }
    vec4 color = over(core, shell);
    // The front and back interfaces catch the light at different radii. Split the highlight
    // by wavelength only along these arcs so the clear opening still transmits the scene.
    float facing = -0.68 * p.x - 0.73 * p.y;
    float arcs = smoothstep(0.40, 0.93, facing) + 0.78 * smoothstep(0.46, 0.95, -facing);
    vec3 rimOffset = (r - vec3(0.926, 0.949, 0.968)) / max(0.022, aa);
    vec3 spectrum = exp(-rimOffset * rimOffset);
    float peak = max(max(spectrum.r, spectrum.g), spectrum.b);
    color = over(vec4(mix(vec3(1.0), spectrum / max(peak, 0.001), 0.68), 0.90 * arcs * peak), color);
    float reflection = exp(-70.0 * abs(r - 0.79)) * smoothstep(0.48, 0.74, facing);
    color = over(vec4(vec3(0.84, 0.95, 1.0), 0.58 * reflection), color);
    color.rgb = mix(color.rgb, vec3(1.0), collapse * collapse);
    color.a = mix(color.a, 1.0, collapse * collapse) * (1.0 - smoothstep(1.0 - aa, 1.0 + aa, r));
    return color;
}

void main() {
    vec2 q = texCoord0 * 2.0 - 1.0;
    float morph = clamp(Morph, 0.0, 1.0);
    vec4 color;
    if (morph >= 0.5) {
        color = loadingColorAt(q, morph);
    } else {
        color = auroraOrb(q, morph);
        // Match the luminous finish of the shared dot as both contours meet.
        if (morph > 0.36) {
            float radius = mix(0.78, HANDOFF_DOT, smoothstep(0.0, 0.5, morph));
            color = mix(color, loadingColorAt(q * HANDOFF_DOT / radius, 0.5), smoothstep(0.36, 0.5, morph));
        }
    }
    fragColor = overlay(color, q, Time * (0.65 + Speed * 0.35));
}
