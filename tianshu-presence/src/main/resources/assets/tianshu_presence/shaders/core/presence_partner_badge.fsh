#version 150
uniform vec4 Geometry; // quad half-extent, centreline radius, stroke width (zero for a disc), coverage
uniform vec4 Ink;
in vec2 texCoord0;
out vec4 fragColor;

void main() {
    vec2 p = (2.0 * texCoord0 - 1.0) * Geometry.x;
    float radius = Geometry.y;
    float edge = length(p) - radius;
    if (Geometry.z > 0.0) {
        float sweep = Geometry.w * 6.28318530718;
        // Rotate the arc midpoint onto the symmetry axis and fold the two halves together.
        float halfSweep = sweep * 0.5;
        vec2 axis = vec2(sin(halfSweep), -cos(halfSweep));
        vec2 folded = vec2(abs(dot(p, vec2(-axis.y, axis.x))), dot(p, axis));
        vec2 cap = vec2(sin(halfSweep), cos(halfSweep));
        float distanceToArc = folded.x * cap.y > folded.y * cap.x
                ? length(folded - radius * cap) : abs(edge);
        edge = distanceToArc - Geometry.z * 0.5;
    }
    float pixel = max(length(dFdx(p)), length(dFdy(p)));
    float mask = clamp(0.5 - edge / max(pixel, 0.0001), 0.0, 1.0);
    fragColor = vec4(Ink.rgb, Ink.a * mask);
}
