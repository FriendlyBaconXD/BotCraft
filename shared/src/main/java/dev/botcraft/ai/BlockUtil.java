package dev.botcraft.ai;

import dev.botcraft.util.Ids;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;

import java.util.function.Predicate;

/** Block classification + world scanning helpers shared by tasks and the navigator. */
public final class BlockUtil {
    private BlockUtil() {
    }

    public static String blockId(BlockState state) {
        return Ids.idOf(state.getBlock());
    }

    public static boolean isAir(BlockState state) {
        return state.isAir();
    }

    public static boolean isSolidGround(Level level, BlockPos below) {
        BlockState state = level.getBlockState(below);
        return !state.getCollisionShape(level, below).isEmpty();
    }

    public static FluidState fluidAt(Level level, BlockPos pos) {
        return level.getBlockState(pos).getFluidState();
    }

    public static boolean isWater(Level level, BlockPos pos) {
        return fluidAt(level, pos).is(Fluids.WATER);
    }

    public static boolean isLava(Level level, BlockPos pos) {
        return fluidAt(level, pos).is(Fluids.LAVA);
    }

    public static boolean isLog(BlockState state) {
        return state.is(BlockTags.LOGS);
    }

    public static boolean isLeaves(BlockState state) {
        return state.is(BlockTags.LEAVES);
    }

    public static boolean isDoor(BlockState state) {
        return state.getBlock() instanceof DoorBlock;
    }

    public static boolean isFenceGate(BlockState state) {
        return state.getBlock() instanceof FenceGateBlock;
    }

    public static boolean isBed(BlockState state) {
        return state.is(BlockTags.BEDS);
    }

    public static boolean isCropBlock(BlockState state) {
        Block block = state.getBlock();
        return block instanceof CropBlock || block instanceof SugarCaneBlock || block instanceof CocoaBlock;
    }

    public static boolean isMatureCrop(BlockState state) {
        Block block = state.getBlock();
        if (block instanceof CropBlock crop) {
            return state.getValue(CropBlock.AGE) >= crop.getMaxAge();
        }
        if (block instanceof SugarCaneBlock) {
            return state.getValue(SugarCaneBlock.AGE) >= 15;
        }
        if (block instanceof NetherWartBlock) {
            return state.getValue(NetherWartBlock.AGE) >= 3;
        }
        return false;
    }

    /** Heuristic: any block whose id looks like an ore (covers modded ores too). */
    public static boolean isOre(BlockState state) {
        String id = blockId(state);
        return id.contains("_ore")
                || id.contains("deepslate_ore")
                || id.endsWith("ore") && !id.contains("sycamore");
    }

    public static boolean isStoneLike(BlockState state) {
        return state.is(BlockTags.BASE_STONE_OVERWORLD) || state.is(BlockTags.BASE_STONE_NETHER);
    }

    /** Blocks a bot should never mine through casually (unbreakable / gated behind better tiers). */
    public static boolean isUnbreakable(Level level, BlockPos pos, BlockState state) {
        return state.getBlock() == Blocks.BEDROCK || state.getDestroySpeed(level, pos) < 0;
    }

    public static boolean isReplaceablePlant(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.isAir()
                || state.getBlock() instanceof BushBlock
                || state.getBlock() instanceof GrassBlock && false
                || state.canBeReplaced() && !isSolidGround(level, pos);
    }

    /**
     * Incremental nearest-block scan: checks positions in expanding shells so a
     * call never spins forever. Used by tasks to find logs, ores, crops, beds...
     * Returns the closest loaded position matching {@code pred} within {@code radius}.
     */
    public static BlockPos findNearest(Level level, BlockPos from, int radius, Predicate<BlockState> pred) {
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (int r = 1; r <= radius; r++) {
            // shell scan: only check blocks at Chebyshev distance exactly r, stop early when found in inner shells
            for (int dx = -r; dx <= r; dx++) {
                for (int dy = -r; dy <= r; dy++) {
                    for (int dz = -r; dz <= r; dz++) {
                        if (Math.max(Math.max(Math.abs(dx), Math.abs(dy)), Math.abs(dz)) != r) {
                            continue;
                        }
                        BlockPos pos = from.offset(dx, dy, dz);
                        if (!level.hasChunkAt(pos)) {
                            continue;
                        }
                        if (pred.test(level.getBlockState(pos))) {
                            double d = pos.distSqr(from);
                            if (d < bestDist) {
                                bestDist = d;
                                best = pos.immutable();
                            }
                        }
                    }
                }
            }
            if (best != null && r > 4) {
                // inner shells exhausted; anything further is worse than what we have
                // (keep scanning only very close shells for equal-distance wins)
                if (r * r * 3 > bestDist) {
                    break;
                }
            }
        }
        return best;
    }

    /** True if a player could stand at {@code feet} (feet+head free, ground underneath). */
    public static boolean isStandable(Level level, BlockPos feet) {
        BlockState feetState = level.getBlockState(feet);
        BlockState headState = level.getBlockState(feet.above());
        if (isLava(level, feet) || isLava(level, feet.above()) || isLava(level, feet.below())) {
            return false;
        }
        boolean feetFree = feetState.getCollisionShape(level, feet).isEmpty() || isWater(level, feet);
        boolean headFree = headState.getCollisionShape(level, headState.getBlock() == null ? feet.above() : feet.above()).isEmpty()
                || isWater(level, feet.above());
        boolean ground = isSolidGround(level, feet.below()) || isWater(level, feet);
        return feetFree && headFree && ground;
    }

    /** Finds a nearby standable position (for placing/mining interactions). */
    public static BlockPos findStandPos(Level level, BlockPos target, boolean includeOnTop) {
        // adjacent horizontal spots first
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            BlockPos candidate = target.relative(dir);
            if (isStandable(level, candidate)) {
                return candidate;
            }
        }
        if (includeOnTop && isStandable(level, target.above())) {
            return target.above();
        }
        // scan a small cube for any standable spot
        return findNearest(level, target, 3, state -> false) == null
                ? scanStandable(level, target)
                : scanStandable(level, target);
    }

    /**
     * Finds the lowest matching block within radius (ties broken by distance).
     * Used for trees: chop the trunk from the bottom up, never the canopy first.
     */
    public static BlockPos findLowest(Level level, BlockPos from, int radius, Predicate<BlockState> pred) {
        BlockPos best = null;
        int bestY = Integer.MAX_VALUE;
        double bestDist = Double.MAX_VALUE;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (dx * dx + dz * dz > radius * radius) continue;
                for (int dy = -4; dy <= radius; dy++) {
                    BlockPos pos = from.offset(dx, dy, dz);
                    if (!level.hasChunkAt(pos)) continue;
                    if (pred.test(level.getBlockState(pos))) {
                        double d = pos.distSqr(from);
                        if (pos.getY() < bestY || (pos.getY() == bestY && d < bestDist)) {
                            bestY = pos.getY();
                            bestDist = d;
                            best = pos.immutable();
                        }
                    }
                }
            }
        }
        return best;
    }

    private static BlockPos scanStandable(Level level, BlockPos around) {
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dy = -6; dy <= 2; dy++) {
                for (int dz = -2; dz <= 2; dz++) {
                    BlockPos pos = around.offset(dx, dy, dz);
                    if (isStandable(level, pos)) {
                        double d = pos.distSqr(around);
                        if (d < bestDist) {
                            bestDist = d;
                            best = pos.immutable();
                        }
                    }
                }
            }
        }
        return best;
    }

    public static int groundY(Level level, int x, int z) {
        return level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, x, z);
    }
}
