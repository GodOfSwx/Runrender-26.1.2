package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.playback.SkillSession;
import dev.runrender.presentation.RenderSnapshot;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class HandAnchorInterpolationTest {
    @Test
    void bothHandsKeepTheSameAnchorForElementsAndVolumesAcrossPartialTicks() {
        var definition = VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:hand","phases":{"follow":{"duration":2,"elements":[
                  {"id":"face","duration":2,"plane":{"width":1,"height":1}},
                  {"id":"mist","duration":2,"volume":{"shape":"SPHERE","radius":1,"density":1,"slices":8,"grid":6}}
                ]}}}
                """);
        var out = RenderSnapshot.createDefault();
        for (HumanoidArm main : HumanoidArm.values()) {
            for (boolean offHand : new boolean[]{false, true}) {
                // A real LivingEntity without a world; the pose path only reads its transform.
                var model = new ArmorStand(EntityType.ARMOR_STAND, null) {
                    @Override public HumanoidArm getMainArm() { return main; }
                };
                model.setPos(2, 3, 4);
                model.xo = 2;
                model.yo = 3;
                model.zo = 4;
                model.yBodyRot = model.yBodyRotO = 42;
                model.yHeadRot = model.yHeadRotO = 179;
                model.setXRot(-25);
                model.xRotO = -25;
                model.attackAnim = model.oAttackAnim = .2F;
                var space = new VfxPlayback.DynamicSpace(Vec3.ZERO, VfxPlayback.Placement.horizontal(0), 1, false);
                space.useHandAnchor(offHand);
                space.rightOffset = .15;
                space.upOffset = .2;
                space.forwardOffset = .25;
                space.syncEntityAnchor(model);
                var session = SkillSession.create(definition, space);
                session.start();
                model.setPos(4, 5, 8);
                model.yBodyRot = 52;
                model.yHeadRot = -167;
                model.setXRot(20);
                model.attackAnim = .8F;
                space.syncEntityAnchor(model);
                space.shiftTickAnchor();
                session.tick(VfxPlayback.TICK_SECONDS);
                for (float f : new float[]{0, .25F, .5F, .875F, 1}) {
                    session.sample(f, out);
                    space.applyEntityAnchor(out, f, f, model);
                    double body = Math.toRadians(Mth.rotLerp(f, model.yBodyRotO, model.yBodyRot));
                    double lateral = (main == HumanoidArm.RIGHT ^ offHand) ? .36 : -.36;
                    var view = VfxPlayback.Placement.fromYawPitch(model.getViewYRot(f), model.getViewXRot(f));
                    var expected = model.getPosition(f)
                            .add(-Math.cos(body) * lateral - Math.sin(body) * .1, model.getBbHeight() * .72,
                                    -Math.sin(body) * lateral + Math.cos(body) * .1)
                            .add(view.forward().scale(.45 + .55 * Math.sin(model.getAttackAnim(f) * Math.PI) + .25))
                            .add(view.right().scale(-.15)).add(view.up().scale(.2));
                    var el = out.elements();
                    var vol = out.volumes();
                    if (f == 1) {
                        assertEquals(expected.x, space.ox, 1e-6);
                        assertEquals(expected.y, space.oy, 1e-6);
                        assertEquals(expected.z, space.oz, 1e-6);
                    }
                    assertEquals(1, vol.count());
                    assertEquals(expected.x, el.x(0), 1e-6);
                    assertEquals(expected.y, el.y(0), 1e-6);
                    assertEquals(expected.z, el.z(0), 1e-6);
                    assertEquals(expected.x, vol.x(0), 1e-6);
                    assertEquals(expected.y, vol.y(0), 1e-6);
                    assertEquals(expected.z, vol.z(0), 1e-6);
                    assertEquals(view.forward().x, el.basisAt(0, 6), 1e-6);
                    assertEquals(view.forward().y, el.basisAt(0, 7), 1e-6);
                    assertEquals(view.forward().z, el.basisAt(0, 8), 1e-6);
                    for (int k = 0; k < 9; k++) assertEquals(el.basisAt(0, k), vol.basisAt(0, k), 1e-6);
                }
            }
        }
    }
}
