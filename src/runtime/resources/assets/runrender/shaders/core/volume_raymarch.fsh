#version 330

#moj_import <minecraft:projection.glsl>
#moj_import <minecraft:fog.glsl>

layout(std140) uniform VolumeParams {
    mat4 WorldToLocal;
    mat4 LocalToCamRel;
    vec4 GeomParams;   // x = radius, y = localHalfY, z = noiseScale, w = shapeId
    vec4 ShadeParams;  // x = density, y = absorption, z = emission, w = turbulence
    vec4 MotionParams; // xyz = drift, w = swirl
    vec4 CoreColor;    // rgb = coreColor, a = timeSec
    vec4 SmokeColor;   // rgb = smokeColor, a = +stepCount (half-res) or -stepCount (full-res)
};

uniform sampler2D Sampler0; // Full-res scene depth snapshot (NEAREST, clamp)
uniform sampler2D Sampler1; // 256x256 precomputed dual-slice 3D noise LUT (LINEAR, repeat)

in vec3 vCamRelPos;
in vec3 vViewPos;
in vec4 vClipPos;
in float sphericalVertexDistance;
in float cylindricalVertexDistance;

out vec4 fragColor;

const float PI = 3.14159265;
const float SOFT_WALL_MARGIN = 0.45;
const float INV_NOISE_SIZE = 1.0 / 256.0;

// 1-fetch hardware-trilinear 3D value noise (Inigo Quilez RG/BA dual-slice LUT).
vec2 fastNoise3Dual(vec3 x) {
    vec3 p = floor(x);
    vec3 f = fract(x);
    f = f * f * (3.0 - 2.0 * f);
    vec2 uv = (p.xy + vec2(37.0, 17.0) * p.z) + f.xy;
    vec4 tex = textureLod(Sampler1, (uv + 0.5) * INV_NOISE_SIZE, 0.0);
    return vec2(mix(tex.r, tex.g, f.z), mix(tex.b, tex.a, f.z));
}

float fastExpNeg(float x) {
    return 1.0 / (1.0 + x + 0.48 * x * x + 0.16 * x * x * x);
}

// Analytic ray-sphere intersection: returns (tNear, tFar), or (1, -1) on miss.
vec2 intersectSphere(vec3 ro, vec3 rd, float R) {
    float a = dot(rd, rd);
    float b = dot(ro, rd);
    float c = dot(ro, ro) - R * R;
    float disc = b * b - a * c;
    if (disc <= 0.0 || a < 1e-8) return vec2(1.0, -1.0);
    float s = sqrt(disc);
    float invA = 1.0 / a;
    return vec2((-b - s) * invA, (-b + s) * invA);
}

// Analytic ray-XZ-cylinder intersection: returns (tNear, tFar), or (1, -1) on miss.
vec2 intersectCylinderXZ(vec2 ro, vec2 rd, float R) {
    float a = dot(rd, rd);
    float b = dot(ro, rd);
    float c = dot(ro, ro) - R * R;
    if (a < 1e-8) {
        return c <= 0.0 ? vec2(-1e5, 1e5) : vec2(1.0, -1.0);
    }
    float disc = b * b - a * c;
    if (disc <= 0.0) return vec2(1.0, -1.0);
    float s = sqrt(disc);
    float invA = 1.0 / a;
    return vec2((-b - s) * invA, (-b + s) * invA);
}

// Exact Lipschitz-1 Torus SDF in local physical space
float sdfTorus(vec3 p, float majorR, float tubeR) {
    return length(vec2(length(p.xz) - majorR, p.y)) - tubeR;
}

float funnelRadius(float rad, float yFrac) {
    float yf = clamp(yFrac, 0.0, 1.0);
    return rad * (0.11 + 0.91 * yf * yf);
}

float auraOuterRad(float rad, float yFrac) {
    float y = clamp(yFrac, 0.0, 1.0);
    return rad * (0.80 * (1.0 - 0.54 * y * y) + 0.30 * fastExpNeg(y * 6.5));
}

