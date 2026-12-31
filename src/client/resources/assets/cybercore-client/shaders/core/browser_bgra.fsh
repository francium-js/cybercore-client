#version 330
#extension GL_ARB_separate_shader_objects : require

// Vanilla's core/position_tex_color with the sampled red and blue swapped: CEF paints BGRA, and
// MCEF uploads those bytes as they are into an RGBA8 texture.
layout(std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    mat4 TextureMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
};

uniform sampler2D Sampler0;

layout(location = 0) in vec2 texCoord0;
layout(location = 1) in vec4 vertexColor;

layout(location = 0) out vec4 fragColor;

void main() {
    vec4 color = texture(Sampler0, texCoord0).bgra * vertexColor;
    if (color.a == 0.0) {
        discard;
    }
    fragColor = color * ColorModulator;
}
