#version 330

#moj_import <minecraft:fog.glsl>

uniform sampler2D Sampler0;

in float sphericalVertexDistance;
in float cylindricalVertexDistance;
in vec3 vWorldPos;
in vec3 vWorldNormal;
in vec4 vBaseColor;
in vec2 texCoord0;
flat in vec3 vShadingParams;
in vec3 vLocalPos;
flat in vec4 vDissolveParams;
flat in vec4 vDissolveEdge;

out vec4 fragColor;

float hashCell(vec3 cell) {
    vec3 p = fract(cell * vec3(0.1031, 0.1030, 0.0973));
    p += dot(p, p.yxz + 33.33);
    return fract((p.x + p.y) * p.z);
}

float valueNoise(vec3 pos) {
    vec3 cell = floor(pos);
    vec3 f = fract(pos);
    f = f * f * (3.0 - 2.0 * f);
    float z0 = mix(
            mix(hashCell(cell), hashCell(cell + vec3(1, 0, 0)), f.x),
            mix(hashCell(cell + vec3(0, 1, 0)), hashCell(cell + vec3(1, 1, 0)), f.x), f.y);
    float z1 = mix(
            mix(hashCell(cell + vec3(0, 0, 1)), hashCell(cell + vec3(1, 0, 1)), f.x),
            mix(hashCell(cell + vec3(0, 1, 1)), hashCell(cell + vec3(1, 1, 1)), f.x), f.y);
    return mix(z0, z1, f.z);
}

void main() {
    vec4 tex = texture(Sampler0, texCoord0);
    vec4 baseColor = clamp(vBaseColor, 0.0, 1.0);
    float baseAlpha = baseColor.a * tex.a;
    if (baseAlpha < 0.004) {
        discard;
    }

    float progress = clamp(vDissolveParams.x, 0.0, 1.0);
    float burn = 0.0;
    if (progress >= 1.0) discard;
    if (progress > 0.0) {
        float invHeight = vDissolveParams.z;
        if (invHeight <= 0.0) {
            // A horizontal plane has no growth axis; fade instead.
            baseAlpha *= 1.0 - progress;
            if (baseAlpha < 0.004) discard;
        } else {
            float h = clamp((vLocalPos.y - vDissolveParams.y) * invHeight, 0.0, 1.0);
            float width = vDissolveParams.w;
            float roughness = min(0.14, 0.035 + width * 1.4);
            float heightLimit = mix(-0.5 * roughness, 1.0 + 0.5 * roughness, 1.0 - progress);
            // Only evaluate 3D noise in the narrow band where it can change visibility or edge color.
            float dist = heightLimit - h;
            if (dist < -0.5 * roughness) discard;
            if (dist < width + 0.5 * roughness) {
                dist += roughness * (valueNoise(vLocalPos * vDissolveEdge.a) - 0.5);
                if (dist < 0.0) discard;
                if (width > 0.0) {
                    burn = (1.0 - smoothstep(0.0, width, dist))
                            * smoothstep(0.0, 0.045, progress) * smoothstep(0.0, 0.045, 1.0 - progress);
                }
            }
        }
    }

    vec3 baseRgb = baseColor.rgb * tex.rgb;

    float nLenSq = dot(vWorldNormal, vWorldNormal);
    vec3 N = nLenSq > 1e-10 ? vWorldNormal * inversesqrt(nLenSq) : vec3(0.0, 1.0, 0.0);
    float vLenSq = dot(vWorldPos, vWorldPos);
    vec3 V = vLenSq > 1e-10 ? -vWorldPos * inversesqrt(vLenSq) : vec3(0.0, 0.0, 1.0);

    float shadeMix = clamp(vShadingParams.x, 0.0, 1.0);
    float rimStrength = max(0.0, vShadingParams.y);
    bool isAdditive = vShadingParams.z > 0.5;

    const vec3 L = vec3(0.4214, 0.8227, 0.3813);
    float ndl = dot(N, L);
    float key = max(0.0, ndl * 0.65 + 0.35);
    float sky = (N.y * 0.5 + 0.5) * 0.22;
    float bounce = max(0.0, -ndl) * 0.14;
    float rawLight = 0.26 + key * 0.68 + sky + bounce;
    float lit = 1.0 + (rawLight - 1.0) * shadeMix;

    vec3 H = L + V;
    float hLenSq = dot(H, H);
    float spec = 0.0;
    if (hLenSq > 1e-6) {
        float ndh = max(0.0, dot(N, H * inversesqrt(hLenSq)));
        float s2 = ndh * ndh;
        float s4 = s2 * s2;
        spec = (s4 * s4 * s4) * 0.28 * shadeMix;
    }

    float ndv = clamp(abs(dot(N, V)), 0.0, 1.0);
    float oneMinusNdv = 1.0 - ndv;
    float fresnel = oneMinusNdv * oneMinusNdv;
    float rimBoost = fresnel * rimStrength * 0.50;

    vec4 shaded;
    if (isAdditive) {
        float edgeAlpha = rimStrength > 0.0
                ? min(1.0, 0.42 + fresnel * (0.45 + rimStrength * 0.65))
                : 1.0;
        shaded = vec4(
                clamp(baseRgb * lit + vec3(spec + rimBoost) * tex.a, 0.0, 1.0),
                clamp(baseAlpha * edgeAlpha, 0.0, 1.0)
        );
    } else {
        shaded = vec4(
                clamp(baseRgb * lit + (spec + rimBoost * (0.5 + 0.5 * baseRgb)) * tex.a, 0.0, 1.0),
                clamp(baseAlpha, 0.0, 1.0)
        );
    }

    if (burn > 0.0) {
        vec3 emission = clamp(vDissolveEdge.rgb * 1.2 + baseRgb * 0.15, 0.0, 1.0);
        shaded.rgb = mix(shaded.rgb, emission, burn);
    }

    fragColor = apply_fog(shaded, sphericalVertexDistance, cylindricalVertexDistance,
            FogEnvironmentalStart, FogEnvironmentalEnd, FogRenderDistanceStart, FogRenderDistanceEnd, FogColor);
}