float evalShapeWeight(int shapeId, float rad, float invRad, float halfH, float invHalfH, vec3 p) {
    float dNorm = 1.0;
    if (shapeId == 0) { // SPHERE
        dNorm = length(p) * invRad;
    } else if (shapeId == 1) { // CYLINDER
        dNorm = max(length(p.xz) * invRad, abs(p.y) * invHalfH);
    } else if (shapeId == 2) { // BOX
        vec3 a = abs(p) * vec3(invRad, invHalfH, invRad);
        dNorm = max(a.x, max(a.y, a.z));
    } else if (shapeId == 3) { // PLUME
        float yFrac = clamp((p.y + halfH) * 0.5 * invHalfH, 0.0, 1.0);
        float rNorm = length(p.xz) / (rad * (0.38 + 0.72 * yFrac));
        float ay = abs(p.y) * invHalfH;
        dNorm = max(rNorm, ay * ay);
    } else if (shapeId == 4) { // FUNNEL
        float yFrac = clamp((p.y + halfH) * 0.5 * invHalfH, 0.0, 1.0);
        float rNorm = length(p.xz) / max(0.05, funnelRadius(rad, yFrac));
        float ay = abs(p.y) * invHalfH;
        dNorm = max(rNorm, ay * ay * ay);
    } else if (shapeId == 5) { // TORUS
        float majorR = rad * 0.64;
        float tubeR = max(0.05, min(rad * 0.36, halfH));
        float dr = length(p.xz) - majorR;
        dNorm = length(vec2(dr, p.y)) / tubeR;
    } else if (shapeId == 6) { // GALAXY
        float rNorm = length(p.xz) * invRad;
        float hNorm = abs(p.y) * invHalfH;
        dNorm = length(vec2(rNorm, hNorm * 0.85));
    } else if (shapeId == 7) { // SHOCK_SHELL
        float rNorm = length(p) * invRad;
        dNorm = rNorm > 1.02 ? 1.0 : abs(rNorm - 0.74) * (1.0 / 0.34);
    } else { // 8 = AURA (tapered rising energy mantle with grounded foot flare)
        float yFrac = clamp((p.y + halfH) * 0.5 * invHalfH, 0.0, 1.0);
        float localRad = auraOuterRad(rad, yFrac);
        float rNorm = length(p.xz) / max(0.05, localRad);
        float botCap = yFrac < 0.08 ? (1.0 - yFrac * 12.5) : 0.0;
        float topCap = yFrac > 0.74 ? ((yFrac - 0.74) * (1.0 / 0.26)) : 0.0;
        dNorm = max(rNorm, max(botCap, topCap));
    }
    if (dNorm >= 1.0) return 0.0;
    float inv = 1.0 - dNorm;
    return inv * inv * (3.0 - 2.0 * inv);
}

