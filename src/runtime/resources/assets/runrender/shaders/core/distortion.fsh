#version 330

uniform sampler2D Sampler0;

in vec2 vDeltaUv;
in float vProfile;
in vec4 vColor;

out vec4 fragColor;

void main() {
    vec2 texSize = vec2(textureSize(Sampler0, 0));
    vec2 baseUv = gl_FragCoord.xy / texSize;

    float edgeFade = clamp(min(min(baseUv.x, 1.0 - baseUv.x), min(baseUv.y, 1.0 - baseUv.y)) / 0.04, 0.0, 1.0);
    float p = clamp(vProfile, 0.0, 1.0);
    float smoothP = p * p * (3.0 - 2.0 * p);
    float mask = clamp(smoothP * clamp(vColor.a * 1.35, 0.0, 1.0) * edgeFade, 0.0, 1.0);
    if (mask < 0.002) {
        discard;
    }

    vec2 shift = vDeltaUv * edgeFade;
    vec2 uvR = clamp(baseUv + shift * 1.12, vec2(0.001), vec2(0.999));
    vec2 uvG = clamp(baseUv + shift,        vec2(0.001), vec2(0.999));
    vec2 uvB = clamp(baseUv + shift * 0.88, vec2(0.001), vec2(0.999));

    float r = texture(Sampler0, uvR).r;
    float g = texture(Sampler0, uvG).g;
    float b = texture(Sampler0, uvB).b;
    vec3 refracted = vec3(r, g, b);

    float glint = smoothstep(0.45, 1.0, smoothP) * vColor.a * 0.14;
    vec3 finalRgb = clamp(refracted + vColor.rgb * glint, 0.0, 1.0);
    fragColor = vec4(finalRgb, mask);
}
