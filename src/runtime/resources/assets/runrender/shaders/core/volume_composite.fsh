#version 330

#moj_import <minecraft:projection.glsl>

uniform sampler2D InSampler;    // Half-res premultiplied volume RGBA (NEAREST, clamp)
uniform sampler2D DepthSampler; // Full-res scene depth snapshot (NEAREST, clamp)

in vec2 texCoord;

out vec4 fragColor;

float linearizeDepth(float depth01) {
    if (abs(ProjMat[3][3]) > 1e-5) return depth01 * 100.0;
    float zNdc = depth01 * 2.0 - 1.0;
    float denom = zNdc + ProjMat[2][2];
    if (abs(denom) < 1e-6) return 1e4;
    return clamp(ProjMat[3][2] / denom, 0.05, 1e4);
}

void main() {
    ivec2 halfSize = textureSize(InSampler, 0);
    ivec2 fullSize = textureSize(DepthSampler, 0);
    ivec2 halfMax = max(halfSize - ivec2(1), ivec2(0));
    ivec2 fullMax = max(fullSize - ivec2(1), ivec2(0));

    ivec2 fullCoord = clamp(ivec2(gl_FragCoord.xy), ivec2(0), fullMax);
    vec2 halfPos = gl_FragCoord.xy * 0.5 - 0.5;
    ivec2 base = ivec2(floor(halfPos));
    vec2 f = clamp(fract(halfPos), vec2(0.0), vec2(1.0));

    ivec2 c00 = clamp(base,               ivec2(0), halfMax);
    ivec2 c10 = clamp(base + ivec2(1, 0), ivec2(0), halfMax);
    ivec2 c01 = clamp(base + ivec2(0, 1), ivec2(0), halfMax);
    ivec2 c11 = clamp(base + ivec2(1, 1), ivec2(0), halfMax);

    vec4 s00 = texelFetch(InSampler, c00, 0);
    vec4 s10 = texelFetch(InSampler, c10, 0);
    vec4 s01 = texelFetch(InSampler, c01, 0);
    vec4 s11 = texelFetch(InSampler, c11, 0);

    // Fast skip for pixels outside any volume footprint
    if ((s00.a + s10.a + s01.a + s11.a) < 0.002) discard;

    // Soften 2x2 weights toward 0.5 so Interleaved Gradient Noise stipple cancels evenly
    vec2 sf = mix(f, vec2(0.5), 0.72);
    float w00 = (1.0 - sf.x) * (1.0 - sf.y);
    float w10 = sf.x * (1.0 - sf.y);
    float w01 = (1.0 - sf.x) * sf.y;
    float w11 = sf.x * sf.y;

    // Depth-aware bilateral rejection prevents half-res smoke leaking onto foreground block silhouettes
    float zFull = linearizeDepth(texelFetch(DepthSampler, fullCoord, 0).r);
    float z00 = linearizeDepth(texelFetch(DepthSampler, clamp(c00 * 2 + ivec2(1), ivec2(0), fullMax), 0).r);
    float z10 = linearizeDepth(texelFetch(DepthSampler, clamp(c10 * 2 + ivec2(1), ivec2(0), fullMax), 0).r);
    float z01 = linearizeDepth(texelFetch(DepthSampler, clamp(c01 * 2 + ivec2(1), ivec2(0), fullMax), 0).r);
    float z11 = linearizeDepth(texelFetch(DepthSampler, clamp(c11 * 2 + ivec2(1), ivec2(0), fullMax), 0).r);

    float invTol = 1.0 / max(0.35, zFull * 0.08);
    float dz00 = abs(zFull - z00) * invTol;
    float dz10 = abs(zFull - z10) * invTol;
    float dz01 = abs(zFull - z01) * invTol;
    float dz11 = abs(zFull - z11) * invTol;

    w00 /= (1.0 + dz00 * dz00 * 8.0);
    w10 /= (1.0 + dz10 * dz10 * 8.0);
    w01 /= (1.0 + dz01 * dz01 * 8.0);
    w11 /= (1.0 + dz11 * dz11 * 8.0);

    float wSum = w00 + w10 + w01 + w11;
    vec4 outPremul;
    if (wSum > 1e-4) {
        outPremul = (s00 * w00 + s10 * w10 + s01 * w01 + s11 * w11) / wSum;
    } else {
        outPremul = texelFetch(InSampler, clamp(fullCoord / 2, ivec2(0), halfMax), 0);
    }

    if (outPremul.a < 0.002) discard;
    fragColor = outPremul;
}
