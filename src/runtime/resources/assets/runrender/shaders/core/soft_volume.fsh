#version 330

#moj_import <minecraft:projection.glsl>
#moj_import <minecraft:fog.glsl>

uniform sampler2D Sampler0;

in vec4 vColor;
in float sphericalVertexDistance;
in float cylindricalVertexDistance;

out vec4 fragColor;

const float SOFT_FADE_RANGE = 0.85;

float linearizePerspectiveDepth(float depth01) {
    float zNdc = depth01 * 2.0 - 1.0;
    float denom = zNdc + ProjMat[2][2];
    if (abs(denom) < 1e-6) {
        return 1e5;
    }
    return ProjMat[3][2] / denom;
}

void main() {
    vec4 baseColor = clamp(vColor, 0.0, 1.0);
    if (baseColor.a < 0.002) {
        discard;
    }

    float softFade = 1.0;
    if (abs(ProjMat[3][3]) < 1e-5) {
        vec2 texSize = vec2(textureSize(Sampler0, 0));
        vec2 uv = clamp(gl_FragCoord.xy / max(texSize, vec2(1.0)), vec2(0.0), vec2(1.0));
        float sceneDepth01 = texture(Sampler0, uv).r;
        float sceneDepth = linearizePerspectiveDepth(sceneDepth01);
        float fragDepth = linearizePerspectiveDepth(gl_FragCoord.z);
        float diff = sceneDepth - fragDepth;
        if (diff <= 0.0) {
            discard;
        }
        float t = clamp(diff / SOFT_FADE_RANGE, 0.0, 1.0);
        softFade = t * t * (3.0 - 2.0 * t);
    }

    float finalAlpha = baseColor.a * softFade;
    if (finalAlpha < 0.002) {
        discard;
    }

    vec4 shaded = vec4(baseColor.rgb, finalAlpha);
    fragColor = apply_fog(shaded, sphericalVertexDistance, cylindricalVertexDistance,
            FogEnvironmentalStart, FogEnvironmentalEnd, FogRenderDistanceStart, FogRenderDistanceEnd, FogColor);
}
