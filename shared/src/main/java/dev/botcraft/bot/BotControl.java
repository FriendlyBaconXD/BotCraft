package dev.botcraft.bot;

/**
 * Implemented by the per-version fake-player class, used by the shared AI to
 * drive movement inputs exactly like a client would (forward/strafe/jump are
 * the same fields vanilla {@code LivingEntity} travelling reads).
 */
public interface BotControl {
    /** Sets this tick's movement input. forward/strafe are -1..1, relative to view yaw. */
    void setMoveInput(float forward, float strafe, boolean jump);

    /** Stops all movement input (call when idle). */
    default void clearMoveInput() {
        setMoveInput(0f, 0f, false);
    }
}
