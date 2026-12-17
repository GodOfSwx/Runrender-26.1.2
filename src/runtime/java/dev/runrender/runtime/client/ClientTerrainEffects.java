package dev.runrender.runtime.client;

import com.mojang.blaze3d.platform.NativeImage;
import dev.runrender.runtime.RunRenderMod;
import dev.runrender.runtime.network.EnginePayloads;
import dev.runrender.simulation.TerrainSample;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Client-side manager for real-terrain VFX interactions using vanilla {@link VfxGeometry} batches
 * (0 custom shaders, 100% Iris / shader pack compatible, zero steady-state heap allocation):
 * <ul>
 *     <li><b>Terrain-Conforming Ground Decals:</b> projects cracks, arcane rune rings, and frost fractures
 *     directly onto stepped Minecraft block top surfaces (slabs, stairs, hills) without floating or clipping.</li>
 *     <li><b>Real-Block-Texture 3D Debris:</b> samples the live {@link BlockState} sprite &amp; biome tint under
 *     an impact or wall-slam and launches 6-face 3D tumbling debris chunks simulated at 120 Hz.</li>
 * </ul>
 */
public final class ClientTerrainEffects {
    private static final int MAX_DECALS = 32;
    private static final int MAX_DEBRIS = 192;
    private static final int SUBSTEPS_PER_TICK = 6; // 120 Hz simulation
    private static final double SUBSTEP_DT = 0.05 / SUBSTEPS_PER_TICK;
    private static final double GRAVITY = -22.0;
    private static final double SURFACE_LIFT = 0.016;
    private static final double RISER_LIFT = 0.015;
    private static final int MAX_SUBGRID_DIM = 36;
    private static final double[] CELL_HEIGHT = new double[MAX_SUBGRID_DIM * MAX_SUBGRID_DIM];
    private static double boxQueryX, boxQueryZ, boxQueryMaxY, boxQueryMinY;
    private static boolean boxQueryHit;
    private static final Shapes.DoubleLineConsumer SUBCELL_BOX_QUERY = (minX, minY, minZ, maxX, maxY, maxZ) -> {
        if (boxQueryX >= minX - 1e-4 && boxQueryX <= maxX + 1e-4
                && boxQueryZ >= minZ - 1e-4 && boxQueryZ <= maxZ + 1e-4) {
            if (!boxQueryHit || maxY > boxQueryMaxY) boxQueryMaxY = maxY;
            if (!boxQueryHit || minY < boxQueryMinY) boxQueryMinY = minY;
            boxQueryHit = true;
        }
    };

