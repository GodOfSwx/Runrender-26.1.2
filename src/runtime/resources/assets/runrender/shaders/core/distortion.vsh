#version 330

#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:projection.glsl>

in vec3 Position;
in vec4 Color;
in vec2 UV0;
in ivec2 UV1;
in ivec2 UV2;
in vec3 Normal;

out vec2 vDeltaUv;
out float vProfile;
out vec4 vColor;

void main() {
    vec4 clipBase = ProjMat * ModelViewMat * vec4(Position, 1.0);
    gl_Position = clipBase;

    float nLenSq = dot(Normal, Normal);
    vec3 dispDir = nLenSq > 1e-6 ? Normal * inversesqrt(nLenSq) : vec3(0.0);
    vec3 worldDisp = dispDir * UV0.y;

    vec4 clipDisp = ProjMat * ModelViewMat * vec4(Position + worldDisp, 1.0);
    float invWb = 1.0 / max(abs(clipBase.w), 1e-4);
    float invWd = 1.0 / max(abs(clipDisp.w), 1e-4);

    vec2 uvBase = 0.5 + 0.5 * (clipBase.xy * invWb);
    vec2 uvDisp = 0.5 + 0.5 * (clipDisp.xy * invWd);

    vDeltaUv = clamp(uvDisp - uvBase, vec2(-0.18), vec2(0.18));
    vProfile = UV0.x;
    vColor = Color * ColorModulator;
}
