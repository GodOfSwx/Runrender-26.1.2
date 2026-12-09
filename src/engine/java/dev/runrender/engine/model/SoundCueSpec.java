package dev.runrender.engine.model;

/**
 * Optional sound identifiers played at stage lifecycle milestones. Empty strings fall back to
 * sensible defaults selected by the runtime adapter.
 */
public record SoundCueSpec(
        String castSound,
        String pulseSound,
        String impactSound,
        String endSound
) {
    public static final SoundCueSpec DEFAULT = new SoundCueSpec("", "", "", "");

    public SoundCueSpec {
        castSound = DamageImmunity.optionalAssetId(castSound, "sounds.cast");
        pulseSound = DamageImmunity.optionalAssetId(pulseSound, "sounds.pulse");
        impactSound = DamageImmunity.optionalAssetId(impactSound, "sounds.impact");
        endSound = DamageImmunity.optionalAssetId(endSound, "sounds.end");
    }
}
