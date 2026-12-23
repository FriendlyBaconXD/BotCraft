package dev.botcraft.ai;

import dev.botcraft.util.Mathx;

import dev.botcraft.bot.BotBrain;
import dev.botcraft.bot.BotManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.*;

/**
 * Ground navigation for fake players: A* over standable block positions
 * (walk, 1-block step-up via jump, drops up to 3, swimming, optional digging
 * through soft blocks), then per-tick steering that drives the bot exactly
 * like a client holding W/A/S/D. Long trips are segmented 40 blocks at a time.
 * Pathfinding expansions are charged against a shared per-tick budget so ten
 * bots cannot stall the server.
 */
public final class Navigator {

    public enum Status {RUNNING, ARRIVED, FAILED}

    public record Options(boolean allowDig, boolean allowSwim, int maxDrop) {
        public static final Options WALK = new Options(false, true, 3);
        public static final Options DIG = new Options(true, true, 3);
        public static final Options NO_SWIM = new Options(false, false, 3);
    }

    private final BotBrain brain;
    private final ServerPlayer player;

    private List<BlockPos> path;
    private int pathIndex;
    private BlockPos goal;
    private Options options = Options.WALK;

    private Vec3 posWindowStart;
    private int posWindowTicks;
    private int stuckReplans;
    private int jumpPulseTicks;
    private BlockPos lastFailedGoal;
    private int lastFailedTick = -1000;
    private int lastNoPathLogTick = -1000;
    private final Map<BlockState, Boolean> digCache = new HashMap<>();

    public Navigator(BotBrain brain) {
        this.brain = brain;
        this.player = brain.player();
    }

    public void stop() {
        brain.control().clearMoveInput();
        player.setSprinting(false);
        path = null;
        goal = null;
        posWindowStart = null;
        stuckReplans = 0;
    }

    public boolean isMoving() {
        return path != null && pathIndex < path.size();
    }

    public BlockPos currentGoal() {
        return goal;
    }

    /** One navigation tick toward {@code target}. Call every server tick while a task wants to travel. */
    public Status moveTo(BlockPos target, Options opts) {
        return moveTo(target, opts, 1.4);
    }

