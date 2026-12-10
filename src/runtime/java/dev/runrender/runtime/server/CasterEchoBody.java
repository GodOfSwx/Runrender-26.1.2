package dev.runrender.runtime.server;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;

/**
 * Real vanilla-rendered mannequin with a new entity UUID. The profile is cosmetic only:
 * this is not a Player, and no player inventory, attributes or permissions are copied.
 */
public final class CasterEchoBody extends Mannequin {
    CasterEchoBody(ServerLevel level, ServerPlayer owner) {
        super(EntityType.MANNEQUIN, level);
        entityData.set(DATA_PROFILE, ResolvableProfile.createResolved(owner.getGameProfile()));
        setCustomName(Component.literal(owner.getGameProfile().name() + " · Echo"));
        setCustomNameVisible(true);
        setGlowingTag(true);
        setSilent(true);
        setInvulnerable(true);
        setNoGravity(true);
        noPhysics = true;
    }

    @Override protected boolean isImmobile() { return true; }
    @Override public boolean shouldBeSaved() { return false; }
    @Override public boolean saveAsPassenger(ValueOutput out) { return false; }
    @Override public boolean canUsePortal(boolean allowPassengers) { return false; }
    @Override protected boolean canAddPassenger(Entity passenger) { return false; }
    @Override protected boolean canRide(Entity vehicle) { return false; }
    @Override public boolean isPickable() { return false; }
    @Override public boolean isPushable() { return false; }
    @Override public boolean attackable() { return false; }
    @Override public boolean canBeHitByProjectile() { return false; }
    @Override public boolean canPickUpLoot() { return false; }
    @Override public InteractionResult interact(Player player, InteractionHand hand, Vec3 point) {
        return InteractionResult.FAIL;
    }
}
