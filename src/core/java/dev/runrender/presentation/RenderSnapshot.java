package dev.runrender.presentation;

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

    public static RenderSnapshot createDefault() {
        return new RenderSnapshot(8, 128, 64, 512, 8, 256, 4, 96, 1536);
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