    public Status moveTo(BlockPos target, Options opts, double tolerance) {
        if (player.isDeadOrDying()) {
            stop();
            return Status.FAILED;
        }
        this.options = opts;
        BlockPos feet = player.blockPosition();
        double hDist = Math.hypot(target.getX() - feet.getX(), target.getZ() - feet.getZ());
        if (hDist <= tolerance && Math.abs(target.getY() - feet.getY()) <= 1) {
            stop();
            return Status.ARRIVED;
        }

        if (path == null || path.isEmpty() || pathIndex >= path.size() || goal == null || !goal.equals(target)) {
            // backoff: don't re-run A* against a goal that just failed every tick
            if (target.equals(lastFailedGoal) && player.tickCount - lastFailedTick < 60) {
                return Status.FAILED;
            }
            if (!findPath(target)) {
                // genuine no-path failures are cached in findPath and surface as FAILED there;
                // budget exhaustion just retries next tick
                return Status.RUNNING;
            }
        }
        if (path == null || path.isEmpty()) {
            return Status.FAILED;
        }

        // advance past reached waypoints
        while (pathIndex < path.size()) {
            BlockPos wp = path.get(pathIndex);
            double dx = (wp.getX() + 0.5) - player.getX();
            double dz = (wp.getZ() + 0.5) - player.getZ();
            double dy = wp.getY() - feet.getY();
            if (Math.hypot(dx, dz) < 0.9 && dy >= -1 && dy <= 1) {
                pathIndex++;
            } else {
                break;
            }
        }
        if (pathIndex >= path.size()) {
            path = null;
            if (hDist <= tolerance + 1.5) {
                stop();
                return Status.ARRIVED;
            }
            return Status.RUNNING;
        }

        BlockPos wp = path.get(pathIndex);
        Vec3 targetPoint = new Vec3(wp.getX() + 0.5, wp.getY(), wp.getZ() + 0.5);
        double dx = targetPoint.x - player.getX();
        double dz = targetPoint.z - player.getZ();
        double h = Math.hypot(dx, dz);
        if (h < 0.05) {
            pathIndex++;
            brain.control().clearMoveInput();
            return Status.RUNNING;
        }

        float desiredYaw = LookUtil.yawFor(dx, dz);
        float curYaw = player.getYRot();
        float diff = Mth.wrapDegrees(desiredYaw - curYaw);
        float newYaw = curYaw + Mathx.clamp(diff, -28f, 28f);
        player.setYRot(newYaw);
        player.setXRot(Mathx.clamp(player.getXRot(), -20f, 20f));

        float diffRad = (float) Math.toRadians(diff);
        float forward = (float) Math.max(0.35, Math.cos(diffRad));
        float strafe = Mathx.clamp(-(float) Math.sin(diffRad), -0.8f, 0.8f);

        boolean jump = false;
        boolean inWater = player.isInWater();
        boolean headUnderwater = inWater && BlockUtil.isWater(player.level(),
                BlockPos.containing(player.getEyePosition()));
        if (headUnderwater) {
            jump = true; // bob to the surface so bots don't drown crossing lakes
        } else if (inWater && wp.getY() > feet.getY()) {
            jump = true; // swim up
        } else if (wp.getY() > feet.getY() && player.onGround() && h < 1.8) {
            jump = true; // step/climb up
        } else if (player.onGround() && isBlockedAhead(feet, desiredYaw)) {
            jump = true; // hop over a 1-block step that A* smoothed over
        }
        if (jumpPulseTicks > 0) {
            jump = true;
            jumpPulseTicks--;
        }

        // digging through the waypoint block itself (tunnel mode)
        if (opts.allowDig()) {
            BlockPos front = feet.relative(Direction.fromYRot(player.getYRot()));
            BlockState frontState = player.level().getBlockState(front);
            BlockState frontHead = player.level().getBlockState(front.above());
            if (!frontState.getCollisionShape(player.level(), front).isEmpty()
                    && isDiggable(front, frontState)) {
                Mining.tickMine(brain, front);
                forward = 0f;
            } else if (!frontHead.getCollisionShape(player.level(), front.above()).isEmpty()
                    && frontHead.getCollisionShape(player.level(), front.above()).isEmpty() == false
                    && isDiggable(front.above(), frontHead)) {
                Mining.tickMine(brain, front.above());
                forward = 0f;
            }
        }

        boolean sprint = hDist > 12 && player.getFoodData().getFoodLevel() > 7;
        player.setSprinting(sprint);
        brain.control().setMoveInput(forward, strafe, jump);

        // stuck detection over a sliding window
        Vec3 pos = player.position();
        if (posWindowStart == null) {
            posWindowStart = pos;
            posWindowTicks = 0;
        }
        posWindowTicks++;
        if (posWindowTicks >= 30) {
            double moved = pos.distanceTo(posWindowStart);
            posWindowStart = pos;
            posWindowTicks = 0;
            if (moved < 0.35 && forward > 0.1f) {
                stuckReplans++;
                jumpPulseTicks = 6;
                path = null;
                if (stuckReplans >= 4) {
                    stuckReplans = 0;
                    stop();
                    return Status.FAILED;
                }
            } else {
                stuckReplans = Math.max(0, stuckReplans - 1);
            }
        }
        return Status.RUNNING;
    }

    private boolean isBlockedAhead(BlockPos feet, float yaw) {
        Direction dir = Direction.fromYRot(yaw);
        BlockPos frontFeet = feet.relative(dir);
        Level level = player.level();
        if (!level.hasChunkAt(frontFeet)) {
            return false;
        }
        BlockState front = level.getBlockState(frontFeet);
        boolean solidFeet = !front.getCollisionShape(level, frontFeet).isEmpty()
                && !BlockUtil.isWater(level, frontFeet);
        if (!solidFeet) {
            return false;
        }
        // is there headroom above the front block to hop onto it?
        BlockPos above = frontFeet.above();
        return level.getBlockState(above).getCollisionShape(level, above).isEmpty()
                || BlockUtil.isWater(level, above);
    }

