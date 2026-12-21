package dev.botcraft.ai;

import dev.botcraft.util.Mathx;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

/** Aiming helpers: turn a bot's head (and therefore its whole body yaw) toward a point. */
public final class LookUtil {
    private LookUtil() {
    }

    public static void lookAt(Player player, Vec3 target) {
        Vec3 eye = player.getEyePosition();
        double dx = target.x - eye.x;
        double dy = target.y - eye.y;
        double dz = target.z - eye.z;
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, horiz));
        player.setYRot(yaw);
        player.setXRot(Mathx.clamp(pitch, -90f, 90f));
    }

    public static void lookAtBlock(Player player, BlockPos pos) {
        lookAt(player, Vec3.atCenterOf(pos));
    }

    public static void lookAtEntity(Player player, net.minecraft.world.entity.Entity entity) {
        Vec3 pos = entity.getEyePosition();
        lookAt(player, pos);
    }

    /** Yaw (degrees) that faces along (dx, dz) in Minecraft convention. */
    public static float yawFor(double dx, double dz) {
        return (float) Math.toDegrees(Math.atan2(-dx, dz));
    }
}