    static final Identifier TEX_DECAL_CRATER = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "dynamic/decal_crater");
    static final Identifier TEX_DECAL_RUNE = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "dynamic/decal_rune");
    static final Identifier TEX_DECAL_FROST = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "dynamic/decal_frost");
    static final Identifier TEX_LIGHT_POOL = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "dynamic/terrain_light_pool");
    private static final int MAX_DYNAMIC_LIGHT_POOLS = 12;

    private static final DecalSlot[] DECALS = new DecalSlot[MAX_DECALS];
    private static final DebrisPiece[] DEBRIS = new DebrisPiece[MAX_DEBRIS];
    private static final VfxGeometry GEOMETRY = new VfxGeometry(-101L);
    private static final LevelTerrainSampler TERRAIN_SAMPLER = new LevelTerrainSampler();
    private static final TerrainSample TERRAIN_SAMPLE = new TerrainSample();
    private static final BlockPos.MutableBlockPos SCRATCH_POS = new BlockPos.MutableBlockPos();
    private static final BlockPos.MutableBlockPos SCRATCH_ABOVE = new BlockPos.MutableBlockPos();

    private static ClientLevel activeLevel;
    private static boolean texturesRegistered;
    private static int decalCursor;
    private static int debrisCursor;
    private static long rngState = 0x5DEECE66DL;

    static {
        for (int i = 0; i < MAX_DECALS; i++) DECALS[i] = new DecalSlot();
        for (int i = 0; i < MAX_DEBRIS; i++) DEBRIS[i] = new DebrisPiece();
    }

    private ClientTerrainEffects() {}

    public static void onTerrainImpact(EnginePayloads.TerrainImpact msg) {
        if (msg == null) return;
        Minecraft mc;
        try {
            mc = Minecraft.getInstance();
        } catch (RuntimeException ignored) {
            return;
        }
        if (mc == null || mc.level == null) return;
        if (activeLevel != mc.level) {
            clearStateOnly();
            activeLevel = mc.level;
        }
        if (msg.decalStyle() != EnginePayloads.DECAL_NONE) {
            spawnDecal(msg.x(), msg.y(), msg.z(), msg.radius(), msg.decalStyle(), msg.tintArgb(), msg.durationSec());
        }
        if (msg.debrisCount() > 0) {
            spawnDebrisBurst(mc, mc.level, msg.x(), msg.y(), msg.z(), msg.radius(),
                    msg.debrisCount(), msg.dirX(), msg.dirY(), msg.dirZ());
        }
    }

    static void spawnDecal(double x, double y, double z, float radius, byte style, int tintArgb, float durationSec) {
        DecalSlot slot = findDecalSlot();
        slot.active = true;
        slot.x = x;
        slot.y = y;
        slot.z = z;
        slot.radius = Math.clamp(radius, 0.45f, 8.0f);
        slot.style = style;
        slot.tintArgb = tintArgb;
        slot.ageSec = 0.0;
        slot.prevAgeSec = 0.0;
        slot.durationSec = Math.max(0.25, durationSec);
    }

    private static DecalSlot findDecalSlot() {
        for (int i = 0; i < MAX_DECALS; i++) {
            int idx = (decalCursor + i) % MAX_DECALS;
            if (!DECALS[idx].active) {
                decalCursor = (idx + 1) % MAX_DECALS;
                return DECALS[idx];
            }
        }
        DecalSlot victim = DECALS[decalCursor];
        decalCursor = (decalCursor + 1) % MAX_DECALS;
        return victim;
    }

    private static DebrisPiece findDebrisSlot() {
        for (int i = 0; i < MAX_DEBRIS; i++) {
            int idx = (debrisCursor + i) % MAX_DEBRIS;
            if (!DEBRIS[idx].active) {
                debrisCursor = (idx + 1) % MAX_DEBRIS;
                return DEBRIS[idx];
            }
        }
        DebrisPiece victim = DEBRIS[debrisCursor];
        debrisCursor = (debrisCursor + 1) % MAX_DEBRIS;
        return victim;
    }

    private static void spawnDebrisBurst(
            Minecraft mc, ClientLevel level,
            double cx, double cy, double cz,
            float radius, int count,
            float dirX, float dirY, float dirZ
    ) {
        double dLen = Math.hypot(Math.hypot(dirX, dirY), dirZ);
        double nx = dLen > 1e-4 ? dirX / dLen : 0.0;
        double ny = dLen > 1e-4 ? dirY / dLen : 1.0;
        double nz = dLen > 1e-4 ? dirZ / dLen : 0.0;

        // Build tangent basis around eruption normal
        double tx, ty, tz;
        if (Math.abs(ny) < 0.92) {
            tx = -nz; ty = 0.0; tz = nx;
        } else {
            tx = 1.0; ty = 0.0; tz = 0.0;
        }
        double tLen = Math.hypot(Math.hypot(tx, ty), tz);
        if (tLen > 1e-6) { tx /= tLen; ty /= tLen; tz /= tLen; }
        double bx = ny * tz - nz * ty;
        double by = nz * tx - nx * tz;
        double bz = nx * ty - ny * tx;

        int capped = Math.clamp(count, 1, 48);
        double spreadRadius = Math.clamp(radius * 0.65, 0.35, 3.2);

        for (int i = 0; i < capped; i++) {
            double angle = nextDouble() * Math.TAU;
            double radial = Math.sqrt(nextDouble()) * spreadRadius;
            double sx = cx + (tx * Math.cos(angle) + bx * Math.sin(angle)) * radial;
            double sy = cy + (ty * Math.cos(angle) + by * Math.sin(angle)) * radial;
            double sz = cz + (tz * Math.cos(angle) + bz * Math.sin(angle)) * radial;

            BlockState sampled = sampleNearbySolidBlock(level, sx, sy, sz, nx, ny, nz, SCRATCH_POS);
            if (sampled == null || sampled.isAir()) continue;

            TextureAtlasSprite sprite;
            try {
                sprite = mc.getModelManager()
                        .getBlockStateModelSet()
                        .getParticleMaterial(sampled)
                        .sprite();
            } catch (RuntimeException ignored) {
                continue;
            }
            if (sprite == null) continue;

            int tintRgb = 0xFFFFFF;
            try {
                var tintSource = mc.getBlockColors().getTintSource(sampled, 0);
                if (tintSource != null) {
                    tintRgb = tintSource.colorAsTerrainParticle(sampled, level, SCRATCH_POS) & 0xFFFFFF;
                }
            } catch (RuntimeException ignored) {
            }

            DebrisPiece piece = findDebrisSlot();
            piece.active = true;
            piece.ageSec = 0.0;
            piece.prevAgeSec = 0.0;
            piece.durationSec = 0.85 + nextDouble() * 0.75;
            piece.bounces = 0;

            double spawnX = sx + nx * 0.14;
            double spawnY = sy + ny * 0.14;
            double spawnZ = sz + nz * 0.14;
            piece.prevX = piece.x = spawnX;
            piece.prevY = piece.y = spawnY;
            piece.prevZ = piece.z = spawnZ;

            double outSpeed = 2.6 + nextDouble() * 4.4;
            double upSpeed = 3.8 + nextDouble() * 5.2;
            double ca = Math.cos(angle), sa = Math.sin(angle);
            piece.vx = nx * upSpeed + (tx * ca + bx * sa) * outSpeed;
            piece.vy = ny * upSpeed + (ty * ca + by * sa) * outSpeed + (ny < 0.5 ? 2.6 + nextDouble() * 2.2 : 0.0);
            piece.vz = nz * upSpeed + (tz * ca + bz * sa) * outSpeed;

            piece.prevPitch = piece.pitch = nextDouble() * Math.TAU;
            piece.prevYaw = piece.yaw = nextDouble() * Math.TAU;
            piece.prevRoll = piece.roll = nextDouble() * Math.TAU;
            piece.vPitch = (nextDouble() - 0.5) * 14.0;
            piece.vYaw = (nextDouble() - 0.5) * 14.0;
            piece.vRoll = (nextDouble() - 0.5) * 14.0;

            double baseHalf = 0.075 + nextDouble() * 0.105;
            piece.halfX = baseHalf * (0.80 + nextDouble() * 0.45);
            piece.halfY = baseHalf * (0.65 + nextDouble() * 0.55);
            piece.halfZ = baseHalf * (0.80 + nextDouble() * 0.45);

            // Pick a crisp random sub-patch inside the block's real sprite so chunks look like jagged fragments
            float su0 = sprite.getU0(), su1 = sprite.getU1();
            float sv0 = sprite.getV0(), sv1 = sprite.getV1();
            float subSpan = 0.35f + (float) nextDouble() * 0.35f;
            float offU = (float) nextDouble() * (1.0f - subSpan);
            float offV = (float) nextDouble() * (1.0f - subSpan);
            piece.u0 = su0 + (su1 - su0) * offU;
            piece.u1 = su0 + (su1 - su0) * (offU + subSpan);
            piece.v0 = sv0 + (sv1 - sv0) * offV;
            piece.v1 = sv0 + (sv1 - sv0) * (offV + subSpan);
            piece.atlasId = sprite.atlasLocation() != null ? sprite.atlasLocation() : TextureAtlas.LOCATION_BLOCKS;
            piece.argb = 0xFF000000 | tintRgb;
        }
    }

    private static BlockState sampleNearbySolidBlock(
            ClientLevel level, double x, double y, double z,
            double nx, double ny, double nz, BlockPos.MutableBlockPos outPos
    ) {
        // First probe slightly into the surface opposite the normal (works for both floors and wall_slam!)
        outPos.set(Math.floor(x - nx * 0.45), Math.floor(y - ny * 0.45), Math.floor(z - nz * 0.45));
        BlockState state = level.getBlockState(outPos);
        if (!state.isAir() && !state.getCollisionShape(level, outPos).isEmpty()) {
            return state;
        }
        // Fallback: scan downward up to 3 blocks for ground beneath the impact
        int bx = (int) Math.floor(x);
        int by = (int) Math.floor(y);
        int bz = (int) Math.floor(z);
        for (int dy = 0; dy >= -3; dy--) {
            outPos.set(bx, by + dy, bz);
            state = level.getBlockState(outPos);
            if (!state.isAir() && !state.getCollisionShape(level, outPos).isEmpty()) {
                return state;
            }
        }
        return null;
    }

    static void tick(ClientLevel level) {
        if (level == null) {
            clearStateOnly();
            return;
        }
        if (activeLevel != level) {
            clearStateOnly();
            activeLevel = level;
        }

        for (int i = 0; i < MAX_DECALS; i++) {
            DecalSlot d = DECALS[i];
            if (!d.active) continue;
            d.prevAgeSec = d.ageSec;
            d.ageSec += 0.05;
            if (d.ageSec >= d.durationSec) {
                d.active = false;
            }
        }

        for (int i = 0; i < MAX_DEBRIS; i++) {
            DebrisPiece p = DEBRIS[i];
            if (!p.active) continue;
            p.prevX = p.x; p.prevY = p.y; p.prevZ = p.z;
            p.prevPitch = p.pitch; p.prevYaw = p.yaw; p.prevRoll = p.roll;
            p.prevAgeSec = p.ageSec;

            for (int s = 0; s < SUBSTEPS_PER_TICK; s++) {
                p.ageSec += SUBSTEP_DT;
                if (p.ageSec >= p.durationSec) {
                    p.active = false;
                    break;
                }
                p.vy += GRAVITY * SUBSTEP_DT;
                double drag = Math.exp(-0.45 * SUBSTEP_DT);
                p.vx *= drag;
                p.vz *= drag;

                double nextX = p.x + p.vx * SUBSTEP_DT;
                double nextY = p.y + p.vy * SUBSTEP_DT;
                double nextZ = p.z + p.vz * SUBSTEP_DT;

                if (p.vy < 0.0 && TERRAIN_SAMPLER.sampleMinecraft(level, nextX, p.y + 0.15, nextZ, 0.35, 0.85, TERRAIN_SAMPLE)) {
                    double floorY = TERRAIN_SAMPLE.surfaceY + p.halfY;
                    if (nextY <= floorY) {
                        nextY = floorY;
                        if (p.bounces < 2 && Math.abs(p.vy) > 1.6) {
                            p.vy = -p.vy * 0.36;
                            p.vx *= 0.62;
                            p.vz *= 0.62;
                            p.vPitch *= 0.55;
                            p.vYaw *= 0.55;
                            p.vRoll *= 0.55;
                            p.bounces++;
                        } else {
                            p.vy = 0.0;
                            p.vx *= 0.55;
                            p.vz *= 0.55;
                            p.vPitch *= 0.50;
                            p.vYaw *= 0.50;
                            p.vRoll *= 0.50;
                        }
                    }
                }
                p.x = nextX;
                p.y = nextY;
                p.z = nextZ;
                p.pitch += p.vPitch * SUBSTEP_DT;
                p.yaw += p.vYaw * SUBSTEP_DT;
                p.roll += p.vRoll * SUBSTEP_DT;
            }
        }
    }

    static VfxGeometry extract(ClientLevel level, CameraRenderState camera, float partialTick) {
        return extract(level, camera, partialTick, null, null);
    }

    static VfxGeometry extract(
            ClientLevel level, CameraRenderState camera, float partialTick,
            java.util.List<VfxGeometry> activeEffects, VfxFrameBudget frame
    ) {
        if (level == null || camera == null || camera.pos == null) return null;
        if (frame != null && !frame.fits(4)) return null;
        boolean any = false;
        for (int i = 0; i < MAX_DECALS; i++) {
            if (DECALS[i].active) { any = true; break; }
        }
        if (!any) {
            for (int i = 0; i < MAX_DEBRIS; i++) {
                if (DEBRIS[i].active) { any = true; break; }
            }
        }
        boolean lightPools = VfxRenderToggle.LIGHT_POOL.active() && activeEffects != null && !activeEffects.isEmpty();
        if (!any && lightPools) {
            for (int i = 0; i < activeEffects.size(); i++) {
                if (activeEffects.get(i).hasDynamicLight()) { any = true; break; }
            }
        }
        if (!any) return null;

        ensureTexturesRegistered();
        GEOMETRY.begin(camera, frame);
        double f = Math.clamp(partialTick, 0.0, 1.0);

        if (lightPools) {
            var lightBatch = GEOMETRY.batch(TEX_LIGHT_POOL, true);
            int emittedLights = 0;
            for (int i = activeEffects.size() - 1; i >= 0 && emittedLights < MAX_DYNAMIC_LIGHT_POOLS; i--) {
                if (!GEOMETRY.canBatch(4)) break;
                VfxGeometry src = activeEffects.get(i);
                if (!src.hasDynamicLight()) continue;
                double lx = src.dynLightX(), ly = src.dynLightY(), lz = src.dynLightZ();
                double groundY = findExposedSubCellTopY(level,
                        (int) Math.floor(lx), (int) Math.floor(ly), (int) Math.floor(lz),
                        0.5, 0.5, ly, 6, 5.5);
                if (Double.isNaN(groundY)) continue;
                double heightAbove = Math.max(0.0, ly - groundY);
                double atten = computeLightHeightAttenuation(heightAbove, 6.5);
                if (atten <= 0.03) continue;
                int baseA = Math.clamp((int) Math.round(ARGB.alpha(src.dynLightArgb()) * 0.62 * atten), 0, 165);
                if (baseA <= 3) continue;
                int lightCol = (baseA << 24) | (src.dynLightArgb() & 0xFFFFFF);
                double poolRadius = Math.clamp(src.dynLightRadius() * (0.85 + 0.30 * atten), 1.8, 5.4);
                appendLightPool(GEOMETRY, lightBatch, level, lx, groundY, lz, poolRadius, lightCol);
                emittedLights++;
            }
        }

        for (int i = 0; i < MAX_DECALS; i++) {
            DecalSlot d = DECALS[i];
            if (!d.active) continue;
            if (!GEOMETRY.canBatch(4)) break;
            double age = d.prevAgeSec + (d.ageSec - d.prevAgeSec) * f;
            double alphaMul = computeDecalAlpha(age, d.durationSec);
            if (alphaMul <= 1e-3) continue;

            Identifier tex = textureForStyle(d.style);
            boolean additive = d.style == EnginePayloads.DECAL_ARCANE_RUNE;
            var batch = GEOMETRY.batch(tex, additive);
            int baseAlpha = ARGB.alpha(d.tintArgb);
            if (baseAlpha == 0) baseAlpha = 235;
            int color = (Math.clamp((int) Math.round(baseAlpha * alphaMul), 0, 255) << 24) | (d.tintArgb & 0xFFFFFF);
            appendTerrainDecal(GEOMETRY, batch, level, d.x, d.y, d.z, d.radius, color);
        }

        for (int i = 0; i < MAX_DEBRIS; i++) {
            DebrisPiece p = DEBRIS[i];
            if (!p.active) continue;
            if (!GEOMETRY.canBatch(4)) break;
            double age = p.prevAgeSec + (p.ageSec - p.prevAgeSec) * f;
            double scale = computeDebrisScale(age, p.durationSec);
            if (scale <= 1e-3) continue;

            double x = p.prevX + (p.x - p.prevX) * f;
            double y = p.prevY + (p.y - p.prevY) * f;
            double z = p.prevZ + (p.z - p.prevZ) * f;
            double pitch = p.prevPitch + (p.pitch - p.prevPitch) * f;
            double yaw = p.prevYaw + (p.yaw - p.prevYaw) * f;
            double roll = p.prevRoll + (p.roll - p.prevRoll) * f;

            // Right-handed Euler basis R, U, F (zero allocation)
            double cy = Math.cos(yaw), sy = Math.sin(yaw);
            double cp = Math.cos(pitch), sp = Math.sin(pitch);
            double cr = Math.cos(roll), sr = Math.sin(roll);

            double rx = cy * cr + sy * sp * sr;
            double ry = cp * sr;
            double rz = -sy * cr + cy * sp * sr;

            double ux = -cy * sr + sy * sp * cr;
            double uy = cp * cr;
            double uz = sy * sr + cy * sp * cr;

            double fx = sy * cp;
            double fy = -sp;
            double fz = cy * cp;

            var batch = GEOMETRY.meshBatch(p.atlasId, false);
            GEOMETRY.texturedBox3D(batch, x, y, z,
                    p.halfX * scale, p.halfY * scale, p.halfZ * scale,
                    rx, ry, rz, ux, uy, uz, fx, fy, fz,
                    p.u0, p.v0, p.u1, p.v1, p.argb);
        }

        return GEOMETRY.hasGeometry() ? GEOMETRY : null;
    }

    /**
     * Projects a terrain-conforming decal onto every exposed solid sub-cell top-face (0.5×0.5 resolution)
     * and wraps vertical step risers seamlessly across stairs, slabs, and hills with zero heap allocation.
     */
    static void appendTerrainDecal(
            VfxGeometry geometry, VfxGeometry.QuadBatch batch,
            ClientLevel level, double cx, double cy, double cz,
            double radius, int color
    ) {
        if (level == null || radius <= 0.1 || ARGB.alpha(color) == 0) return;
        double r = Math.min(radius, 8.0);
        int minSx = (int) Math.floor((cx - r) * 2.0);
        int maxSx = (int) Math.floor((cx + r) * 2.0);
        int minSz = (int) Math.floor((cz - r) * 2.0);
        int maxSz = (int) Math.floor((cz + r) * 2.0);
        int gw = maxSx - minSx + 1;
        int gh = maxSz - minSz + 1;
        if (gw <= 0 || gh <= 0 || gw > MAX_SUBGRID_DIM || gh > MAX_SUBGRID_DIM) return;

        int refBy = (int) Math.floor(cy);
        double maxVertReach = Math.max(3.5, r + 1.0);
        int scanRange = Math.clamp((int) Math.ceil(maxVertReach) + 1, 4, 8);

        // Pass 1: Sample exact 0.5×0.5 sub-cell surface heightmap (exact for stairs, slabs, inner/outer corners)
        for (int gz = 0; gz < gh; gz++) {
            int sz = minSz + gz;
            double z0 = Math.max(sz * 0.5, cz - r);
            double z1 = Math.min(sz * 0.5 + 0.5, cz + r);
            int bz = Math.floorDiv(sz, 2);
            double lz = (sz & 1) == 0 ? 0.25 : 0.75;
            int rowBase = gz * gw;
            for (int gx = 0; gx < gw; gx++) {
                int sx = minSx + gx;
                double x0 = Math.max(sx * 0.5, cx - r);
                double x1 = Math.min(sx * 0.5 + 0.5, cx + r);
                if (x1 - x0 <= 1e-4 || z1 - z0 <= 1e-4) {
                    CELL_HEIGHT[rowBase + gx] = Double.NaN;
                    continue;
                }
                double nearX = Math.clamp(cx, x0, x1) - cx;
                double nearZ = Math.clamp(cz, z0, z1) - cz;
                if (nearX * nearX + nearZ * nearZ > r * r) {
                    CELL_HEIGHT[rowBase + gx] = Double.NaN;
                    continue;
                }
                int bx = Math.floorDiv(sx, 2);
                double lx = (sx & 1) == 0 ? 0.25 : 0.75;
                CELL_HEIGHT[rowBase + gx] = findExposedSubCellTopY(
                        level, bx, refBy, bz, lx, lz, cy, scanRange, maxVertReach);
            }
        }

        // Pass 2: Emit horizontal treads + seamless vertical step risers between adjacent height steps
        int riserColor = (Math.clamp((int) Math.round(ARGB.alpha(color) * 0.78), 0, 255) << 24) | (color & 0xFFFFFF);
        for (int gz = 0; gz < gh; gz++) {
            int sz = minSz + gz;
            double z0 = Math.max(sz * 0.5, cz - r);
            double z1 = Math.min(sz * 0.5 + 0.5, cz + r);
            int rowBase = gz * gw;
            for (int gx = 0; gx < gw; gx++) {
                double myY = CELL_HEIGHT[rowBase + gx];
                if (Double.isNaN(myY)) continue;

                int sx = minSx + gx;
                double x0 = Math.max(sx * 0.5, cx - r);
                double x1 = Math.min(sx * 0.5 + 0.5, cx + r);
                double yTop = myY + SURFACE_LIFT;
                float u0 = (float) computeDecalUv(x0, cx, r);
                float u1 = (float) computeDecalUv(x1, cx, r);
                float v0 = (float) computeDecalUv(z0, cz, r);
                float v1 = (float) computeDecalUv(z1, cz, r);

                // Horizontal tread (+Y CCW)
                geometry.texturedQuad(batch,
                        x0, yTop, z1, u0, v1, color,
                        x1, yTop, z1, u1, v1, color,
                        x1, yTop, z0, u1, v0, color,
                        x0, yTop, z0, u0, v0, color);

                // +Z vertical riser (south neighbor lower)
                if (gz + 1 < gh) {
                    double nY = CELL_HEIGHT[(gz + 1) * gw + gx];
                    if (!Double.isNaN(nY) && myY - nY > 0.05 && myY - nY <= 1.15) {
                        double yBot = nY + SURFACE_LIFT;
                        double zFace = z1 + RISER_LIFT;
                        geometry.texturedQuad(batch,
                                x0, yBot, zFace, u0, v1, riserColor,
                                x1, yBot, zFace, u1, v1, riserColor,
                                x1, yTop, zFace, u1, v1, riserColor,
                                x0, yTop, zFace, u0, v1, riserColor);
                    }
                }
                // -Z vertical riser (north neighbor lower)
                if (gz > 0) {
                    double nY = CELL_HEIGHT[(gz - 1) * gw + gx];
                    if (!Double.isNaN(nY) && myY - nY > 0.05 && myY - nY <= 1.15) {
                        double yBot = nY + SURFACE_LIFT;
                        double zFace = z0 - RISER_LIFT;
                        geometry.texturedQuad(batch,
                                x1, yBot, zFace, u1, v0, riserColor,
                                x0, yBot, zFace, u0, v0, riserColor,
                                x0, yTop, zFace, u0, v0, riserColor,
                                x1, yTop, zFace, u1, v0, riserColor);
                    }
                }
                // +X vertical riser (east neighbor lower)
                if (gx + 1 < gw) {
                    double nY = CELL_HEIGHT[rowBase + gx + 1];
                    if (!Double.isNaN(nY) && myY - nY > 0.05 && myY - nY <= 1.15) {
                        double yBot = nY + SURFACE_LIFT;
                        double xFace = x1 + RISER_LIFT;
                        geometry.texturedQuad(batch,
                                xFace, yBot, z1, u1, v1, riserColor,
                                xFace, yBot, z0, u1, v0, riserColor,
                                xFace, yTop, z0, u1, v0, riserColor,
                                xFace, yTop, z1, u1, v1, riserColor);
                    }
                }
                // -X vertical riser (west neighbor lower)
                if (gx > 0) {
                    double nY = CELL_HEIGHT[rowBase + gx - 1];
                    if (!Double.isNaN(nY) && myY - nY > 0.05 && myY - nY <= 1.15) {
                        double yBot = nY + SURFACE_LIFT;
                        double xFace = x0 - RISER_LIFT;
                        geometry.texturedQuad(batch,
                                xFace, yBot, z0, u0, v0, riserColor,
                                xFace, yBot, z1, u0, v1, riserColor,
                                xFace, yTop, z1, u0, v1, riserColor,
                                xFace, yTop, z0, u0, v0, riserColor);
                    }
                }
            }
        }
    }

    /**
     * Projects a terrain-conforming untextured ring/fill onto stepped ground (0.5×0.5 stair-exact) for AOE telegraphs.
     */
    static void appendTerrainTelegraphFill(
            VfxGeometry geometry, ClientLevel level,
            double cx, double cy, double cz, double radius, int rimArgb, int fillArgb
    ) {
        if (level == null || radius <= 0.25) return;
        double r = Math.min(radius, 8.0);
        double innerR = Math.max(0.05, r - Math.clamp(r * 0.14, 0.18, 0.50));
        int minSx = (int) Math.floor((cx - r) * 2.0);
        int maxSx = (int) Math.floor((cx + r) * 2.0);
        int minSz = (int) Math.floor((cz - r) * 2.0);
        int maxSz = (int) Math.floor((cz + r) * 2.0);
        int refBy = (int) Math.floor(cy);
        double maxVertReach = Math.max(3.0, r * 0.85);
        int scanRange = Math.clamp((int) Math.ceil(maxVertReach) + 1, 3, 7);
        var batch = geometry.batch(null, false);

        for (int sx = minSx; sx <= maxSx; sx++) {
            double x0 = Math.max(sx * 0.5, cx - r);
            double x1 = Math.min(sx * 0.5 + 0.5, cx + r);
            if (x1 - x0 <= 1e-4) continue;
            int bx = Math.floorDiv(sx, 2);
            double lx = (sx & 1) == 0 ? 0.25 : 0.75;
            for (int sz = minSz; sz <= maxSz; sz++) {
                double z0 = Math.max(sz * 0.5, cz - r);
                double z1 = Math.min(sz * 0.5 + 0.5, cz + r);
                if (z1 - z0 <= 1e-4) continue;

                double midX = (x0 + x1) * 0.5 - cx;
                double midZ = (z0 + z1) * 0.5 - cz;
                if (midX * midX + midZ * midZ > r * r) continue;

                int bz = Math.floorDiv(sz, 2);
                double lz = (sz & 1) == 0 ? 0.25 : 0.75;
                double surfaceY = findExposedSubCellTopY(level, bx, refBy, bz, lx, lz, cy, scanRange, maxVertReach);
                if (Double.isNaN(surfaceY)) continue;

                int c0 = telegraphVertexColor(x0 - cx, z1 - cz, innerR, r, rimArgb, fillArgb);
                int c1 = telegraphVertexColor(x1 - cx, z1 - cz, innerR, r, rimArgb, fillArgb);
                int c2 = telegraphVertexColor(x1 - cx, z0 - cz, innerR, r, rimArgb, fillArgb);
                int c3 = telegraphVertexColor(x0 - cx, z0 - cz, innerR, r, rimArgb, fillArgb);
                double y = surfaceY + SURFACE_LIFT + 0.004;
                geometry.texturedQuad(batch,
                        x0, y, z1, 0f, 1f, c0,
                        x1, y, z1, 1f, 1f, c1,
                        x1, y, z0, 1f, 0f, c2,
                        x0, y, z0, 0f, 0f, c3);
            }
        }
    }

    private static int telegraphVertexColor(double dx, double dz, double innerR, double outerR, int rimArgb, int fillArgb) {
        double d = Math.hypot(dx, dz);
        if (d > outerR) return fillArgb & 0x00FFFFFF;
        if (d >= innerR) {
            double t = Math.clamp((d - innerR) / Math.max(1e-4, outerR - innerR), 0.0, 1.0);
            int a = (int) Math.round(ARGB.alpha(fillArgb) + (ARGB.alpha(rimArgb) - ARGB.alpha(fillArgb)) * t);
            return (Math.clamp(a, 0, 255) << 24) | (rimArgb & 0xFFFFFF);
        }
        return fillArgb;
    }

    /**
     * Fast 1×1 block terrain projection for soft dynamic light pools (~30× cheaper than 0.5×0.5 stair decals).
     */
    private static void appendLightPool(
            VfxGeometry geometry, VfxGeometry.QuadBatch batch,
            ClientLevel level, double cx, double cy, double cz,
            double radius, int color
    ) {
        if (level == null || radius <= 0.1 || ARGB.alpha(color) == 0) return;
        double r = Math.min(radius, 6.0);
        int minBx = (int) Math.floor(cx - r);
        int maxBx = (int) Math.floor(cx + r);
        int minBz = (int) Math.floor(cz - r);
        int maxBz = (int) Math.floor(cz + r);
        int refBy = (int) Math.floor(cy);

        for (int bz = minBz; bz <= maxBz; bz++) {
            double z0 = Math.max(bz, cz - r);
            double z1 = Math.min(bz + 1.0, cz + r);
            if (z1 - z0 <= 1e-4) continue;
            float v0 = (float) computeDecalUv(z0, cz, r);
            float v1 = (float) computeDecalUv(z1, cz, r);
            for (int bx = minBx; bx <= maxBx; bx++) {
                double x0 = Math.max(bx, cx - r);
                double x1 = Math.min(bx + 1.0, cx + r);
                if (x1 - x0 <= 1e-4) continue;
                double nearX = Math.clamp(cx, x0, x1) - cx;
                double nearZ = Math.clamp(cz, z0, z1) - cz;
                if (nearX * nearX + nearZ * nearZ > r * r) continue;

                double topY = findExposedSubCellTopY(level, bx, refBy, bz, 0.5, 0.5, cy, 3, 3.0);
                if (Double.isNaN(topY)) continue;

                double yTop = topY + SURFACE_LIFT;
                float u0 = (float) computeDecalUv(x0, cx, r);
                float u1 = (float) computeDecalUv(x1, cx, r);
                geometry.texturedQuad(batch,
                        x0, yTop, z1, u0, v1, color,
                        x1, yTop, z1, u1, v1, color,
                        x1, yTop, z0, u1, v0, color,
                        x0, yTop, z0, u0, v0, color);
            }
        }
    }

    /**
     * Queries the exact collision shape at local sub-cell {@code (lx, lz)} inside {@code (bx, bz)},
     * returning the exposed top surface Y closest to {@code centerY} within {@code maxVertReach}.
     */
    private static double findExposedSubCellTopY(
            ClientLevel level, int bx, int refBy, int bz,
            double lx, double lz, double centerY, int scanRange, double maxVertReach
    ) {
        double bestY = Double.NaN;
        double bestDist = Double.MAX_VALUE;
        for (int dy = scanRange; dy >= -scanRange; dy--) {
            int y = refBy + dy;
            // Early exit once scanning below centerY cannot possibly beat an already found surface
            if (!Double.isNaN(bestY) && (y + 1.0) < centerY && (centerY - (y + 1.0)) >= bestDist) {
                break;
            }
            SCRATCH_POS.set(bx, y, bz);
            BlockState state = level.getBlockState(SCRATCH_POS);
            if (state.isAir()) continue;

            double maxLocalY;
            if (state.isCollisionShapeFullBlock(level, SCRATCH_POS)) {
                maxLocalY = 1.0;
            } else {
                VoxelShape shape = state.getCollisionShape(level, SCRATCH_POS);
                if (shape.isEmpty()) continue;
                maxLocalY = sampleSubCellMaxY(shape, lx, lz);
                if (Double.isNaN(maxLocalY) || maxLocalY <= 0.0) continue;
            }

            // Check if the block directly above seals off this exact (lx, lz) quadrant
            if (maxLocalY >= 0.999) {
                SCRATCH_ABOVE.set(bx, y + 1, bz);
                BlockState above = level.getBlockState(SCRATCH_ABOVE);
                if (!above.isAir()) {
                    if (above.isCollisionShapeFullBlock(level, SCRATCH_ABOVE)) {
                        continue;
                    }
                    VoxelShape aboveShape = above.getCollisionShape(level, SCRATCH_ABOVE);
                    if (!aboveShape.isEmpty()) {
                        double aboveMinY = sampleSubCellMinY(aboveShape, lx, lz);
                        if (!Double.isNaN(aboveMinY) && aboveMinY <= 0.01) {
                            continue;
                        }
                    }
                }
            }
            double candY = y + maxLocalY;
            double dist = Math.abs(candY - centerY);
            if (dist <= maxVertReach && dist < bestDist) {
                bestDist = dist;
                bestY = candY;
            }
        }
        return bestY;
    }

    static double sampleSubCellMaxY(VoxelShape shape, double localX, double localZ) {
        boxQueryX = localX;
        boxQueryZ = localZ;
        boxQueryHit = false;
        shape.forAllBoxes(SUBCELL_BOX_QUERY);
        return boxQueryHit ? boxQueryMaxY : Double.NaN;
    }

    static double sampleSubCellMinY(VoxelShape shape, double localX, double localZ) {
        boxQueryX = localX;
        boxQueryZ = localZ;
        boxQueryHit = false;
        shape.forAllBoxes(SUBCELL_BOX_QUERY);
        return boxQueryHit ? boxQueryMinY : Double.NaN;
    }

    static double computeDecalUv(double worldCoord, double center, double radius) {
        if (radius <= 1e-6) return 0.5;
        return Math.clamp(0.5 + (worldCoord - center) / (2.0 * radius), 0.0, 1.0);
    }

    static double computeDecalAlpha(double age, double duration) {
        if (duration <= 1e-6 || age < 0.0 || age >= duration) return 0.0;
        double fadeIn = Math.clamp(age / Math.min(0.10, duration * 0.2), 0.0, 1.0);
        double rem = (duration - age) / Math.max(0.15, duration * 0.35);
        double fadeOut = Math.clamp(rem, 0.0, 1.0);
        return fadeIn * fadeOut * fadeOut * (3.0 - 2.0 * fadeOut);
    }

    static double computeDebrisScale(double age, double duration) {
        if (duration <= 1e-6 || age < 0.0 || age >= duration) return 0.0;
        double tau = age / duration;
        if (tau <= 0.72) return 1.0;
        double t = (1.0 - tau) / 0.28;
        return Math.clamp(t * t * (3.0 - 2.0 * t), 0.0, 1.0);
    }

    /** Smooth inverse-quadratic height falloff for dynamic terrain-projected VFX light pools. */
    static double computeLightHeightAttenuation(double heightAboveGround, double maxHeight) {
        if (maxHeight <= 1e-6 || heightAboveGround >= maxHeight) return 0.0;
        double h = Math.max(0.0, heightAboveGround);
        double t = 1.0 - (h / maxHeight);
        return (t * t) / (1.0 + 0.14 * h * h);
    }

    private static Identifier textureForStyle(byte style) {
        return switch (style) {
            case EnginePayloads.DECAL_ARCANE_RUNE -> TEX_DECAL_RUNE;
            case EnginePayloads.DECAL_FROST_CRACK -> TEX_DECAL_FROST;
            default -> TEX_DECAL_CRATER;
        };
    }

    static void clear() {
        clearStateOnly();
        releaseTextures();
    }

    static void clearForLevel(ClientLevel level) {
        if (activeLevel == level) clearStateOnly();
    }

    static void clearStateOnly() {
        activeLevel = null;
        for (int i = 0; i < MAX_DECALS; i++) DECALS[i].active = false;
        for (int i = 0; i < MAX_DEBRIS; i++) DEBRIS[i].active = false;
    }

    static int activeDecalCountForTest() {
        int c = 0;
        for (DecalSlot d : DECALS) if (d.active) c++;
        return c;
    }

    private static void ensureTexturesRegistered() {
        if (texturesRegistered) return;
        Minecraft mc;
        try {
            mc = Minecraft.getInstance();
        } catch (RuntimeException ignored) {
            return;
        }
        if (mc == null || mc.getTextureManager() == null) return;
        var tm = mc.getTextureManager();
        tm.register(TEX_DECAL_CRATER, new DynamicTexture(() -> "runrender_decal_crater", generateDecalTexture(EnginePayloads.DECAL_CRATER)));
        tm.register(TEX_DECAL_RUNE, new DynamicTexture(() -> "runrender_decal_rune", generateDecalTexture(EnginePayloads.DECAL_ARCANE_RUNE)));
        tm.register(TEX_DECAL_FROST, new DynamicTexture(() -> "runrender_decal_frost", generateDecalTexture(EnginePayloads.DECAL_FROST_CRACK)));
        tm.register(TEX_LIGHT_POOL, new DynamicTexture(() -> "runrender_terrain_light_pool", generateLightPoolTexture()));
        texturesRegistered = true;
    }

    static void releaseTextures() {
        if (!texturesRegistered) return;
        Minecraft mc = null;
        try {
            mc = Minecraft.getInstance();
        } catch (RuntimeException ignored) {
        }
        if (mc != null && mc.getTextureManager() != null) {
            var tm = mc.getTextureManager();
            tm.release(TEX_DECAL_CRATER);
            tm.release(TEX_DECAL_RUNE);
            tm.release(TEX_DECAL_FROST);
            tm.release(TEX_LIGHT_POOL);
        }
        texturesRegistered = false;
    }

    private static NativeImage generateLightPoolTexture() {
        int size = 64;
        NativeImage img = new NativeImage(size, size, false);
        for (int y = 0; y < size; y++) {
            double ny = ((y + 0.5) / size) * 2.0 - 1.0;
            for (int x = 0; x < size; x++) {
                double nx = ((x + 0.5) / size) * 2.0 - 1.0;
                double r = Math.hypot(nx, ny);
                double falloff = Math.clamp(1.0 - r, 0.0, 1.0);
                double glow = Math.pow(falloff, 1.55) * (0.72 + 0.28 * falloff);
                int a = Math.clamp((int) Math.round(glow * 255.0), 0, 255);
                img.setPixel(x, y, (a << 24) | 0xFFFFFF);
            }
        }
        return img;
    }

    private static NativeImage generateDecalTexture(byte style) {
        int size = 128;
        NativeImage img = new NativeImage(size, size, false);
        for (int y = 0; y < size; y++) {
            double ny = ((y + 0.5) / size) * 2.0 - 1.0;
            for (int x = 0; x < size; x++) {
                double nx = ((x + 0.5) / size) * 2.0 - 1.0;
                double r = Math.hypot(nx, ny);
                double angle = Math.atan2(ny, nx);
                int argb = 0;
                if (r < 0.98) {
                    double outerFade = Math.clamp((0.98 - r) / 0.14, 0.0, 1.0);
                    argb = switch (style) {
                        case EnginePayloads.DECAL_ARCANE_RUNE -> {
                            double outerRing = Math.exp(-Math.pow((r - 0.86) / 0.035, 2.0));
                            double innerRing = Math.exp(-Math.pow((r - 0.62) / 0.025, 2.0));
                            double coreRing = Math.exp(-Math.pow((r - 0.24) / 0.028, 2.0));
                            double spokes = Math.pow(Math.abs(Math.cos(angle * 4.0)), 14.0) * (r > 0.24 && r < 0.86 ? 0.85 : 0.0);
                            double ticks = Math.pow(Math.abs(Math.sin(angle * 16.0)), 8.0) * (r > 0.65 && r < 0.82 ? 0.90 : 0.0);
                            double glow = Math.clamp((outerRing + innerRing * 0.85 + coreRing * 0.75 + spokes + ticks + (1.0 - r) * 0.14) * outerFade, 0.0, 1.0);
                            int a = Math.clamp((int) Math.round(glow * 245.0), 0, 255);
                            int lum = Math.clamp((int) Math.round((0.55 + 0.45 * glow) * 255.0), 0, 255);
                            yield (a << 24) | (lum << 16) | (lum << 8) | lum;
                        }
                        case EnginePayloads.DECAL_FROST_CRACK -> {
                            double jitter = 0.08 * Math.sin(r * 18.0);
                            double crack1 = Math.pow(1.0 - Math.abs(Math.sin((angle + jitter) * 3.0)), 10.0);
                            double crack2 = Math.pow(1.0 - Math.abs(Math.sin((angle - jitter * 1.4) * 5.0 + 0.6)), 12.0);
                            double rim = Math.exp(-Math.pow((r - 0.82) / 0.10, 2.0)) * 0.55;
                            double core = Math.clamp((1.0 - r) * 0.42, 0.0, 0.42);
                            double inten = Math.clamp((Math.max(crack1, crack2) * 0.95 + rim + core) * outerFade, 0.0, 1.0);
                            int a = Math.clamp((int) Math.round(inten * 230.0), 0, 255);
                            int lum = Math.clamp((int) Math.round((0.72 + 0.28 * inten) * 255.0), 0, 255);
                            yield (a << 24) | (lum << 16) | (lum << 8) | lum;
                        }
                        default -> { // CRATER_CRACK: bold charred impact depression + crisp glowing radial fissures
                            double wave = 0.12 * Math.sin(r * 16.0 + angle * 2.0);
                            double c1 = Math.pow(1.0 - Math.abs(Math.sin((angle + wave) * 4.0)), 6.0);
                            double c2 = Math.pow(1.0 - Math.abs(Math.sin((angle - wave) * 6.0 + 0.9)), 7.0) * 0.85;
                            double ringCrack = Math.exp(-Math.pow((r - 0.56 + 0.05 * Math.sin(angle * 5.0)) / 0.045, 2.0)) * 0.88;
                            double cracks = Math.max(Math.max(c1, c2), ringCrack);
                            double glowHalo = Math.max(
                                    Math.pow(1.0 - Math.abs(Math.sin((angle + wave) * 4.0)), 2.5) * 0.45,
                                    Math.exp(-Math.pow((r - 0.22) / 0.18, 2.0)) * 0.55);
                            double scorch = Math.clamp((1.0 - r / 0.90) * 0.72, 0.0, 0.72);
                            double fissure = Math.clamp((cracks + glowHalo * 0.55) * Math.clamp(1.12 - r * 0.42, 0.0, 1.0), 0.0, 1.0);
                            double alpha = Math.clamp(Math.max(scorch, fissure) * outerFade, 0.0, 1.0);
                            double bright = Math.clamp(0.18 + fissure * 0.82, 0.0, 1.0);
                            int a = Math.clamp((int) Math.round(alpha * 245.0), 0, 255);
                            int lum = Math.clamp((int) Math.round(bright * 255.0), 0, 255);
                            yield (a << 24) | (lum << 16) | (lum << 8) | lum;
                        }
                    };
                }
                img.setPixel(x, y, argb);
            }
        }
        return img;
    }

    private static double nextDouble() {
        rngState = (rngState * 0x5DEECE66DL + 0xBL) & ((1L << 48) - 1L);
        return (rngState >>> 24) / (double) (1L << 24);
    }

    private static final class DecalSlot {
        boolean active;
        double x, y, z;
        float radius;
        byte style;
        int tintArgb;
        double prevAgeSec, ageSec, durationSec;
    }

    private static final class DebrisPiece {
        boolean active;
        double prevX, prevY, prevZ;
        double x, y, z;
        double vx, vy, vz;
        double prevPitch, prevYaw, prevRoll;
        double pitch, yaw, roll;
        double vPitch, vYaw, vRoll;
        double halfX, halfY, halfZ;
        float u0, v0, u1, v1;
        Identifier atlasId;
        int argb;
        double prevAgeSec, ageSec, durationSec;
        int bounces;
    }
}
