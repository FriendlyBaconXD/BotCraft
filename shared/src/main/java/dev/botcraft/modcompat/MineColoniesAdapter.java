package dev.botcraft.modcompat;

import dev.botcraft.BotCraft;
import dev.botcraft.ai.Navigator;
import dev.botcraft.ai.task.BaseTask;
import dev.botcraft.ai.task.Task;
import dev.botcraft.bot.BotBrain;
import dev.botcraft.platform.Platform;
import dev.botcraft.util.Ids;
import dev.botcraft.world.WorldData;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;

/**
 * Optional MineColonies bridge. Reflection-only so BotCraft loads without
 * MineColonies and stays compatible across minor API differences.
 *
 * <p>When MineColonies is present, bots can create and own a real colony and
 * place a Town Hall so the colony is usable by the MineColonies system.</p>
 */
public final class MineColoniesAdapter implements ModAdapter {
    private static final String MOD_ID = "minecolonies";
    private static final String[] MANAGER_CLASSES = {
            "com.minecolonies.api.colony.IColonyManager",
            "com.minecolonies.api.colony.IColonyManager"
    };
    private static final String[] API_CLASSES = {
            "com.minecolonies.api.IMinecoloniesAPI",
            "com.minecolonies.api.IMinecoloniesAPI"
    };
    private static final String[] MOD_BLOCKS_CLASSES = {
            "com.minecolonies.api.blocks.ModBlocks",
            "com.minecolonies.apiimp.initializer.ModBlocksInitializer"
    };

    private final Map<UUID, Long> lastAttemptTick = new ConcurrentHashMap<>();
    private volatile boolean loggedMissingApi;

    @Override
    public String modId() {
        return MOD_ID;
    }

    @Override
    public boolean available() {
        return Platform.get().isModLoaded(MOD_ID);
    }

    @Override
    public void reset() {
        lastAttemptTick.clear();
        loggedMissingApi = false;
    }

    /** True if this bot already owns a MineColonies colony in its current level. */
    public boolean hasOwnedColony(ServerPlayer player) {
        return getOwnedColony(player) != null;
    }

    @Override
    public @Nullable Task periodicTask(BotBrain brain) {
        if (!available() || !BotCraft.config.allowMineColonies) {
            return null;
        }
        ServerPlayer player = brain.player();
        if (player == null || player.isRemoved() || player.level() == null) {
            return null;
        }
        if (!(player.level() instanceof ServerLevel level)) {
            return null;
        }
        // Only set up a colony in the overworld/base dimension.
        if (level.dimension() != Level.OVERWORLD) {
            return null;
        }
        // One colony is enough for the team; the configured lead bot owns it.
        if (!isColonyOwnerBot(brain)) {
            return null;
        }
        if (hasOwnedColony(player)) {
            return null;
        }
        long now = level.getGameTime();
        Long last = lastAttemptTick.get(player.getUUID());
        if (last != null && now - last < 200) {
            return null;
        }
        return new SetupColonyTask();
    }

    private static boolean isColonyOwnerBot(BotBrain brain) {
        // Prefer builder/first bot; fall back to any bot if names are customized.
        String name = brain.name();
        String first = BotCraft.config.nameForIndex(0);
        return name.equalsIgnoreCase(first) || brain.role() == BotBrain.Role.BUILDER;
    }

    public String statusFor(ServerPlayer player) {
        if (!available()) {
            return "MineColonies not installed";
        }
        Object colony = getOwnedColony(player);
        if (colony == null) {
            return "no owned colony";
        }
        Object id = invokeNoArg(colony, "getID");
        Object name = invokeNoArg(colony, "getName");
        Object center = invokeNoArg(colony, "getCenter");
        return "colony " + name + " (#" + id + ") center=" + center;
    }

