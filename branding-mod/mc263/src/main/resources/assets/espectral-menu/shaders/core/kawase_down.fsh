#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D Sampler0;

layout(location = 0) in vec2 texCoord;
layout(location = 0) out vec4 fragColor;

void main() {
    vec2 hp = 1.0 / max(vec2(textureSize(Sampler0, 0)), vec2(1.0));
    vec2 uv = clamp(texCoord, hp * 0.5, vec2(1.0) - hp * 0.5);
    vec4 sum = texture(Sampler0, uv) * 4.0;
    sum += texture(Sampler0, clamp(uv - hp, hp * 0.5, vec2(1.0) - hp * 0.5));
    sum += texture(Sampler0, clamp(uv + hp, hp * 0.5, vec2(1.0) - hp * 0.5));
    sum += texture(Sampler0, clamp(uv + vec2(hp.x, -hp.y), hp * 0.5, vec2(1.0) - hp * 0.5));
    sum += texture(Sampler0, clamp(uv - vec2(hp.x, -hp.y), hp * 0.5, vec2(1.0) - hp * 0.5));
    fragColor = sum * 0.125;
}
