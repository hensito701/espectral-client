#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D Sampler0;

layout(location = 0) in vec2 texCoord;
layout(location = 0) out vec4 fragColor;

void main() {
    vec2 hp = 0.75 / max(vec2(textureSize(Sampler0, 0)), vec2(1.0));
    vec2 lo = hp * 0.5;
    vec2 hi = vec2(1.0) - lo;
    vec2 uv = clamp(texCoord, lo, hi);
    vec4 sum = vec4(0.0);
    sum += texture(Sampler0, clamp(uv + vec2(-hp.x * 2.0, 0.0), lo, hi));
    sum += texture(Sampler0, clamp(uv + vec2(-hp.x, hp.y), lo, hi)) * 2.0;
    sum += texture(Sampler0, clamp(uv + vec2(0.0, hp.y * 2.0), lo, hi));
    sum += texture(Sampler0, clamp(uv + vec2(hp.x, hp.y), lo, hi)) * 2.0;
    sum += texture(Sampler0, clamp(uv + vec2(hp.x * 2.0, 0.0), lo, hi));
    sum += texture(Sampler0, clamp(uv + vec2(hp.x, -hp.y), lo, hi)) * 2.0;
    sum += texture(Sampler0, clamp(uv + vec2(0.0, -hp.y * 2.0), lo, hi));
    sum += texture(Sampler0, clamp(uv + vec2(-hp.x, -hp.y), lo, hi)) * 2.0;
    fragColor = sum / 12.0;
}
