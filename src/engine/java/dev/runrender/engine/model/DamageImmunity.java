package dev.runrender.engine.model;

import java.util.regex.Pattern;

/**
 * Optional conditional defensive rules on a skill supporting timed/hit-limited active windows,
 * low-health passive triggers, optional energy drain per blocked hit, and counter-knockback/VFX reactions.
 */
public record DamageImmunity(OnCast onCast, OnIncomingHit onIncomingHit) {
    public static final DamageImmunity NONE = new DamageImmunity(null, null);
    private static final Pattern TAG = Pattern.compile("[a-z0-9_.-]+:[a-z0-9/._-]+");
    private static final Pattern ASSET_ID = Pattern.compile("(?:[a-z0-9_.-]+:)?[a-z0-9/._-]+");

    public record BlockReaction(
            double energyCost,
            double energyPerDamage,
            double knockbackRadius,
            double knockbackStrength,
            double knockbackLift,
            String blockVfxAsset,
            double healAmount,
            int cooldownReductionTicks,
            double reflectDamage
    ) {
        public static final BlockReaction NONE = new BlockReaction(0.0, 0.0, 0.0, 0.0, 0.0, "", 0.0, 0, 0.0);

        public BlockReaction(
                double energyCost,
                double energyPerDamage,
                double knockbackRadius,
                double knockbackStrength,
                double knockbackLift,
                String blockVfxAsset) {
            this(energyCost, energyPerDamage, knockbackRadius, knockbackStrength, knockbackLift,
                    blockVfxAsset, 0.0, 0, 0.0);
        }

        public BlockReaction {
            if (!Double.isFinite(energyCost) || energyCost < 0.0) {
                throw new IllegalArgumentException("energy_cost must be non-negative: " + energyCost);
            }
            if (!Double.isFinite(energyPerDamage) || energyPerDamage < 0.0) {
                throw new IllegalArgumentException("energy_per_damage must be non-negative: " + energyPerDamage);
            }
            if (!Double.isFinite(knockbackRadius) || knockbackRadius < 0.0 || knockbackRadius > 16.0) {
                throw new IllegalArgumentException("knockback_radius out of range: " + knockbackRadius);
            }
            if (!Double.isFinite(knockbackStrength) || knockbackStrength < 0.0 || knockbackStrength > 8.0) {
                throw new IllegalArgumentException("knockback_strength out of range: " + knockbackStrength);
            }
            if (!Double.isFinite(knockbackLift) || knockbackLift < 0.0 || knockbackLift > 4.0) {
                throw new IllegalArgumentException("knockback_lift out of range: " + knockbackLift);
            }
            if (!Double.isFinite(healAmount) || healAmount < 0.0 || healAmount > 100.0) {
                throw new IllegalArgumentException("heal_amount out of range: " + healAmount);
            }
            if (cooldownReductionTicks < 0 || cooldownReductionTicks > 20 * 300) {
                throw new IllegalArgumentException("cooldown_reduction_ticks out of range: " + cooldownReductionTicks);
            }
            if (!Double.isFinite(reflectDamage) || reflectDamage < 0.0 || reflectDamage > 100.0) {
                throw new IllegalArgumentException("reflect_damage out of range: " + reflectDamage);
            }
            blockVfxAsset = optionalAssetId(blockVfxAsset, "block_vfx_asset");
        }

        public double computeEnergyCost(double incomingDamage) {
            double dmg = Math.max(0.0, Double.isFinite(incomingDamage) ? incomingDamage : 0.0);
            return Math.max(0.0, energyCost + dmg * energyPerDamage);
        }
    }

    public record OnCast(
            int durationTicks,
            String damageTag,
            int maxHits,
            BlockReaction reaction
    ) {
        public OnCast(int durationTicks, String damageTag) {
            this(durationTicks, damageTag, 0, BlockReaction.NONE);
        }

        public OnCast {
            if (durationTicks <= 0) throw new IllegalArgumentException("duration_ticks must be positive");
            if (maxHits < 0) throw new IllegalArgumentException("max_hits must be non-negative");
            validateTag(damageTag);
            reaction = reaction == null ? BlockReaction.NONE : reaction;
        }
    }

    public record OnIncomingHit(
            double healthBelow,
            int cooldownTicks,
            String damageTag,
            int grantDurationTicks,
            int grantMaxHits,
            boolean passiveAnywhere,
            BlockReaction reaction
    ) {
        public OnIncomingHit(double healthBelow, int cooldownTicks, String damageTag) {
            this(healthBelow, cooldownTicks, damageTag, 0, 0, false, BlockReaction.NONE);
        }

        public OnIncomingHit {
            if (!(healthBelow > 0 && healthBelow <= 1)) throw new IllegalArgumentException("health_below must be in (0, 1]");
            if (cooldownTicks < 0) throw new IllegalArgumentException("cooldown_ticks must be non-negative");
            if (grantDurationTicks < 0) throw new IllegalArgumentException("duration_ticks must be non-negative");
            if (grantMaxHits < 0) throw new IllegalArgumentException("max_hits must be non-negative");
            validateTag(damageTag);
            reaction = reaction == null ? BlockReaction.NONE : reaction;
        }
    }

    static String optionalAssetId(String value, String field) {
        String id = value == null ? "" : value.trim();
        if (!id.isEmpty() && !ASSET_ID.matcher(id).matches()) {
            throw new IllegalArgumentException("Invalid " + field + ": " + id);
        }
        return id;
    }

    private static void validateTag(String tag) {
        if (tag != null && !TAG.matcher(tag).matches()) {
            throw new IllegalArgumentException("damage_tag must be a namespaced damage type tag: " + tag);
        }
    }
}