    private boolean findPath(BlockPos target) {
        goal = target.immutable();
        BlockPos start = player.blockPosition().immutable();

        BlockPos effectiveTarget = target;
        double dist = start.distSqr(target);
        if (dist > 56 * 56) {
            // segmented travel: head for an intermediate standable point 40 blocks out
            double dx = target.getX() - start.getX();
            double dz = target.getZ() - start.getZ();
            double len = Math.sqrt(dx * dx + dz * dz);
            if (len >= 0.001) {
                int ix = (int) Math.round(start.getX() + dx / len * 40);
                int iz = (int) Math.round(start.getZ() + dz / len * 40);
                BlockPos snapped = nearestStandable(player.level(), new BlockPos(ix, target.getY(), iz), 8);
                if (snapped != null) {
                    effectiveTarget = snapped;
                }
            }
        } else if (!isStandableNode(effectiveTarget)) {
            BlockPos snapped = nearestStandable(player.level(), effectiveTarget, 5);
            if (snapped != null) {
                effectiveTarget = snapped;
            }
        }

        List<BlockPos> found = astar(start, effectiveTarget, options);
        if (found == null || found.isEmpty()) {
            // Stranded high up (treetop, pillar, ledge)? Head down to the
            // ground first instead of dead-ending every future search.
            BlockPos down = descentTarget(start);
            if (down != null) {
                found = astar(start, down, new Options(options.allowDig(), options.allowSwim(), DESCENT_MAX_DROP));
            }
        }
        if (found == null || found.isEmpty()) {
            if (!target.equals(lastFailedGoal) && player.tickCount - lastNoPathLogTick > 100) {
                lastNoPathLogTick = player.tickCount;
                brain.logDebug("navigator: no path " + start + " -> " + target);
            }
            // Cache every failure (not just exhausted searches): otherwise a
            // bot with an unreachable goal re-runs A* every tick and starves
            // the shared budget for every other bot.
            lastFailedGoal = target.immutable();
            lastFailedTick = player.tickCount;
            path = null;
            return false;
        }
        lastFailedGoal = null;
        path = found;
        pathIndex = 0;
        posWindowStart = null;
        stuckReplans = 0;
        return true;
    }

    /** Max drop allowed while climbing down from a stranded spot (fall damage stays survivable). */
    private static final int DESCENT_MAX_DROP = 20;

    /**
     * If the bot is stuck somewhere high (treetop, pillar) with no walkable
     * path at its level, finds a standable spot further down to aim for.
     */
    private BlockPos descentTarget(BlockPos start) {
        Level level = player.level();
        if (isStandableNode(start.below())) {
            return null; // ordinary terrain below; the regular search handles it
        }
        for (int drop = 4; drop <= 48; drop += 4) {
            BlockPos snapped = nearestStandable(level, start.below(drop), 6);
            if (snapped != null && snapped.getY() < start.getY() - 2) {
                return snapped;
            }
        }
        return null;
    }

