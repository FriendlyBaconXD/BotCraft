package dev.botcraft.util;

import dev.botcraft.util.Mathx;

/** Tiny math helpers that exist identically on every supported version (Mathx.clamp(float,...) was removed in 26.x). */
public final class Mathx {
    private Mathx() {
    }

    public static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    public static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    public static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
