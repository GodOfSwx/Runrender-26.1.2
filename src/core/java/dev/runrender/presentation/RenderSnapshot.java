package dev.runrender.presentation;

import dev.runrender.model.SkillDefinition;
import dev.runrender.model.VisualSpec;

/** Unified double-bufferable tick/interpolated snapshot containing elements, particles, trails, ribbons, volumes, and electric arcs. */
public final class RenderSnapshot {
    private final FrameBuffer elements;
    private final ParticleBuffer particles;
    private final TrailBuffer trails;
    private final RibbonBuffer ribbons;
    private final VolumeBuffer volumes;
    private final ArcBuffer arcs;

    public RenderSnapshot(int elementCap, int particleCap, int trailStripCap, int trailPointCap, int ribbonStripCap, int ribbonPointCap, int volumeCap) {
        this(elementCap, particleCap, trailStripCap, trailPointCap, ribbonStripCap, ribbonPointCap, volumeCap, 96, 1536);
    }

    public RenderSnapshot(
            int elementCap, int particleCap, int trailStripCap, int trailPointCap,
            int ribbonStripCap, int ribbonPointCap, int volumeCap,
            int arcStripCap, int arcNodeCap
    ) {
        this.elements = new FrameBuffer(elementCap);
        this.particles = new ParticleBuffer(particleCap, particleCap);
        this.trails = new TrailBuffer(trailStripCap, trailPointCap);
        this.ribbons = new RibbonBuffer(ribbonStripCap, ribbonPointCap);
        this.volumes = new VolumeBuffer(volumeCap);
        this.arcs = new ArcBuffer(arcStripCap, arcNodeCap);
    }

    /** Initial sizes only. Each buffer still owns independent, growable storage. */
    public record Layout(boolean particles, boolean trails, boolean ribbons, boolean arcs) {
        private static final Layout ALL = new Layout(true, true, true, true);

        public static Layout forDefinition(SkillDefinition definition) {
            boolean particles = false, trails = false, ribbons = false, arcs = false;
            // Include delayed/isolated phases and residual strips from previous visits.
            for (var phase : definition.phases().values()) {
                for (var element : phase.elements()) {
                    var emitter = element.emitter();
                    particles |= emitter != null;
                    trails |= emitter != null && emitter.trail() != null;
                    ribbons |= element.visual() instanceof VisualSpec.Ribbon;
                    arcs |= element.visual() instanceof VisualSpec.Arc;
                }
            }
            return new Layout(particles, trails, ribbons, arcs);
        }

        public RenderSnapshot create() {
            // Zero requests the existing constructor minimum, never a lazy first write.
            return new RenderSnapshot(8, particles ? 128 : 0, trails ? 64 : 0, trails ? 512 : 0,
                    8, ribbons ? 256 : 0, 4, arcs ? 96 : 0, arcs ? 1536 : 0);
        }
    }

    public static RenderSnapshot createDefault() {
        return Layout.ALL.create();
    }

    public void clearAll() {
        elements.reset(0, "", 0.0, 0.0);
        particles.clear();
        trails.clear();
        ribbons.clear();
        volumes.clear();
        arcs.clear();
    }

    public void copyFrom(RenderSnapshot src) {
        elements.copyFrom(src.elements);
        particles.copyFrom(src.particles);
        trails.copyFrom(src.trails);
        ribbons.copyFrom(src.ribbons);
        volumes.copyFrom(src.volumes);
        arcs.copyFrom(src.arcs);
    }

    public FrameBuffer elements() { return elements; }
    public ParticleBuffer particles() { return particles; }
    public TrailBuffer trails() { return trails; }
    public RibbonBuffer ribbons() { return ribbons; }
    public VolumeBuffer volumes() { return volumes; }
    public ArcBuffer arcs() { return arcs; }
}
