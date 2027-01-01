#version 330
#extension GL_ARB_separate_shader_objects : require

layout(std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    mat4 TextureMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
};
layout(std140) uniform Projection {
    mat4 ProjMat;
};

layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;
layout(location = 2) in vec2 UV0;
layout(location = 3) in ivec2 UV1;
layout(location = 4) in ivec2 UV2;
layout(location = 5) in vec2 UV3;
layout(location = 6) in vec4 Normal;
layout(location = 7) in float LineWidth;

layout(location = 0) out vec2 vLocalPx;
layout(location = 1) out vec2 vHalfSize;
layout(location = 2) out vec4 vParams;
layout(location = 3) out vec4 vTint;
layout(location = 4) out vec4 vRim;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    vLocalPx = UV0;
    vHalfSize = vec2(UV1) * 0.25;
    vParams = vec4(float(UV2.x) * 0.0625, float(UV2.y) * 0.0625, UV3.x, UV3.y);
    vTint = Color;
    vRim = vec4(Normal.rgb * 0.5 + 0.5, clamp(LineWidth, 0.0, 1.0));
}
