#version 150
#include "presence_common.glsl"

vec2 turn(vec2 p, float angle) {
    float c = cos(angle), s = sin(angle);
    return mat2(c, s, -s, c) * p;
}

// Shade the fused contour with a translucent interior and a narrow reflective lip.
vec4 glass(float edge, vec3 ink, vec2 p, float aa) {
    float coverage = 1.0 - smoothstep(-aa, aa, edge);
    float rim = 1.0 - smoothstep(0.0, max(0.095, 2.0 * aa), abs(edge + aa));
    float light = clamp(0.58 - 0.55 * p.y - 0.35 * p.x, 0.0, 1.0);
    float reflection = exp(-14.0 * abs(p.y + 0.40 * p.x + 0.18));
    float bodyAlpha = coverage * clamp(0.36 + 0.52 * rim + 0.20 * reflection, 0.0, 1.0);
    float halo = (1.0 - coverage) * 0.13 * exp(-23.0 * max(edge, 0.0));
    vec3 body = mix(ink, vec3(0.96, 0.99, 1.0), 0.13 * light + 0.60 * rim * light + 0.24 * reflection);
    return vec4(body * bodyAlpha + ink * halo, bodyAlpha + halo);
}

vec4 quietPearl(vec2 p, float t) {
    float radius = 0.32 + 0.022 * sin(t * 1.25);
    return vec4(vec3(0.34, 0.69, 0.80), length(p) - radius);
}

vec4 listening(vec2 p, float t) {
    float breath = 0.5 + 0.5 * sin(t * 2.3);
    // A floating receiver above two cupped wavefronts. The open top reads at HUD scale.
    vec2 wave = p + vec2(0.0, 0.22);
    float radius = 0.64 - 0.065 * breath;
    float r = length(wave);
    float arcs = min(abs(r - radius) - 0.052, abs(r - radius * 0.56) - 0.045);
    arcs = max(arcs, 0.27 * abs(wave.x) - wave.y);
    float core = length(wave) - (0.135 + 0.028 * breath);
    return vec4(0.10, 0.90, 0.73, min(core, arcs));
}

// Perspective around each ring's diameter. A bead traces its orbit through the turn.
float orbit(vec2 p, float radius, float tilt, float phase) {
    float projection = cos(tilt);
    vec2 axes = radius * vec2(1.0, max(abs(projection), 0.13));
    vec2 scaled = p / axes;
    float radial = length(scaled);
    float edge = (radial - 1.0) * radial / max(length(scaled / axes), 0.001);
    if (radial < 0.01) edge = -axes.y;
    float ribbon = abs(edge) - 0.044;
    vec2 bead = radius * vec2(cos(phase), sin(phase) * projection);
    return min(ribbon, length(p - bead) - (0.069 + 0.018 * sin(phase) * sin(tilt)));
}

vec4 thinking(vec2 p, float t) {
    vec2 a = turn(p, 0.48 + 0.16 * sin(t * 0.77));
    vec2 b = turn(p, -0.93 + 0.21 * cos(t * 0.61));
    float outer = orbit(a, 0.66, 1.22 + 0.68 * sin(t * 1.65), t * 2.35);
    float inner = orbit(b, 0.48, 1.05 + 0.75 * cos(t * 2.05), -t * 2.85 + 1.4);
    float core = length(p) - (0.093 + 0.012 * sin(t * 2.1));
    vec3 ink = mix(vec3(0.57, 0.36, 0.96), vec3(0.35, 0.79, 1.0),
                   smoothstep(-0.08, 0.08, outer - inner));
    return vec4(ink, min(core, min(outer, inner)));
}

vec4 replying(vec2 p, float t) {
    float distanceToEdge = 2.0;
    for (int i = -2; i <= 2; ++i) {
        float lane = float(i);
        float accent = 0.5 + 0.5 * sin(t * 5.1 - lane * 1.25);
        float height = (0.19 + 0.32 * accent) * (1.0 - 0.24 * abs(lane));
        vec2 bar = vec2(p.x - lane * 0.25, max(0.0, abs(p.y) - height));
        distanceToEdge = min(distanceToEdge, length(bar) - 0.079);
    }
    float light = 0.5 + 0.5 * sin(t * 5.1 - p.x * 5.0);
    vec3 ink = mix(vec3(1.0, 0.47, 0.24), vec3(1.0, 0.83, 0.38), light);
    return vec4(ink, distanceToEdge);
}

