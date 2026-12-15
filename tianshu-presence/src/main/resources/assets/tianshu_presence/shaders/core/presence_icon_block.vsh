#version 330
#extension GL_ARB_separate_shader_objects : require

// The vertex stage for 26.3 and later, which compiles GLSL to SPIR-V: every stage input and output has to name
// its location, and separate-shader-objects has to be on. The stage itself still does nothing but hand the
// attribute straight through — the layer gives it a square that already covers its own render target, so the
// position needs no matrices, only the texture coordinate the chip shapes are read from.

layout(location = 0) in vec3 Position;
layout(location = 1) in vec2 UV0;

layout(location = 0) out vec2 texCoord0;

void main() {
    gl_Position = vec4(Position.xy, 0.0, 1.0);
    texCoord0 = UV0;
}
