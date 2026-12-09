package dev.runrender.simulation;

/** Mutable zero-allocation terrain probe output sampled by Core across the SpaceTransform boundary. */
public final class TerrainSample {
    public boolean found;
    public double surfaceY;
    public double normalX;
    public double normalY = 1.0;
    public double normalZ;
    public float r = 1.0f;
    public float g = 1.0f;
    public float b = 1.0f;
    public String blockTexture;
    public float spriteU0;
    public float spriteV0;
    public float spriteU1 = 1.0f;
    public float spriteV1 = 1.0f;
    public float chunkR = 1.0f;
    public float chunkG = 1.0f;
    public float chunkB = 1.0f;

    public void reset() {
        found = false;
        surfaceY = 0.0;
        normalX = 0.0;
        normalY = 1.0;
        normalZ = 0.0;
        r = 1.0f;
        g = 1.0f;
        b = 1.0f;
        blockTexture = null;
        spriteU0 = 0.0f;
        spriteV0 = 0.0f;
        spriteU1 = 1.0f;
        spriteV1 = 1.0f;
        chunkR = 1.0f;
        chunkG = 1.0f;
        chunkB = 1.0f;
    }
}