vec4 fractured(vec2 p, float t) {
    // The fault stays visible even when the slow aftershock is at rest.
    float side = p.x - 0.38 * p.y;
    float gap = 0.082 + 0.025 * pow(0.5 + 0.5 * cos(t * 2.2), 4.0);
    vec2 offset = vec2(gap, -0.075);
    vec2 a = abs(p - offset), b = abs(p + offset);
    float right = max((a.x + a.y - 0.58) * 0.7071, gap - side);
    float left = max((b.x + b.y - 0.58) * 0.7071, gap + side);
    return vec4(0.98, 0.16, 0.27, min(left, right));
}

vec4 reconnecting(vec2 p, float t) {
    // Open ends repeatedly approach one another. The travelling spark spans the channel.
    float seek = 0.5 + 0.5 * cos(t * 2.2);
    float gap = 0.15 + 0.12 * seek;
    vec2 arc = vec2(abs(p.x) - gap, p.y);
    float brackets = max(abs(length(arc) - 0.43) - 0.055, 0.12 - arc.x);
    vec2 spark = p - vec2((gap + 0.10) * sin(t * 2.2), 0.0);
    return vec4(0.23, 0.57, 1.0, min(brackets, length(spark) - 0.078));
}

// Each sample carries its pigment in rgb and its signed edge distance in w.
// The same weight vector survives a retarget, including any partially fused shapes.
vec4 shapeField(vec2 p) {
    vec4 field = vec4(0.0);
    if (ShapeA.x > 0.0) field += ShapeA.x * quietPearl(p, Time);
    if (ShapeA.y > 0.0) field += ShapeA.y * listening(p, Time);
    if (ShapeA.z > 0.0) field += ShapeA.z * thinking(p, Time);
    if (ShapeB.x > 0.0) field += ShapeB.x * replying(p, Time);
    if (ShapeB.y > 0.0) field += ShapeB.y * fractured(p, Time);
    if (ShapeB.z > 0.0) field += ShapeB.z * reconnecting(p, Time);

    // Allow thin, separated strokes to join before opening into the destination outline.
    // Zero at every settled state, continuous when a third state interrupts the morph.
    float purity = dot(ShapeA, ShapeA) + dot(ShapeB, ShapeB);
    field.w -= 0.22 * (1.0 - purity);
    return field;
}

void main() {
    vec2 q = texCoord0 * 2.0 - 1.0;
    float morph = clamp(Morph, 0.0, 1.0);
    vec4 color;
    if (morph >= 0.5) {
        color = loadingColorAt(q, morph);
    } else {
        float collapse = smoothstep(0.0, 0.5, morph);
        float scale = mix(1.0, HANDOFF_DOT / 0.6, collapse);
        vec2 p = q / scale;
        vec4 field = shapeField(p);
        float edge = mix(field.w, length(p) - 0.6, collapse);
        float aa = max(0.002, fwidth(p.x) * 0.55);
        vec3 ink = mix(field.rgb, vec3(1.0), collapse);
        vec4 layer = glass(edge, ink, p, aa);
        vec2 highlight = p + vec2(0.105, 0.12);
        float glint = ShapeA.x * (1.0 - collapse) * exp(-64.0 * dot(highlight, highlight));
        layer.rgb = mix(layer.rgb, layer.aaa, 0.75 * glint);
        color = vec4(layer.rgb / max(layer.a, 0.0001), layer.a * Opacity);

        // Apply the loading dot's luminous finish to this same contour. At the handoff
        // the radial remap becomes the identity, including the six-dot shader's soft edge.
        if (morph > 0.35) {
            float radius = max(0.0, HANDOFF_DOT + scale * edge);
            vec2 radial = q / max(length(q), 0.00001);
            vec4 finish = loadingColorAt(radial * radius, 0.5);
            color = mix(color, finish, smoothstep(0.35, 0.5, morph));
        }
    }
    fragColor = overlay(color, q, Time * (0.65 + Speed * 0.35));
}