// Fused single-pass density + heat evaluator: 1 fetch in Half-Res (2x faster fillrate), 2 octaves in Full-Res.
float evalSampleFused(
        int shapeId, float rad, float invRad, float halfH, float invHalfH,
        float noiseScale, float turb, float swirl, vec3 driftT, float t, vec3 p,
        bool highDetail, out float outHeat, out float outAuxNoise) {
    outHeat = 0.0;
    outAuxNoise = 0.5;

    float shapeWeight = evalShapeWeight(shapeId, rad, invRad, halfH, invHalfH, p);
    if (shapeWeight <= 1e-4) return 0.0;

    float rXZ = length(p.xz);
    float rNorm = rXZ * invRad;
    float logR = 0.0;
    vec3 sp = p;

    if (shapeId == 5) { // TORUS poloidal fluid roll
        float majorR = rad * 0.64;
        float invR = rXZ > 1e-4 ? 1.0 / rXZ : 0.0;
        float cT = p.x * invR, sT = p.z * invR;
        float dr = rXZ - majorR;
        float roll = -swirl * t;
        float cr = cos(roll), sr = sin(roll);
        float newR = max(0.01, majorR + dr * cr - p.y * sr);
        sp = vec3(cT * newR, dr * sr + p.y * cr, sT * newR);
    } else if (shapeId == 6) { // GALAXY logarithmic spiral twist
        logR = log(1.0 + rNorm * 3.8);
        float twist = swirl * t - logR * 2.4;
        float ct = cos(twist), st = sin(twist);
        sp.x = p.x * ct - p.z * st;
        sp.z = p.x * st + p.z * ct;
    } else if (shapeId == 8) { // AURA gentle rising spiral twist
        float yFrac = clamp((p.y + halfH) * 0.5 * invHalfH, 0.0, 1.0);
        float twist = swirl * t - yFrac * (PI * 1.15);
        float ct = cos(twist), st = sin(twist);
        sp.x = p.x * ct - p.z * st;
        sp.z = p.x * st + p.z * ct;
    } else if (abs(swirl) > 1e-5 || shapeId == 4) {
        float yFrac = clamp((p.y + halfH) * 0.5 * invHalfH, 0.0, 1.0);
        float twist = swirl * t - yFrac * (PI * 2.4);
        float ct = cos(twist), st = sin(twist);
        sp.x = p.x * ct - p.z * st;
        sp.z = p.x * st + p.z * ct;
    }

    // Stretch vertical sampling on AURA so 3D noise forms tall rising plasma flame-tongues
    vec3 noiseCoord = (shapeId == 8) ? (sp * vec3(1.15, 0.42, 1.15)) : sp;
    vec3 np = noiseCoord * noiseScale - driftT;
    vec2 n0 = fastNoise3Dual(np);
    float noise;
    if (highDetail) {
        vec3 warped = np + vec3(n0.y * 2.0 - 1.0, (n0.x - 0.5) * 0.9, n0.x - n0.y) * (turb * 0.85);
        vec2 n1 = fastNoise3Dual(warped * 2.05 + vec3(13.1, 7.7, 5.3));
        noise = n0.x * 0.60 + n1.x * 0.28 + n1.y * 0.12;
    } else {
        // 1-fetch dual-channel turbulence in Half-Res (halves texture bandwidth when close/inside!)
        noise = n0.x * 0.68 + n0.y * 0.32;
    }
    outAuxNoise = n0.y;
    float sculpted = clamp((noise - 0.16) * (1.0 / 0.84), 0.0, 1.0);

    if (shapeId == 6) { // GALAXY (fused density + heat)
        float theta = atan(p.z, p.x);
        float yNorm = p.y * invHalfH;
        float yNorm2 = yNorm * yNorm;
        float bulge = fastExpNeg(rNorm * rNorm * 11.0 + yNorm2 * 2.38);
        float armPhase = 3.0 * theta - 5.2 * logR + swirl * t * 1.2 + (noise - 0.5) * 2.0;
        float armWave = 0.5 + 0.5 * cos(armPhase);
        float arm2 = armWave * armWave;
        float armMask = arm2 * sqrt(armWave) * fastExpNeg(rNorm * 0.80) * clamp(rNorm * 3.5, 0.0, 1.0);
        float discHeight = fastExpNeg(yNorm2 / max(0.08, 0.22 + 0.25 * (1.0 - rNorm)));
        float field = clamp(bulge * 1.15 + armMask * discHeight * 1.20, 0.0, 1.0);
        float d = shapeWeight * field * (0.30 + 0.70 * sculpted);

        float armRidge = arm2 * arm2 * armWave;
        outHeat = clamp(bulge * 1.30 + armRidge * (1.0 - rNorm * 0.55) * 0.68, 0.0, 1.0);
        return d;
    }
    if (shapeId == 5) { // TORUS (fused density + heat)
        float majorR = rad * 0.64;
        float tubeR = max(0.05, min(rad * 0.36, halfH));
        float dr = rXZ - majorR;
        float phi = atan(p.y, dr);
        float theta = atan(p.z, p.x);
        float billow = 0.35 + 0.65 * (0.5 + 0.5 * sin(phi * 3.0 + theta * 5.0 - swirl * t * 1.4 + noise * 4.2));
        float d = shapeWeight * billow * (0.24 + 0.76 * sculpted);

        float tubeDist = length(vec2(dr, p.y)) / tubeR;
        float innerCore = max(0.0, 1.0 - tubeDist * 1.22);
        float v = clamp(1.0 - abs(noise * 2.0 - 1.0), 0.0, 1.0);
        float v2 = v * v;
        outHeat = clamp(innerCore * (0.85 + v2 * v2 * 0.75), 0.0, 1.0);
        return d;
    }
    if (shapeId == 7) { // SHOCK_SHELL (fused density + heat)
        float r3 = length(p) * invRad;
        float targetR = 0.74 + (noise - 0.5) * 0.24;
        float shellDist = abs(r3 - targetR) * 5.0;
        if (shellDist >= 1.0) return 0.0;
        float spf = 1.0 - shellDist;
        spf = spf * spf * (3.0 - 2.0 * spf);
        float ridge = clamp(1.0 - abs(noise * 2.0 - 1.0), 0.0, 1.0);
        float ridge2 = ridge * ridge;
        float d = spf * (0.28 + 0.72 * ridge2);

        float rimDelta = (r3 - 0.74) * (1.0 / 0.14);
        float rim = fastExpNeg(rimDelta * rimDelta);
        outHeat = clamp(rim * (0.40 + 0.60 * ridge2) * (0.55 + 0.45 * d), 0.0, 1.0);
        return d;
    }
    if (shapeId == 8) { // AURA (hollow-core rising flame mantle + integrated grounded swirling foot mist)
        float yFrac = clamp((p.y + halfH) * 0.5 * invHalfH, 0.0, 1.0);
        float outerRad = auraOuterRad(rad, yFrac);
        float rFrac = min(1.2, rXZ / max(0.05, outerRad));
        float eyeFactor = 1.0 - clamp((yFrac - 0.68) * (1.0 / 0.28), 0.0, 1.0);
        float innerWall = clamp((rFrac - 0.26 * eyeFactor) * (1.0 / 0.28), 0.0, 1.0);
        innerWall = innerWall * innerWall * (3.0 - 2.0 * innerWall);
        float innerMask = 1.0 - eyeFactor * (1.0 - innerWall);
        float theta = atan(p.z, p.x);
        float flutes = 0.36 + 0.64 * (0.5 + 0.5 * sin(
                6.0 * theta - yFrac * 5.2 - swirl * t * 1.3 + (noise - 0.5) * 4.2));
        float tipErode = clamp((noise - 0.16 - yFrac * 0.32) * 1.85, 0.0, 1.0);
        // Integrated swirling ground mist ring hugging yFrac < 0.22 (0 extra volume box!)
        float footBand = fastExpNeg(yFrac * 11.0) * (0.55 + 0.45 * (0.5 + 0.5 * sin(4.0 * theta - swirl * t * 2.4 + noise * 3.0)));
        float d = shapeWeight * innerMask * clamp(flutes * (0.22 + 0.78 * tipErode) + footBand * 0.55, 0.0, 1.0);

        float sheathDelta = (rFrac - 0.44) * (1.0 / 0.22);
        float innerSheath = fastExpNeg(sheathDelta * sheathDelta);
        float ridge = clamp(1.0 - abs(noise * 2.0 - 1.0), 0.0, 1.0);
        float footSurge = fastExpNeg(yFrac * 5.2) * (1.0 - min(1.0, rFrac * 0.85));
        outHeat = clamp(innerSheath * (0.48 + 0.52 * ridge * ridge) + footSurge * 0.85, 0.0, 1.0);
        return d;
    }
    if (shapeId == 4) { // FUNNEL
        float yFrac = clamp((p.y + halfH) * 0.5 * invHalfH, 0.0, 1.0);
        float fRad = funnelRadius(rad, yFrac);
        float rFrac = min(1.0, rXZ / max(0.05, fRad));
        float eyeOpening = min(1.0, yFrac * (1.0 / 0.35));
        float innerWall = clamp((rFrac - 0.18 * eyeOpening) / max(0.16, 0.36 - 0.08 * eyeOpening),
                0.15 * (1.0 - eyeOpening), 1.0);
        float eyewall = innerWall * (1.0 - 0.20 * rFrac * rFrac);
        float theta = atan(p.z, p.x);
        float spiralRib = 0.42 + 0.58 * (0.5 + 0.5 * sin(2.0 * theta - yFrac * 11.5 - swirl * t * 0.85 + noise * 3.8));
        float tierMask = 0.58 + 0.42 * (0.5 + 0.5 * sin(yFrac * 16.0 + theta - swirl * t * 0.45 + (sculpted - 0.5) * 3.2));
        float radialNorm = length(vec3(p.x * invRad, p.y * invHalfH, p.z * invRad));
        outHeat = max(max(0.0, 1.0 - radialNorm * 1.25), (1.0 - yFrac) * (1.0 - min(1.0, rNorm)));
        return shapeWeight * eyewall * spiralRib * tierMask * (0.30 + 0.70 * sculpted);
    }

    float radialNorm = length(vec3(p.x * invRad, p.y * invHalfH, p.z * invRad));
    float hot = max(0.0, 1.0 - radialNorm * 1.25);
    if (shapeId == 3) {
        float baseHeat = clamp(1.0 - (p.y + halfH) * 0.5 * invHalfH, 0.0, 1.0);
        hot = max(hot, baseHeat * (1.0 - min(1.0, rNorm)));
    }
    outHeat = hot;
    return shapeWeight * (0.28 + 0.72 * sculpted);
}

