#version 330

#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:projection.glsl>
#moj_import <minecraft:fog.glsl>

layout(std140) uniform VolumeParams {
    mat4 WorldToLocal;
    mat4 LocalToCamRel;
    vec4 GeomParams;   // x = radius, y = localHalfY, z = noiseScale, w = shapeId
    vec4 ShadeParams;  // x = density, y = absorption, z = emission, w = turbulence
    vec4 MotionParams; // xyz = drift, w = swirl
    vec4 CoreColor;    // rgb = coreColor, a = timeSec
    vec4 SmokeColor;   // rgb = smokeColor, a = stepCount
};

in vec3 Position;

out vec3 vCamRelPos;
out vec3 vViewPos;
out vec4 vClipPos;
out float sphericalVertexDistance;
out float cylindricalVertexDistance;

void main() {
    vec4 camRel = LocalToCamRel * vec4(Position, 1.0);
    vec4 viewPos = ModelViewMat * vec4(Position, 1.0);
    vec4 clipPos = ProjMat * viewPos;
    gl_Position = clipPos;

    vCamRelPos = camRel.xyz;
    vViewPos = viewPos.xyz;
    vClipPos = clipPos;
    sphericalVertexDistance = fog_spherical_distance(camRel.xyz);
    cylindricalVertexDistance = fog_cylindrical_distance(camRel.xyz);
}