    /** Attempts to create a colony for the bot and place a Town Hall. Idempotent. */
    public boolean ensureColony(ServerPlayer player) {
        if (!available() || player == null || !(player.level() instanceof ServerLevel level)) {
            return false;
        }
        if (level.dimension() != Level.OVERWORLD) {
            return false;
        }
        if (getOwnedColony(player) != null) {
            return true;
        }

        long now = level.getGameTime();
        Long last = lastAttemptTick.get(player.getUUID());
        if (last != null && now - last < 100) {
            return false;
        }
        lastAttemptTick.put(player.getUUID(), now);

        try {
            Object manager = getColonyManager();
            if (manager == null) {
                logMissingApi("colony manager unavailable");
                return false;
            }

            BlockPos placePos = chooseColonyPos(player, level);
            if (placePos == null) {
                return false;
            }
            // Ensure area is loaded enough for placement.
            if (!level.hasChunkAt(placePos)) {
                return false;
            }

            // Avoid colliding with an existing colony at/near this location.
            Object existingAtPos = invoke(manager, "getColonyByPosFromWorld",
                    new Class<?>[]{Level.class, BlockPos.class}, new Object[]{level, placePos});
            if (existingAtPos != null) {
                BotCraft.LOGGER.debug("[BotCraft] MineColonies: position {} already inside a colony", placePos);
                return false;
            }

            String colonyName = player.getScoreboardName() + " Colony";
            Object colony = createColony(manager, level, placePos, player, colonyName);
            if (colony == null) {
                return false;
            }

            boolean placedTownHall = placeTownHall(level, placePos, player, colony);
            if (!placedTownHall) {
                BotCraft.LOGGER.warn("[BotCraft] MineColonies: created colony for {} but could not place/register Town Hall automatically at {}",
                        player.getScoreboardName(), placePos);
            } else {
                BotCraft.LOGGER.info("[BotCraft] MineColonies: created colony '{}' for {} at {}",
                        colonyName, player.getScoreboardName(), placePos);
            }
            return true;
        } catch (Throwable t) {
            BotCraft.LOGGER.warn("[BotCraft] MineColonies integration failed for {}: {}", player.getScoreboardName(), t.toString());
            return false;
        }
    }

    private Object createColony(Object manager, ServerLevel level, BlockPos pos, ServerPlayer player, String colonyName) {
        // API: createColony(ServerLevel, BlockPos, Player, String colonyName, String pack)
        String[] packs = {"", "minecolonies:original", "minecolonies:caledonia", "minecolonies:colonial", "default"};
        for (Method m : manager.getClass().getMethods()) {
            if (!m.getName().equals("createColony")) {
                continue;
            }
            Class<?>[] p = m.getParameterTypes();
            try {
                if (p.length == 5
                        && Level.class.isAssignableFrom(p[0])
                        && BlockPos.class.isAssignableFrom(p[1])
                        && p[2].isAssignableFrom(player.getClass())
                        && p[3] == String.class
                        && p[4] == String.class) {
                    for (String pack : packs) {
                        try {
                            Object colony = m.invoke(manager, level, pos, player, colonyName, pack);
                            if (colony != null) {
                                return colony;
                            }
                        } catch (Throwable ignored) {
                            // try next pack name
                        }
                    }
                }
                // Older/simple signature fallback
                if (p.length == 4
                        && Level.class.isAssignableFrom(p[0])
                        && BlockPos.class.isAssignableFrom(p[1])
                        && p[2].isAssignableFrom(player.getClass())
                        && p[3] == String.class) {
                    Object colony = m.invoke(manager, level, pos, player, colonyName);
                    if (colony != null) {
                        return colony;
                    }
                }
            } catch (Throwable t) {
                BotCraft.LOGGER.debug("[BotCraft] MineColonies createColony via {} failed: {}", m, t.toString());
            }
        }
        return null;
    }