float linearizePerspectiveDepth(float depth01) {
    float zNdc = depth01 * 2.0 - 1.0;
    float denom = zNdc + ProjMat[2][2];
    if (abs(denom) < 1e-6) return 1e5;
    return ProjMat[3][2] / denom;
}

float interleavedGradientNoise(vec2 pixel) {
    return fract(52.9829189 * fract(dot(pixel, vec2(0.06711056, 0.00583715))));
}

void main() {
    float camRelLen = length(vCamRelPos);
    if (camRelLen < 1e-5) discard;
    vec3 rdW = vCamRelPos / camRelLen;

    vec3 roL = (WorldToLocal * vec4(0.0, 0.0, 0.0, 1.0)).xyz;
    vec3 rdL = (WorldToLocal * vec4(rdW, 0.0)).xyz;

    vec3 safeRd = mix(rdL, vec3(1e-6), lessThan(abs(rdL), vec3(1e-6)));
    vec3 invRd = 1.0 / safeRd;
    vec3 t0 = (-1.0 - roL) * invRd;
    vec3 t1 = ( 1.0 - roL) * invRd;
    vec3 tMinV = min(t0, t1);
    vec3 tMaxV = max(t0, t1);
    float tEntry = max(0.0, max(tMinV.x, max(tMinV.y, tMinV.z)));
    float tExit  = min(tMaxV.x, min(tMaxV.y, tMaxV.z));
    if (tExit <= tEntry + 1e-4) discard;

    // Resolution-independent screen UV so both half-res and full-res sample exact scene depth
    float sceneRayDist = 1e5;
    if (abs(ProjMat[3][3]) < 1e-5) {
        vec2 uv = clamp((vClipPos.xy / max(abs(vClipPos.w), 1e-5)) * 0.5 + 0.5, vec2(0.0), vec2(1.0));
        float sceneDepth01 = textureLod(Sampler0, uv, 0.0).r;
        float sceneViewZ = linearizePerspectiveDepth(sceneDepth01);
        float viewToRay = length(vViewPos) / max(-vViewPos.z, 1e-5);
        sceneRayDist = sceneViewZ * viewToRay;
        tExit = min(tExit, sceneRayDist);
        if (tExit <= tEntry + 1e-4) discard;
    }

    float rad = GeomParams.x;
    float invRad = 1.0 / max(0.05, rad);
    float halfH = max(0.05, GeomParams.y);
    float invHalfH = 1.0 / halfH;
    float noiseScale = GeomParams.z;
    int shapeId = int(GeomParams.w + 0.5);

    float densityGain = ShadeParams.x;
    float absorption = ShadeParams.y;
    float emission = ShadeParams.z;
    float turb = ShadeParams.w;

    float timeSec = CoreColor.a;
    vec3 driftT = MotionParams.xyz * timeSec;
    float swirl = MotionParams.w;
    vec3 coreCol = CoreColor.rgb;
    vec3 smokeCol = SmokeColor.rgb;

    bool isFullRes = SmokeColor.a < 0.0;
    int steps = clamp(int(abs(SmokeColor.a) + 0.5), 10, 18);

    vec3 localExtents = vec3(rad, halfH, rad);
    vec3 roP = roL * localExtents;
    vec3 rdP = rdL * localExtents;
    float invRdPLen = inversesqrt(max(dot(rdP, rdP), 1e-8));

    // Analytic tight ray bounds + SDF / hollow-shell empty-space skipping
    float seg0Start = tEntry;
    float seg0Len = tExit - tEntry;
    float seg1Start = tExit;
    float seg1Len = 0.0;
    float torusMajorR = rad * 0.64;
    float torusTubeR = max(0.05, min(rad * 0.36, halfH));

    if (shapeId == 0) { // SPHERE: tight analytic sphere
        vec2 sph = intersectSphere(roP, rdP, rad);
        if (sph.y <= sph.x) discard;
        tEntry = max(tEntry, sph.x);
        tExit = min(tExit, sph.y);
        if (tExit <= tEntry + 1e-4) discard;
        seg0Start = tEntry;
        seg0Len = tExit - tEntry;
    } else if (shapeId == 6) { // GALAXY: exact disc ellipsoid
        vec3 invEll = vec3(invRad, 0.85 * invHalfH, invRad);
        vec2 ell = intersectSphere(roP * invEll, rdP * invEll, 1.0);
        if (ell.y <= ell.x) discard;
        tEntry = max(tEntry, ell.x);
        tExit = min(tExit, ell.y);
        if (tExit <= tEntry + 1e-4) discard;
        seg0Start = tEntry;
        seg0Len = tExit - tEntry;
    } else if (shapeId == 1 || shapeId == 3 || shapeId == 4 || shapeId == 8) { // CYLINDER / PLUME / FUNNEL / AURA
        float cylR = (shapeId == 1) ? rad : (shapeId == 8 ? rad * 1.06 : rad * 1.12);
        vec2 cyl = intersectCylinderXZ(roP.xz, rdP.xz, cylR);
        if (cyl.y <= cyl.x) discard;
        tEntry = max(tEntry, cyl.x);
        tExit = min(tExit, cyl.y);
        if (tExit <= tEntry + 1e-4) discard;
        seg0Start = tEntry;
        seg0Len = tExit - tEntry;
    } else if (shapeId == 7) { // SHOCK_SHELL: exact 2-segment hollow sphere (0 steps wasted in hollow core!)
        vec2 outerS = intersectSphere(roP, rdP, rad * 1.02);
        if (outerS.y <= outerS.x) discard;
        tEntry = max(tEntry, outerS.x);
        tExit = min(tExit, outerS.y);
        if (tExit <= tEntry + 1e-4) discard;

        vec2 innerS = intersectSphere(roP, rdP, rad * 0.42);
        if (innerS.y > innerS.x) {
            float e0 = min(tExit, innerS.x);
            float s1 = max(tEntry, innerS.y);
            seg0Start = tEntry;
            seg0Len = max(0.0, e0 - tEntry);
            seg1Start = s1;
            seg1Len = max(0.0, tExit - s1);
            if (seg0Len + seg1Len <= 1e-4) discard;
        } else {
            seg0Start = tEntry;
            seg0Len = tExit - tEntry;
        }
    } else if (shapeId == 5) { // TORUS: tight cylinder + Lipschitz-1 SDF sphere-trace to exact front/back surface
        float outerCylR = torusMajorR + torusTubeR + 0.02;
        vec2 cyl = intersectCylinderXZ(roP.xz, rdP.xz, outerCylR);
        if (cyl.y <= cyl.x) discard;
        tEntry = max(tEntry, cyl.x);
        tExit = min(tExit, cyl.y);
        // Clamp Y slab to torus tube height
        if (abs(rdP.y) > 1e-6) {
            float ty0 = (-torusTubeR - 0.02 - roP.y) / rdP.y;
            float ty1 = ( torusTubeR + 0.02 - roP.y) / rdP.y;
            tEntry = max(tEntry, min(ty0, ty1));
            tExit = min(tExit, max(ty0, ty1));
        } else if (abs(roP.y) > torusTubeR + 0.02) {
            discard;
        }
        if (tExit <= tEntry + 1e-4) discard;

        // Forward Lipschitz-1 SDF jump to first torus surface (0 texture fetches, never pierces tube)
        float tFront = tEntry;
        for (int k = 0; k < 6; k++) {
            float sd = sdfTorus(roP + rdP * tFront, torusMajorR, torusTubeR);
            if (sd <= 0.015) break;
            tFront += sd * invRdPLen * 0.92;
            if (tFront >= tExit) discard;
        }
        // Backward Lipschitz-1 SDF jump to last torus surface
        float tBack = tExit;
        for (int k = 0; k < 6; k++) {
            float sd = sdfTorus(roP + rdP * tBack, torusMajorR, torusTubeR);
            if (sd <= 0.015) break;
            tBack -= sd * invRdPLen * 0.92;
            if (tBack <= tFront) discard;
        }
        tEntry = tFront;
        tExit = tBack;
        if (tExit <= tEntry + 1e-4) discard;
        seg0Start = tEntry;
        seg0Len = tExit - tEntry;
    }

    float totalSpan = seg0Len + seg1Len;
    float dt = totalSpan / float(steps);

    // Full-res uses subtle jitter (tight SDF/shell bounds already eliminate banding without grain);
    // Half-res uses full IGN jitter which the 2x2 bilateral composite cancels cleanly.
    float ign = interleavedGradientNoise(gl_FragCoord.xy);
    float jitter = isFullRes ? (0.35 + (ign - 0.5) * 0.30) : ign;

    vec3 accumRgb = vec3(0.0);
    float transmittance = 1.0;
    vec3 sunStep = vec3(rad * 0.24, halfH * 0.32, rad * 0.18);
    float emitScale = emission / (1.0 + emission * 0.52);
    float hotBoostGain = min(0.45, max(0.0, emission - 0.7) * 0.35);
    float densityDt = densityGain * dt * 1.18;

    float u = dt * jitter;
    for (int i = 0; i < 18; i++) {
        if (i >= steps || u >= totalSpan || transmittance < 0.04) break;
        float t = u < seg0Len ? (seg0Start + u) : (seg1Start + (u - seg0Len));
        vec3 pLoc = roP + rdP * t;

        // For TORUS rays crossing the center hole between near & far tube, jump across hole safely via SDF
        if (shapeId == 5) {
            float sdHole = sdfTorus(pLoc, torusMajorR, torusTubeR);
            if (sdHole > dt * 0.85) {
                float skip = sdHole * invRdPLen * 0.90;
                u += max(dt, skip);
                continue;
            }
        }

        float hot;
        float auxNoise;
        float d = evalSampleFused(shapeId, rad, invRad, halfH, invHalfH,
                noiseScale, turb, swirl, driftT, timeSec, pLoc, isFullRes, hot, auxNoise);
        if (d > 0.008) {
            float lit = 1.0;
            if (absorption > 0.001) {
                float sunShape = evalShapeWeight(shapeId, rad, invRad, halfH, invHalfH, pLoc + sunStep);
                float sunD = sunShape * (0.45 + 0.55 * auxNoise);
                float beer = fastExpNeg(absorption * sunD * 1.65);
                float powder = 1.0 - fastExpNeg(d * 2.5);
                lit = beer * (0.45 + 0.55 * powder);
            }

            float emitBlend = clamp(hot * emitScale, 0.0, 1.0);
            float shade = 0.22 + 0.78 * lit;
            float hotBoost = emitBlend * emitBlend * hotBoostGain;
            vec3 sampleRgb = clamp(smokeCol * shade * (1.0 - emitBlend) + coreCol * emitBlend + vec3(hotBoost), 0.0, 1.0);

            float wallFade = clamp((sceneRayDist - t) * (1.0 / SOFT_WALL_MARGIN), 0.0, 1.0);
            float stepAlpha = (1.0 - fastExpNeg(d * densityDt)) * wallFade;
            accumRgb += transmittance * stepAlpha * sampleRgb;
            transmittance *= (1.0 - stepAlpha);
        }
        u += dt;
    }

    float finalAlpha = clamp(1.0 - transmittance, 0.0, 0.98);
    if (finalAlpha < 0.004) discard;
    vec3 outRgb = clamp(accumRgb / max(finalAlpha, 1e-4), 0.0, 1.0);

    // Output premultiplied RGBA (works cleanly for both Full-Res direct blend and Half-Res bilateral composite)
    vec4 fogged = apply_fog(vec4(outRgb, finalAlpha), sphericalVertexDistance, cylindricalVertexDistance,
            FogEnvironmentalStart, FogEnvironmentalEnd, FogRenderDistanceStart, FogRenderDistanceEnd, FogColor);
    fragColor = vec4(fogged.rgb * fogged.a, fogged.a);
}
