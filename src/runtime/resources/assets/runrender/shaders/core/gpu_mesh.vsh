#version 330

#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:projection.glsl>
#moj_import <minecraft:fog.glsl>

layout(std140) uniform MeshParams {
    mat4 WorldMat;
    mat4 NormalMat;
    vec4 ShadingParams;  // x = shading, y = rimStrength, z = additive flag
    vec4 DissolveParams; // x = progress, y = local minY, z = inverse local height, w = edge width
    vec4 DissolveEdge;   // rgb = emissive RGB, a = local-space noise frequency
};

in vec3 Position;
in vec4 Color;
in vec2 UV0;
in ivec2 UV1;
in ivec2 UV2;
in vec3 Normal;

out float sphericalVertexDistance;
out float cylindricalVertexDistance;
out vec3 vWorldPos;
out vec3 vWorldNormal;
out vec4 vBaseColor;
out vec2 texCoord0;
flat out vec3 vShadingParams;
out vec3 vLocalPos;
flat out vec4 vDissolveParams;
flat out vec4 vDissolveEdge;

void main() {
    vec4 worldPos = WorldMat * vec4(Position, 1.0);
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);

    vWorldPos = worldPos.xyz;
    vWorldNormal = (NormalMat * vec4(Normal, 0.0)).xyz;
    vBaseColor = Color * ColorModulator;
    sphericalVertexDistance = fog_spherical_distance(worldPos.xyz);
    cylindricalVertexDistance = fog_cylindrical_distance(worldPos.xyz);
    texCoord0 = (TextureMat * vec4(UV0, 0.0, 1.0)).xy;
    vShadingParams = ShadingParams.xyz;
    vLocalPos = Position;
    vDissolveParams = DissolveParams;
    vDissolveEdge = DissolveEdge;
}