    private boolean placeTownHall(ServerLevel level, BlockPos pos, ServerPlayer player, Object colony) {
        try {
            BlockState state = findTownHallBlockState();
            if (state == null) {
                logMissingApi("Town Hall block not found");
                return false;
            }

            BlockPos placePos = findPlacementPos(level, pos);
            if (placePos == null) {
                return false;
            }

            // Place the hut block. Use flag 3 for client+neighbor updates.
            level.setBlock(placePos, state, 3);
            Object be = level.getBlockEntity(placePos);
            if (be == null) {
                BotCraft.LOGGER.warn("[BotCraft] MineColonies: Town Hall block entity missing at {}", placePos);
                return false;
            }

            // Configure tile entity (best effort; method names differ by version).
            invokeIfExists(be, "setColony", new Class<?>[]{findClass("com.minecolonies.api.colony.IColony")}, new Object[]{colony});

            Object style = invokeNoArg(colony, "getStructurePack");
            String packName = style instanceof String s ? s : "";
            if (packName == null || packName.isBlank()) {
                packName = "minecolonies:original";
            }
            // Some versions use StructurePackMeta objects; we only set when a string setter exists.
            invokeStringSetter(be, "setPackName", packName);
            invokeStringSetter(be, "setStructurePack", packName);

            // A minimal blueprint path; if invalid MineColonies can still have the registered building.
            String blueprintPath = "townhall/townhall1.blueprint";
            invokeStringSetter(be, "setBlueprintPath", blueprintPath);

            // Set mirror/rotation to NONE if available.
            setDefaultRotationMirror(be);

            // Register the building with the colony's server building manager.
            Object buildingManager = invokeNoArg(colony, "getServerBuildingManager");
            if (buildingManager == null) {
                buildingManager = invokeNoArg(colony, "getBuildingManager");
            }
            if (buildingManager != null) {
                Object building = invoke(buildingManager, "addNewBuilding",
                        new Class<?>[]{findClass("com.minecolonies.api.tileentities.AbstractTileEntityColonyBuilding"), Level.class},
                        new Object[]{be, level});
                if (building == null) {
                    // Try alternative signature order/types
                    building = invoke(buildingManager, "addNewBuilding",
                            new Class<?>[]{be.getClass(), Level.class}, new Object[]{be, level});
                }
                if (building != null) {
                    // Make sure building knows its tile entity.
                    invokeIfExists(building, "setTileEntity", new Class<?>[]{be.getClass().getSuperclass() == null ? be.getClass() : be.getClass().getSuperclass()}, new Object[]{be});
                    invokeIfExists(be, "setBuilding", new Class<?>[]{findClass("com.minecolonies.api.colony.buildings.IBuilding")}, new Object[]{building});
                    try {
                        be.getClass().getMethod("setChanged").invoke(be);
                    } catch (Throwable ignored) {
                    }
                    invokeStringSetter(building, "setStyle", packName); // best-effort, version-dependent
                }
            }

            // Mark the block entity changed.
            try {
                be.getClass().getMethod("setChanged").invoke(be);
            } catch (Throwable ignored) {
            }

            // Also nudge colony package manager so the owner sees it.
            try {
                Object pkg = invokeNoArg(colony, "getPackageManager");
                if (pkg != null) {
                    invoke(pkg, "updateSubscribers", new Class<?>[0], new Object[0]);
                }
            } catch (Throwable ignored) {
            }

            return true;
        } catch (Throwable t) {
            BotCraft.LOGGER.warn("[BotCraft] MineColonies Town Hall placement failed: {}", t.toString());
            return false;
        }
    }

