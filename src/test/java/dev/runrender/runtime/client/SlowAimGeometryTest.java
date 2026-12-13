package dev.runrender.runtime.client;

import com.google.gson.internal.UnsafeAllocator;
import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.rules.BallisticMotionMath;
import dev.runrender.engine.rules.ProjectileKinematics;
import dev.runrender.runtime.SkillAimQueries;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

final class SlowAimGeometryTest {
    private static final class EmptyLevel extends ClientLevel {
        int sweeps;
        private EmptyLevel() { super(null, null, null, null, 0, 0, null, false, 0, 0); }
        @Override public boolean isLoaded(BlockPos pos) { return true; }
        @Override public BlockHitResult clip(ClipContext context) {
            sweeps++;
            return BlockHitResult.miss(context.getTo(), Direction.UP, BlockPos.ZERO);
        }
        @Override public List<Entity> getEntities(Entity except, AABB bounds, Predicate<? super Entity> predicate) {
            return List.of();
        }
    }

    private static Field field(Class<?> owner, String name) throws ReflectiveOperationException {
        var f = owner.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    @Test
    void onlyCompletedArcGetsAnAreaRingEvenWhenBothPathsCompressToTwoPoints() throws Exception {
        var spec = SkillJsonReader.parseSkill("""
                {"id":"test:arc","stage":{"motion":{"mode":"ARC","speed_per_tick":0.015625,
                 "max_range":8,"arc_height":0},"detector":{"shape":"POINT_SPHERE","radius":1}},
                 "vfx":{"asset":"test:sample"}}
                """).toAimPreviewSpec();
        var level = UnsafeAllocator.INSTANCE.newInstance(EmptyLevel.class);
        var renderer = EngineTelegraphRenderer.class;
        var current = field(renderer, "current");
        var saved = current.get(null);
        var type = current.getType();
        var ctor = type.getDeclaredConstructor();
        ctor.setAccessible(true);
        var frame = ctor.newInstance();
        field(type, "spec").set(frame, spec);
        field(type, "ny").setDouble(frame, 1);
        var path = (SkillAimQueries.OrbPath) field(type, "orb").get(frame);
        var prior = ctor.newInstance();
        field(type, "spec").set(prior, spec);
        var history = (SkillAimQueries.OrbPath) field(type, "orb").get(prior);
        var smooth = type.getDeclaredMethod("canInterpolate", type);
        smooth.setAccessible(true);
        var geometry = (VfxGeometry) field(renderer, "GEOMETRY").get(null);
        var draw = renderer.getDeclaredMethod("drawAim", float.class);
        draw.setAccessible(true);
        var camera = new CameraRenderState();
        camera.pos = new Vec3(0, 1, -2);
        camera.orientation = new Quaternionf();
        try {
            current.set(null, frame);
            for (double distance : new double[]{8, 255.0 / 64}) {
                level.sweeps = 0;
                SkillAimQueries.previewArcPath(level, null, Vec3.ZERO, new Vec3(0, 0, distance), spec,
                        new BlockPos.MutableBlockPos(), new ProjectileKinematics.ProbeHit(),
                        new BallisticMotionMath.StepResult(), path);
                assertEquals(2, path.count());
                field(type, "endZ").setDouble(frame, path.z(1));
                geometry.begin(camera);
                draw.invoke(null, 1f);
                assertTrue(geometry.ribbonQuads > 0);
                assertEquals(distance < 8, geometry.radialQuads > 0, "Only the sampled endpoint gets a ring");
                assertEquals(255, level.sweeps);
                if (distance == 8) history.copyFrom(path);
                assertEquals(distance == 8, smooth.invoke(frame, prior), "Never blend a prefix into a landing point");
            }
        } finally {
            current.set(null, saved);
            geometry.begin(camera);
        }
    }
}