    private BlockPos nearestStandable(Level level, BlockPos around, int radius) {
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        int gy = BlockUtil.groundY(level, around.getX(), around.getZ());
        for (int r = 0; r <= radius; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    int x = around.getX() + dx;
                    int z = around.getZ() + dz;
                    for (int y = Math.min(around.getY(), gy) + 3; y >= Math.min(around.getY(), gy) - 4; y--) {
                        BlockPos pos = new BlockPos(x, y, z);
                        if (isStandableNode(pos)) {
                            double d = pos.distSqr(around);
                            if (d < bestDist) {
                                bestDist = d;
                                best = pos.immutable();
                            }
                        }
                    }
                }
            }
            if (best != null) {
                return best;
            }
        }
        return best;
    }

    // ---------- A* ----------

    private record Node(BlockPos pos, double f) implements Comparable<Node> {
        @Override
        public int compareTo(Node other) {
            return Double.compare(this.f, other.f);
        }
    }

    private boolean lastSearchExhausted;

    private List<BlockPos> astar(BlockPos start, BlockPos goalPos, Options opts) {
        digCache.clear();
        lastSearchExhausted = false;
        if (!BotManager.consumePathBudget(1)) {
            return null;
        }
        PriorityQueue<Node> open = new PriorityQueue<>();
        Map<BlockPos, BlockPos> cameFrom = new HashMap<>();
        Map<BlockPos, Double> gScore = new HashMap<>();
        Set<BlockPos> closed = new HashSet<>();
        gScore.put(start, 0.0);
        open.add(new Node(start, heuristic(start, goalPos)));
        int expansions = 0;
        int maxExpansions = 5000;
        // Closest-to-goal node seen so far: if the goal is unreachable we still
        // hand back a path that gets the bot as close as possible instead of
        // dead-ending the whole task.
        BlockPos best = null;
        double bestH = heuristic(start, goalPos);
        double startH = bestH;

        while (!open.isEmpty()) {
            Node cur = open.poll();
            BlockPos curPos = cur.pos();
            if (!closed.add(curPos)) {
                continue;
            }
            if (curPos.equals(goalPos)) {
                return reconstruct(cameFrom, curPos);
            }
            double curH = heuristic(curPos, goalPos);
            if (curH < bestH) {
                bestH = curH;
                best = curPos;
            }
            if (++expansions > maxExpansions) {
                lastSearchExhausted = true;
                return bestEffortPath(cameFrom, best, startH, bestH);
            }
            if ((expansions & 255) == 0 && !BotManager.consumePathBudget(256)) {
                return bestEffortPath(cameFrom, best, startH, bestH);
            }
            double curG = gScore.getOrDefault(curPos, Double.MAX_VALUE);
            for (Neighbour nb : neighbours(curPos, opts)) {
                double ng = curG + nb.cost();
                if (ng < gScore.getOrDefault(nb.pos(), Double.MAX_VALUE)) {
                    gScore.put(nb.pos(), ng);
                    cameFrom.put(nb.pos(), curPos);
                    open.add(new Node(nb.pos(), ng + heuristic(nb.pos(), goalPos)));
                }
            }
        }
        lastSearchExhausted = true;
        return bestEffortPath(cameFrom, best, startH, bestH);
    }

    /** Partial path to the closest node found, only if it made real progress. */
    private List<BlockPos> bestEffortPath(Map<BlockPos, BlockPos> cameFrom, BlockPos best,
                                          double startH, double bestH) {
        if (best == null || bestH > startH - 1.5) {
            return null;
        }
        return reconstruct(cameFrom, best);
    }

    private static List<BlockPos> reconstruct(Map<BlockPos, BlockPos> cameFrom, BlockPos end) {
        List<BlockPos> path = new ArrayList<>();
        BlockPos at = end;
        while (at != null) {
            path.add(at);
            at = cameFrom.get(at);
        }
        Collections.reverse(path);
        return path;
    }

    private double heuristic(BlockPos a, BlockPos b) {
        return Math.abs(a.getX() - b.getX()) + Math.abs(a.getZ() - b.getZ()) * 1.0 + Math.abs(a.getY() - b.getY()) * 0.7;
    }

    private record Neighbour(BlockPos pos, double cost) {
    }

    private List<Neighbour> neighbours(BlockPos from, Options opts) {
        List<Neighbour> out = new ArrayList<>(16);
        Level level = player.level();
        boolean fromWater = BlockUtil.isWater(level, from);
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            // flat
            addIfPassable(out, from.relative(dir), 1.0, opts);
            // step up (+1)
            BlockPos upDest = from.relative(dir).above();
            if (isStandableNode(upDest)) {
                out.add(new Neighbour(upDest.immutable(), 2.2));
            } else {
                addIfPassable(out, upDest, 2.2, opts);
            }
            // drops (-1..-3) and swim-down
            for (int drop = 1; drop <= opts.maxDrop(); drop++) {
                BlockPos dest = from.relative(dir).below(drop);
                if (isStandableNode(dest)) {
                    out.add(new Neighbour(dest.immutable(), 1.0 + drop * 0.6));
                    break; // only the first landing height from here
                }
            }
            // swim up/down inside water
            if (opts.allowSwim() && (fromWater || BlockUtil.isWater(level, from.relative(dir)))) {
                BlockPos swimDest = from.relative(dir).above();
                if (BlockUtil.isWater(level, swimDest) || isStandableNode(swimDest)) {
                    out.add(new Neighbour(swimDest.immutable(), 1.6));
                }
                BlockPos swimDown = from.relative(dir).below();
                if (BlockUtil.isWater(level, swimDown)) {
                    out.add(new Neighbour(swimDown.immutable(), 1.6));
                }
            }
        }
        if (opts.allowSwim() && fromWater) {
            // vertical swimming in place
            if (BlockUtil.isWater(level, from.above()) || isStandableNode(from.above())) {
                out.add(new Neighbour(from.above().immutable(), 1.8));
            }
        }
        return out;
    }

    private void addIfPassable(List<Neighbour> out, BlockPos dest, double baseCost, Options opts) {
        double cost = nodeCost(dest, opts);
        if (cost >= 0) {
            out.add(new Neighbour(dest.immutable(), baseCost + cost));
        }
    }

    /** Cost of occupying {@code feet}, or -1 if impassable. Digging adds cost instead of blocking. */
    private double nodeCost(BlockPos feet, Options opts) {
        Level level = player.level();
        if (!level.hasChunkAt(feet)) {
            return -1;
        }
        if (BlockUtil.isLava(level, feet) || BlockUtil.isLava(level, feet.above()) || BlockUtil.isLava(level, feet.below())) {
            return -1;
        }
        BlockState feetState = level.getBlockState(feet);
        BlockState headState = level.getBlockState(feet.above());
        double cost = 0;
        boolean feetWater = BlockUtil.isWater(level, feet);
        boolean headWater = BlockUtil.isWater(level, feet.above());

        if (!feetState.getCollisionShape(level, feet).isEmpty() && !feetWater) {
            if (BlockUtil.isDoor(feetState) || BlockUtil.isFenceGate(feetState)) {
                cost += 3.0; // doorway: open it on the way through
            } else if (opts.allowDig() && isDiggable(feet, feetState)) {
                cost += digCost(feet, feetState);
            } else {
                return -1;
            }
        }
        if (!headState.getCollisionShape(level, feet.above()).isEmpty() && !headWater) {
            if (BlockUtil.isDoor(headState) || BlockUtil.isFenceGate(headState)) {
                cost += 3.0;
            } else if (opts.allowDig() && isDiggable(feet.above(), headState)) {
                cost += digCost(feet.above(), headState);
            } else {
                return -1;
            }
        }
        boolean ground = BlockUtil.isSolidGround(level, feet.below()) || feetWater;
        if (!ground) {
            return -1;
        }
        if (feetWater) {
            cost += opts.allowSwim() ? 1.2 : 50.0; // discourage unless swimming allowed
            if (!opts.allowSwim()) return -1;
        }
        return cost;
    }

    private boolean isStandableNode(BlockPos feet) {
        return nodeCost(feet, new Options(false, true, 3)) >= 0
                && !isDigOnly(feet);
    }

    private boolean isDigOnly(BlockPos feet) {
        Level level = player.level();
        BlockState feetState = level.getBlockState(feet);
        BlockState headState = level.getBlockState(feet.above());
        boolean feetSolid = !feetState.getCollisionShape(level, feet).isEmpty() && !BlockUtil.isWater(level, feet);
        boolean headSolid = !headState.getCollisionShape(level, feet.above()).isEmpty() && !BlockUtil.isWater(level, feet.above());
        return feetSolid || headSolid;
    }

    boolean isDiggable(BlockPos pos, BlockState state) {
        if (BlockUtil.isUnbreakable(player.level(), pos, state)) {
            return false;
        }
        return digCache.computeIfAbsent(state, s -> {
            // diggable if some carried tool is correct for it, or it breaks by hand quickly
            var inv = player.getInventory();
            boolean handOk = state.getDestroySpeed(player.level(), pos) <= 1.2f;
            for (int i = 0; i < inv.getContainerSize(); i++) {
                var stack = inv.getItem(i);
                if (!stack.isEmpty() && stack.isCorrectToolForDrops(state)) {
                    return true;
                }
            }
            return handOk;
        });
    }

    private double digCost(BlockPos pos, BlockState state) {
        float hardness = Math.max(0.2f, state.getDestroySpeed(player.level(), pos));
        return 2.0 + hardness * 6.0;
    }
}
