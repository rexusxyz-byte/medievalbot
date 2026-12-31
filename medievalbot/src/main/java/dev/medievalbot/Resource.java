package dev.medievalbot;

/** Kelompok bahan bangunan. */
public enum Resource {
    KAYU(4), BATU(1), PASIR(1);

    public final int unitsPerBlock; // 1 batang kayu = 4 unit

    Resource(int unitsPerBlock) { this.unitsPerBlock = unitsPerBlock; }
}
