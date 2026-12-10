package dev.runrender.engine.model;

/** Optional mid-flight snapshot rule. No rule is active on legacy stages. */
public record CloneSelfSpec(double everyDistance, int everyTicks, int maxClones, String splitVfxAsset) {
    public static final CloneSelfSpec NONE = new CloneSelfSpec(0.0, 0, 0, "");

    public CloneSelfSpec {
        splitVfxAsset = DamageImmunity.optionalAssetId(splitVfxAsset, "clone_self.split_vfx_asset");
        if (!Double.isFinite(everyDistance) || (everyDistance != 0.0 && (everyDistance < 0.125 || everyDistance > 1024.0))) {
            throw new IllegalArgumentException("clone_self.every_distance must be 0.125..1024 blocks");
        }
        if (everyTicks < 0 || everyTicks > 1200) throw new IllegalArgumentException("clone_self.every_ticks must be 1..1200");
        if (maxClones < 0 || maxClones > 8 || ((maxClones == 0) != (everyDistance == 0.0 && everyTicks == 0))) {
            throw new IllegalArgumentException("clone_self requires a distance or tick trigger and max_clones 1..8");
        }
    }

    /** The two triggers are ORed, never more than one emission per game tick, no banked backlog. */
    public boolean due(long ageTicks, double beforeDistance, double afterDistance) {
        if (maxClones == 0 || ageTicks <= 0) return false;
        return (everyTicks > 0 && ageTicks % everyTicks == 0)
                || (everyDistance > 0 && afterDistance > beforeDistance
                   && Math.floor(afterDistance / everyDistance) > Math.floor(beforeDistance / everyDistance));
    }

    public static boolean supports(SkillMotionSpec motion) {
        return motion instanceof SkillMotionSpec.Straight || motion instanceof SkillMotionSpec.GravityBallistic
                || motion instanceof SkillMotionSpec.ArcBezier || motion instanceof SkillMotionSpec.TerrainFollow;
    }
}