    private static BlockPos findPlacementPos(ServerLevel level, BlockPos desired) {
        BlockPos base = desired.immutable();
        // Prefer a flat-ish spot at surface near desired position.
        BlockPos surface = new BlockPos(base.getX(), level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, base.getX(), base.getZ()), base.getZ());
        if (surface.getY() <= level.getMinBuildHeight() + 1) {
            surface = base;
        }
        // Try a small search around the target.
        int[] dxs = {0, 2, -2, 4, -4, 6, -6, 2, -2, 4, -4};
        int[] dzs = {0, 2, -2, 4, -4, 6, -6, -2, 2, -4, 4};
        for (int i = 0; i < dxs.length; i++) {
            int x = surface.getX() + dxs[i];
            int z = surface.getZ() + dzs[i];
            int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            BlockPos candidate = new BlockPos(x, y, z);
            if (!level.hasChunkAt(candidate)) continue;
            BlockState below = level.getBlockState(candidate.below());
            BlockState at = level.getBlockState(candidate);
            BlockState above = level.getBlockState(candidate.above());
            if (below.isSolidRender(level, candidate.below()) && at.canBeReplaced() && above.canBeReplaced()) {
                return candidate;
            }
        }
        // Fallback: place at surface even if replaceability check was strict.
        BlockState at = level.getBlockState(surface);
        BlockState above = level.getBlockState(surface.above());
        if (at.canBeReplaced() && above.canBeReplaced()) {
            return surface;
        }
        return null;
    }

    private static BlockPos chooseColonyPos(ServerPlayer player, ServerLevel level) {
        WorldData data = WorldData.get();
        BlockPos base = data.basePos();
        if (base != null) {
            // Offset from base so it doesn't land inside the house.
            return base.offset(10, 0, 10);
        }
        return player.blockPosition();
    }

    @Nullable
    private Object getOwnedColony(ServerPlayer player) {
        try {
            Object manager = getColonyManager();
            if (manager == null || !(player.level() instanceof ServerLevel level)) {
                return null;
            }
            Object byOwner = invoke(manager, "getIColonyByOwner",
                    new Class<?>[]{Level.class, net.minecraft.world.entity.player.Player.class},
                    new Object[]{level, player});
            if (byOwner != null) {
                return byOwner;
            }
            byOwner = invoke(manager, "getIColonyByOwner",
                    new Class<?>[]{Level.class, UUID.class},
                    new Object[]{level, player.getUUID()});
            return byOwner;
        } catch (Throwable t) {
            return null;
        }
    }

    @Nullable
    private Object getColonyManager() {
        // Try IMinecoloniesAPI.getInstance().getColonyManager()
        for (String apiName : API_CLASSES) {
            try {
                Class<?> apiClass = Class.forName(apiName);
                Object api = apiClass.getMethod("getInstance").invoke(null);
                if (api != null) {
                    Object mgr = api.getClass().getMethod("getColonyManager").invoke(api);
                    if (mgr != null) return mgr;
                }
            } catch (Throwable ignored) {
            }
        }
        // Try IColonyManager.getInstance() static
        for (String name : MANAGER_CLASSES) {
            try {
                Class<?> cls = Class.forName(name);
                Method m = cls.getMethod("getInstance");
                Object mgr = m.invoke(null);
                if (mgr != null) return mgr;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    @Nullable
    private static BlockState findTownHallBlockState() {
        // ModBlocks.blockHutTownHall is a field in many versions.
        for (String clsName : MOD_BLOCKS_CLASSES) {
            try {
                Class<?> cls = Class.forName(clsName);
                Field f = cls.getField("blockHutTownHall");
                Object value = f.get(null);
                BlockState state = toBlockState(value);
                if (state != null) {
                    return state;
                }
            } catch (Throwable ignored) {
            }
        }
        // Try getHutFromBuilding / registry-style lookups.
        for (String clsName : MOD_BLOCKS_CLASSES) {
            try {
                Class<?> cls = Class.forName(clsName);
                for (Method m : cls.getMethods()) {
                    if (!Modifier.isStatic(m.getModifiers())) continue;
                    if (m.getName().equals("getHutFromBuilding") && m.getParameterCount() == 1 && m.getParameterTypes()[0] == String.class) {
                        Object value = m.invoke(null, "townhall");
                        BlockState state = toBlockState(value);
                        if (state != null) {
                            return state;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        // Last resort: registry lookup by block id.
        try {
            net.minecraft.world.item.Item item = Ids.item("minecolonies:blockhuttownhall");
            if (item instanceof net.minecraft.world.item.BlockItem bi) {
                return bi.getBlock().defaultBlockState();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    @Nullable
    private static BlockState toBlockState(Object value) {
        if (value instanceof Block b) {
            return b.defaultBlockState();
        }
        if (value instanceof java.util.function.Supplier<?> supplier) {
            try {
                Object supplied = supplier.get();
                if (supplied instanceof Block b) {
                    return b.defaultBlockState();
                }
            } catch (Throwable ignored) {
            }
        }
        // DeferredHolder#get() is also available as method.
        if (value != null) {
            try {
                Method get = value.getClass().getMethod("get");
                Object supplied = get.invoke(value);
                if (supplied instanceof Block b) {
                    return b.defaultBlockState();
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static void setDefaultRotationMirror(Object be) {
        try {
            Class<?> rmClass = Class.forName("com.ldtteam.structurize.api.RotationMirror");
            Object none = null;
            for (Object constant : rmClass.getEnumConstants()) {
                if (constant.toString().equalsIgnoreCase("NONE") || constant.toString().equalsIgnoreCase("NORTH_NONE")) {
                    none = constant;
                    break;
                }
            }
            if (none == null && rmClass.getEnumConstants().length > 0) {
                none = rmClass.getEnumConstants()[0];
            }
            if (none != null) {
                for (Method m : be.getClass().getMethods()) {
                    if (m.getName().equals("setRotationMirror") && m.getParameterCount() == 1 && m.getParameterTypes()[0].isAssignableFrom(none.getClass())) {
                        m.invoke(be, none);
                        return;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void invokeStringSetter(Object target, String method, String value) {
        try {
            Method m = target.getClass().getMethod(method, String.class);
            m.invoke(target, value);
        } catch (Throwable ignored) {
        }
    }

    private static void invokeIfExists(Object target, String method, Class<?>[] types, Object[] args) {
        if (target == null) return;
        try {
            if (types != null && types.length > 0) {
                // If any type class couldn't be resolved, try name-based fallback.
                boolean hasNull = false;
                for (Class<?> t : types) if (t == null) hasNull = true;
                if (!hasNull) {
                    Method m = target.getClass().getMethod(method, types);
                    m.invoke(target, args);
                    return;
                }
            }
            // fallback: match by name and param count
            for (Method m : target.getClass().getMethods()) {
                if (m.getName().equals(method) && m.getParameterCount() == args.length) {
                    m.invoke(target, args);
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static Object invoke(Object target, String method, Class<?>[] types, Object[] args) {
        if (target == null) return null;
        try {
            if (types != null) {
                boolean hasNull = false;
                for (Class<?> t : types) if (t == null) hasNull = true;
                if (!hasNull) {
                    return target.getClass().getMethod(method, types).invoke(target, args);
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            for (Method m : target.getClass().getMethods()) {
                if (!m.getName().equals(method) || m.getParameterCount() != args.length) continue;
                boolean ok = true;
                if (types != null) {
                    Class<?>[] p = m.getParameterTypes();
                    for (int i = 0; i < p.length; i++) {
                        Class<?> want = types[i];
                        if (want != null && !p[i].isAssignableFrom(want) && !want.isAssignableFrom(p[i]) && !p[i].isAssignableFrom(args[i].getClass())) {
                            ok = false;
                            break;
                        }
                    }
                }
                if (!ok) continue;
                return m.invoke(target, args);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Object invokeNoArg(Object target, String name) {
        if (target == null) return null;
        try {
            return target.getClass().getMethod(name).invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Nullable
    private static Class<?> findClass(String name) {
        try {
            return Class.forName(name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void logMissingApi(String detail) {
        if (!loggedMissingApi) {
            loggedMissingApi = true;
            BotCraft.LOGGER.warn("[BotCraft] MineColonies detected but API lookup failed: {}", detail);
        }
    }

    /** Small task that walks near base and creates a colony. */
    public final class SetupColonyTask extends BaseTask {
        public SetupColonyTask() {
            super(600, true);
        }

        @Override
        protected Result tickInternal(BotBrain brain) {
            ServerPlayer player = brain.player();
            if (!(player.level() instanceof ServerLevel level)) {
                return Result.FAIL;
            }
            if (getOwnedColony(player) != null) {
                brain.setStatus("MineColonies colony ready");
                return Result.SUCCESS;
            }

            BlockPos target = chooseColonyPos(player, level);
            if (target == null) {
                return Result.FAIL;
            }
            double dist = Math.sqrt(player.blockPosition().distSqr(target));
            if (dist > 6.0) {
                brain.setStatus("walking to colony site (" + (int) dist + "m)");
                brain.navigator().moveTo(target, Navigator.Options.WALK, 1.0);
                return Result.RUNNING;
            }

            brain.navigator().stop();
            brain.setStatus("setting up MineColonies colony");
            boolean ok = ensureColony(player);
            if (ok && getOwnedColony(player) != null) {
                brain.say("Founded a MineColonies colony!");
                return Result.SUCCESS;
            }
            // If creation failed (e.g. too close / bad position), don't spin forever.
            return Result.FAIL;
        }

        @Override
        public String name() {
            return "minecolonies-colony";
        }
    }
}
