package dev.botcraft.ai;

import dev.botcraft.platform.Platform;

import dev.botcraft.bot.BotBrain;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Player-like block breaking: equips the best tool, swings every tick, shows
 * crack progress to nearby clients and accumulates real destroy progress
 * ({@code BlockState.getDestroyProgress}) before breaking the block through
 * the vanilla survival game mode (drops, tool damage and sounds all apply).
 */
public final class Mining {
    private Mining() {
    }

    public enum Tick {WORKING, BROKEN, GONE, UNBREAKABLE}

    /** Advances mining of one block by one tick. {@code brain} tracks progress between calls. */
    public static Tick tickMine(BotBrain brain, BlockPos pos) {
        ServerPlayer player = brain.player();
        var level = player.level();
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) {
            brain.clearMineProgress();
            return Tick.GONE;
        }
        if (BlockUtil.isUnbreakable(level, pos, state)) {
            return Tick.UNBREAKABLE;
        }
        if (!brain.minePosEquals(pos)) {
            brain.clearMineProgress();
            brain.setMinePos(pos);
            InventoryUtil.equipBestToolFor(player, state);
        }
        // re-equip occasionally in case tools changed
        if (brain.mineTicks() % 20 == 0) {
            InventoryUtil.equipBestToolFor(player, state);
        }
        brain.incMineTicks();
        LookUtil.lookAtBlock(player, pos);
        Platform.get().swingMainHand(player);

        ItemStack held = player.getMainHandItem();
        float perTick = state.getDestroyProgress(player, level, pos);
        if (perTick <= 0) {
            perTick = 0.001f;
        }
        float progress = brain.addMineProgress(perTick);
        int stage = Math.min(9, (int) (progress * 9.99));
        level.destroyBlockProgress(player.getId(), pos, stage);

        if (progress >= 1f) {
            level.destroyBlockProgress(player.getId(), pos, -1);
            boolean ok = player.gameMode.destroyBlock(pos.immutable());
            brain.clearMineProgress();
            if (ok) {
                brain.recordMined();
            }
            return ok ? Tick.BROKEN : Tick.GONE;
        }
        return Tick.WORKING;
    }

    /** Instant-break used for tall grass / flowers / saplings that break the moment they are touched. */
    public static boolean breakInstant(ServerPlayer player, BlockPos pos) {
        var level = player.level();
        BlockState state = level.getBlockState(pos);
        if (state.isAir() || BlockUtil.isUnbreakable(level, pos, state)) {
            return false;
        }
        LookUtil.lookAtBlock(player, pos);
        Platform.get().swingMainHand(player);
        return player.gameMode.destroyBlock(pos.immutable());
    }
}
