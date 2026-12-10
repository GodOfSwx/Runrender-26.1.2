package dev.runrender.engine.model;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Pure datapack reaction specification loaded from {@code data/<namespace>/skill_reactions/*.json}.
 * Evaluates cross-skill status interactions by tag or exact status id.
 */
public record StatusReactionSpec(
        String id,
        boolean enabled,
        int priority,
        boolean ordered,
        int icdTicks,
        Matcher existing,
        Matcher incoming,
        ConsumeMode consume,
        int consumeExistingStacks,
        ReactionEffects effects
) {
    public enum ConsumeMode {
        NONE,
        EXISTING,
        INCOMING,
        BOTH
    }

    public record Matcher(
            Set<String> tags,
            String statusId,
            int minStacks
    ) {
        public Matcher {
            if (tags == null || tags.isEmpty()) {
                tags = Set.of();
            } else {
                Set<String> cleaned = new LinkedHashSet<>(tags.size());
                for (String t : tags) {
                    if (t == null || t.isBlank()) {
                        throw new IllegalArgumentException("reaction matcher tags must not contain blanks");
                    }
                    cleaned.add(t.trim().toLowerCase(Locale.ROOT));
                }
                tags = Collections.unmodifiableSet(cleaned);
            }
            statusId = statusId == null ? "" : statusId.trim();
            if (tags.isEmpty() && statusId.isEmpty()) {
                throw new IllegalArgumentException("reaction matcher requires 'tags' or 'status_id'");
            }
            if (minStacks < 1 || minStacks > 32) {
                throw new IllegalArgumentException("Invalid reaction matcher min_stacks: " + minStacks);
            }
        }

        public boolean matchesIdentity(String entryId, Set<String> entryTags) {
            if (!statusId.isEmpty() && !statusId.equalsIgnoreCase(entryId)) {
                return false;
            }
            if (!tags.isEmpty()) {
                if (entryTags == null || entryTags.isEmpty()) return false;
                return entryTags.containsAll(tags);
            }
            return true;
        }

        public boolean matches(String entryId, Set<String> entryTags, int stacks) {
            return stacks >= minStacks && matchesIdentity(entryId, entryTags);
        }
    }

    public record ReactionEffects(
            double damage,
            double aoeRadius,
            double aoeDamage,
            String vfxAsset,
            String sound,
            List<StatusSpec.Entry> applyStatuses,
            List<EffectSpec> extraEffects
    ) {
        public static final ReactionEffects NONE = new ReactionEffects(0.0, 0.0, 0.0, "", "", List.of(), List.of());

        public ReactionEffects(
                double damage,
                double aoeRadius,
                double aoeDamage,
                String vfxAsset,
                String sound,
                List<StatusSpec.Entry> applyStatuses
        ) {
            this(damage, aoeRadius, aoeDamage, vfxAsset, sound, applyStatuses, List.of());
        }

        public ReactionEffects {
            if (!Double.isFinite(damage) || damage < 0.0) {
                throw new IllegalArgumentException("Invalid reaction damage: " + damage);
            }
            if (!Double.isFinite(aoeRadius) || aoeRadius < 0.0 || aoeRadius > 24.0) {
                throw new IllegalArgumentException("Invalid reaction aoe_radius: " + aoeRadius);
            }
            if (!Double.isFinite(aoeDamage) || aoeDamage < 0.0) {
                throw new IllegalArgumentException("Invalid reaction aoe_damage: " + aoeDamage);
            }
            vfxAsset = DamageImmunity.optionalAssetId(vfxAsset, "reaction.effects.vfx_asset");
            sound = sound == null ? "" : sound.trim();
            applyStatuses = applyStatuses == null ? List.of() : List.copyOf(applyStatuses);
            extraEffects = extraEffects == null ? List.of() : List.copyOf(extraEffects);
        }
    }

    public StatusReactionSpec {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("reaction.id is required");
        }
        id = id.trim();
        if (icdTicks < 0 || icdTicks > 20 * 300) {
            throw new IllegalArgumentException("Invalid reaction.icd_ticks: " + icdTicks);
        }
        Objects.requireNonNull(existing, "reaction.existing");
        Objects.requireNonNull(incoming, "reaction.incoming");
        consume = Objects.requireNonNullElse(consume, ConsumeMode.BOTH);
        if (consumeExistingStacks < 0 || consumeExistingStacks > 32) {
            throw new IllegalArgumentException("Invalid reaction.consume_existing_stacks: " + consumeExistingStacks);
        }
        effects = Objects.requireNonNullElse(effects, ReactionEffects.NONE);
    }
}
