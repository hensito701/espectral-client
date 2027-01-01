#version 330
#extension GL_ARB_separate_shader_objects : require

layout(std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    mat4 TextureMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
};
layout(std140) uniform Globals {
    ivec3 CameraBlockPos;
    float GlintAlpha;
    vec3 CameraOffset;
    float GameTime;
    vec2 ScreenSize;
    int MenuBlurRadius;
    int UseRgss;
};

uniform sampler2D Sampler0;
uniform sampler2D Sampler1;

layout(location = 0) in vec2 vLocalPx;
layout(location = 1) in vec2 vHalfSize;
layout(location = 2) in vec4 vParams;
layout(location = 3) in vec4 vTint;
layout(location = 4) in vec4 vRim;

layout(location = 0) out vec4 fragColor;

float sdRoundedBox(vec2 p, vec2 b, float r) {
    vec2 q = abs(p) - b + vec2(r);
    return length(max(q, vec2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}

vec2 roundedBoxNormal(vec2 p, vec2 b, float r) {
    vec2 q = abs(p) - b + vec2(r);
    vec2 m = max(q, vec2(0.0));
    float ml = length(m);
    vec2 g;
    if (ml > 1e-4) {
        g = m / ml;
    } else if (q.x > q.y) {
        g = vec2(1.0, 0.0);
    } else {
        g = vec2(0.0, 1.0);
    }
    return g * vec2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);
}

vec3 adjustSaturation(vec3 c, float sat) {
    float luma = dot(c, vec3(0.2126, 0.7152, 0.0722));
    return mix(vec3(luma), c, sat);
}

void main() {
    // Overall panel fade derived from caller-baked tint/rim alphas so normal
    // translucent glass tints (0.26..0.54) stay solid while fading buttons
    // smoothly attenuate body, refraction, blur, rim, and drop shadow.
    float panelOpacity = clamp(vTint.a * 2.6 + vRim.a * 0.5, 0.0, 1.0);
    if (panelOpacity <= 0.002) {
        discard;
    }

    float minHalf = max(min(vHalfSize.x, vHalfSize.y), 1.0);
    float radius = clamp(vParams.x, 0.0, minHalf * 0.92);
    float refractPx = max(vParams.y, 0.0) * panelOpacity;
    float blurMix = clamp(vParams.z, 0.0, 1.0) * panelOpacity;
    float dispPx = max(vParams.w, 0.0) * panelOpacity;

    float dist = sdRoundedBox(vLocalPx, vHalfSize, radius);

    // Subtle soft drop shadow outside the rounded silhouette (fades cleanly inside SHADOW_PAD=4.5).
    float shadowAlpha = 0.0;
    if (dist > 0.0) {
        shadowAlpha = exp(-dist * 0.85) * 0.28 * (1.0 - smoothstep(2.4, 4.0, dist));
    }

    float innerMask = 1.0 - smoothstep(-0.75, 0.75, dist);
    if (innerMask <= 0.002 && shadowAlpha <= 0.002) {
        discard;
    }

    vec2 screenUv = gl_FragCoord.xy / max(ScreenSize, vec2(1.0));
    vec2 halfTexel = 0.5 / max(ScreenSize, vec2(1.0));
    vec2 uvMax = vec2(1.0) - halfTexel;

    vec2 normal = roundedBoxNormal(vLocalPx, vHalfSize, radius);

    // Glass bezel lens curve: strong curved refraction near the border, calm readable interior.
    float bezel = clamp(minHalf * 0.92, 6.0, 26.0);
    float t = clamp(-dist / bezel, 0.0, 1.0);
    float lens = pow(1.0 - t, 1.85);
    float edgeBand = 1.0 - smoothstep(0.0, bezel * 0.85, -dist);

    // Screen-space derivative Jacobian maps local-pixel normal to texture UV direction
    // identically across OpenGL, Vulkan, GUI scales, and viewport Y conventions.
    vec2 dxLocal = dFdx(vLocalPx);
    vec2 dyLocal = dFdy(vLocalPx);
    vec2 dxUv = dFdx(screenUv);
    vec2 dyUv = dFdy(screenUv);
    float det = dxLocal.x * dyLocal.y - dyLocal.x * dxLocal.y;

    vec2 uvOffset = vec2(0.0);
    vec2 uvDisp = vec2(0.0);
    if (abs(det) > 1e-6) {
        float invDet = 1.0 / det;
        vec2 col0 = (dxUv * dyLocal.y - dyUv * dxLocal.y) * invDet;
        vec2 col1 = (dyUv * dxLocal.x - dxUv * dyLocal.x) * invDet;
        vec2 nUv = col0 * normal.x + col1 * normal.y;
        uvOffset = -nUv * (lens * refractPx);
        uvDisp = -nUv * (lens * dispPx);
    }

    vec2 uvR = clamp(screenUv + uvOffset + uvDisp, halfTexel, uvMax);
    vec2 uvG = clamp(screenUv + uvOffset, halfTexel, uvMax);
    vec2 uvB = clamp(screenUv + uvOffset - uvDisp, halfTexel, uvMax);

    vec3 sharpColor = vec3(
        texture(Sampler0, uvR).r,
        texture(Sampler0, uvG).g,
        texture(Sampler0, uvB).b
    );

    vec3 blurR = texture(Sampler1, uvR).rgb;
    vec3 blurG = texture(Sampler1, uvG).rgb;
    vec3 blurB = texture(Sampler1, uvB).rgb;
    vec3 blurColor = vec3(blurR.r, blurG.g, blurB.b);

    // Keep the outer bevel crystal-sharp so refraction bends world edges visibly,
    // while softly frosting the interior behind HUD text.
    float localBlur = blurMix * (1.0 - edgeBand * 0.85);
    vec3 glass = mix(sharpColor, blurColor, localBlur);

    // Subtle saturation boost gives real optical glass depth.
    glass = adjustSaturation(glass, 1.24);

    // Dark glass tint for legibility across bright sky and dark caves.
    glass = mix(glass, vTint.rgb, vTint.a);

    // Soft top-to-bottom internal sheen.
    float topSheen = pow(clamp(0.5 - vLocalPx.y / max(vHalfSize.y * 2.0, 1.0), 0.0, 1.0), 2.4);
    glass += vec3(0.055) * topSheen;

    // Directional Fresnel bevel catchlight + faint prismatic dispersion glow.
    vec2 lightDir = normalize(vec2(-0.62, -0.78));
    float keySpec = pow(max(dot(normal, lightDir), 0.0), 2.8);
    float rimBounce = pow(max(dot(normal, -lightDir), 0.0), 2.8);
    float specWeight = keySpec * 0.78 + rimBounce * 0.44 + 0.08;

    float bevelW = min(7.5, minHalf * 0.55);
    float innerBevel = smoothstep(-bevelW, -0.9, dist) * smoothstep(0.2, -1.0, dist);
    vec3 prism = mix(vec3(0.66, 0.86, 1.0), vec3(1.0, 0.82, 0.72), clamp(normal.x * 0.5 + 0.5, 0.0, 1.0));
    glass += prism * innerBevel * (0.14 + 0.24 * specWeight);

    // Silky ~1 px specular rim tinted by vRim.rgb and scaled by vRim.a.
    // rimArgb=0 (e.g. list glass) disables the 4-sided rim cleanly; strong
    // colored rims (e.g. hot HudEditScreen outline) wrap evenly around corners.
    float rimAlpha = vRim.a;
    if (rimAlpha > 0.002) {
        float outerRim = smoothstep(-1.45, -0.20, dist);
        vec3 specTint = mix(vec3(0.82, 0.93, 1.0), vec3(1.0, 0.96, 0.90), clamp(normal.x * 0.5 + 0.5, 0.0, 1.0));
        vec3 rimColor = mix(specTint, vRim.rgb, 0.78);
        float rimWeight = rimAlpha > 0.75 ? max(specWeight, 0.62) : specWeight;
        glass = mix(glass, rimColor, clamp(outerRim * rimWeight * rimAlpha * 1.15, 0.0, 0.85));
    }

    // Composite rounded glass over soft drop shadow, scaled by entrance/fade opacity.
    float baseAlpha = innerMask + shadowAlpha * (1.0 - innerMask);
    vec3 outRgb = baseAlpha > 1e-4 ? (glass * innerMask) / baseAlpha : vec3(0.0);
    fragColor = vec4(outRgb, baseAlpha * panelOpacity) * ColorModulator;
}
