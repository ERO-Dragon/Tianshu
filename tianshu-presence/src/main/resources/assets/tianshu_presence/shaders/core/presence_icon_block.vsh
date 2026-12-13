#version 150

// The vertex stage a 1.21.6-and-later platform draws: the layer hands over a square that already covers its own
// render target, so the position needs no matrices — only the texture coordinate the chip shapes are read from.

in vec3 Position;
in vec2 UV0;

out vec2 texCoord0;

void main() {
    gl_Position = vec4(Position.xy, 0.0, 1.0);
    texCoord0 = UV0;
}
