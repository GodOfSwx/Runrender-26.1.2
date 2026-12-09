package dev.runrender.simulation;

/** First contact along a world-space segment. The normal points out of the solid. */
public final class SurfaceContact {
    public double fraction, nx, ny, nz;
    public double plane;
    public boolean inside;
}
