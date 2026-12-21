package dev.botcraft.world;

import dev.botcraft.util.Ids;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;

import java.util.ArrayList;
import java.util.List;

/**
 * Deterministic building blueprints (offsets relative to an origin block).
 * Because generation is a pure function of the origin + bot count, a build can
 * be interrupted (death, night, missing materials) and resumed later simply by
 * re-running the same blueprint: already-correct blocks are skipped.
 */
public final class Blueprint {
    private Blueprint() {
    }

    public record Placement(BlockPos rel, List<Item> acceptable, boolean scaffold) {
        public Placement(BlockPos rel, List<Item> acceptable) {
            this(rel, acceptable, false);
        }
    }

    /** All registered items carrying a tag (includes modded variants). */
    public static List<Item> itemsByTag(String tagId) {
        var tag = Ids.itemTag(tagId);
        List<Item> out = new ArrayList<>();
        for (Item item : BuiltInRegistries.ITEM) {
            if (item.getDefaultInstance().is(tag)) {
                out.add(item);
            }
        }
        return out;
    }

    public static List<Item> one(String itemId) {
        return List.of(Ids.item(itemId));
    }

    public static List<Item> wallMaterial() {
        List<Item> out = new ArrayList<>();
        out.addAll(itemsByTag("minecraft:planks"));
        out.add(Ids.item("minecraft:cobblestone"));
        out.add(Ids.item("minecraft:stone_bricks"));
        out.add(Ids.item("minecraft:deepslate_bricks"));
        out.add(Ids.item("minecraft:bricks"));
        return out;
    }

    /**
     * Starter house: 9x7 footprint. Origin = centre of the floor (the block the
     * bot stands on at ground level). Floor at y0, walls y+1..y+3, flat slab
     * roof at y+4 with a one-block overhang handled by the outer ring.
     */
    public static List<Placement> house(int bedCount) {
        List<Placement> out = new ArrayList<>();
        List<Item> planks = itemsByTag("minecraft:planks");
        List<Item> wall = wallMaterial();
        List<Item> logs = itemsByTag("minecraft:logs");
        List<Item> glass = new ArrayList<>(itemsByTag("minecraft:glass_blocks"));
        glass.addAll(itemsByTag("minecraft:glass_panes"));

        // floor
        for (int x = -4; x <= 4; x++) {
            for (int z = -3; z <= 3; z++) {
                out.add(new Placement(new BlockPos(x, 0, z), planks));
            }
        }
        // walls with window holes + door gap on +Z centre
        for (int y = 1; y <= 3; y++) {
            for (int x = -4; x <= 4; x++) {
                for (int z = -3; z <= 3; z++) {
                    boolean perimeter = x == -4 || x == 4 || z == -3 || z == 3;
                    if (!perimeter) continue;
                    boolean corner = (Math.abs(x) == 4 && Math.abs(z) == 3);
                    boolean doorGap = (z == 3 && x == 0 && y <= 2);
                    boolean window = y == 2 && ((z == -3 && (x == -2 || x == 2)) || (Math.abs(x) == 4 && z == 0));
                    if (doorGap) continue;
                    if (window) {
                        out.add(new Placement(new BlockPos(x, y, z), glass));
                    } else if (corner) {
                        out.add(new Placement(new BlockPos(x, y, z), logs));
                    } else {
                        out.add(new Placement(new BlockPos(x, y, z), wall));
                    }
                }
            }
        }
        // door (oak-ish, any door item; bottom half placement)
        List<Item> doors = itemsByTag("minecraft:doors");
        out.add(new Placement(new BlockPos(0, 1, 3), doors));

        // roof: full slab layer with overhang ring, at y+4
        List<Item> slabs = new ArrayList<>();
        for (Item pl : planks) {
            Item slab = Ids.item(Ids.idOf(pl) + "_slab");
            if (slab != null) slabs.add(slab);
        }
        if (slabs.isEmpty()) slabs = one("minecraft:oak_slab");
        for (int x = -5; x <= 5; x++) {
            for (int z = -4; z <= 4; z++) {
                out.add(new Placement(new BlockPos(x, 4, z), slabs));
            }
        }

        // interior: beds along the back wall, crafting table, furnace, chests, torches
        List<Item> beds = itemsByTag("minecraft:beds");
        int bedSlots = Math.max(1, bedCount);
        for (int i = 0; i < bedSlots; i++) {
            int x = -3 + (i % 3) * 2;
            int z = -2 + (i / 3) * 2;
            if (z > 1) z = 1;
            if (!beds.isEmpty()) {
                out.add(new Placement(new BlockPos(x, 1, z), beds));
            }
        }
        out.add(new Placement(new BlockPos(3, 1, -2), one("minecraft:crafting_table")));
        out.add(new Placement(new BlockPos(4, 1, -2), one("minecraft:furnace")));
        out.add(new Placement(new BlockPos(-4, 1, -1), one("minecraft:chest")));
        out.add(new Placement(new BlockPos(-4, 1, 0), one("minecraft:chest")));
        List<Item> torches = new ArrayList<>();
        torches.add(Ids.item("minecraft:torch"));
        torches.addAll(itemsByTag("minecraft:wall_torches"));
        for (int[] tp : new int[][]{{-3, -2}, {3, -2}, {-3, 1}, {3, 1}}) {
            out.add(new Placement(new BlockPos(tp[0], 2, tp[1]), torches));
        }
        // scaffold dirt tower at the back-right corner (removed after building)
        List<Item> dirt = new ArrayList<>(List.of(Ids.item("minecraft:dirt"), Ids.item("minecraft:cobblestone")));
        for (int y = 1; y <= 5; y++) {
            out.add(new Placement(new BlockPos(5, y, -3), dirt, true));
        }
        return out;
    }

    /** Nether portal frame, origin at bottom-left corner of the frame (floor level). Interior is 2 wide x 3 tall. */
    public static List<Placement> netherPortal() {
        List<Placement> out = new ArrayList<>();
        List<Item> obsidian = one("minecraft:obsidian");
        List<Item> corner = new ArrayList<>(List.of(Ids.item("minecraft:obsidian"), Ids.item("minecraft:iron_block"), Ids.item("minecraft:crying_obsidian")));
        for (int x = 0; x <= 3; x++) {
            out.add(new Placement(new BlockPos(x, 0, 0), x == 0 || x == 3 ? corner : obsidian));
            out.add(new Placement(new BlockPos(x, 4, 0), obsidian));
        }
        for (int y = 1; y <= 3; y++) {
            out.add(new Placement(new BlockPos(0, y, 0), obsidian));
            out.add(new Placement(new BlockPos(3, y, 0), obsidian));
        }
        return out;
    }

    /** Animal pen: 7x7 fence ring with a gate. Origin = pen centre (ground). */
    public static List<Placement> animalPen() {
        List<Placement> out = new ArrayList<>();
        List<Item> fence = new ArrayList<>(itemsByTag("minecraft:fences"));
        fence.addAll(itemsByTag("minecraft:fence_gates"));
        for (int x = -3; x <= 3; x++) {
            for (int z = -3; z <= 3; z++) {
                if (x == -3 || x == 3 || z == -3 || z == 3) {
                    out.add(new Placement(new BlockPos(x, 1, z), fence));
                }
            }
        }
        return out;
    }

    /** Farm path/water-channel dressing around a plot. Soil itself is tilled by FarmTask. */
    public static List<Placement> farmDressing() {
        List<Placement> out = new ArrayList<>();
        List<Item> slabs = new ArrayList<>();
        for (Item pl : itemsByTag("minecraft:planks")) {
            Item slab = Ids.item(Ids.idOf(pl) + "_slab");
            if (slab != null) slabs.add(slab);
        }
        if (slabs.isEmpty()) slabs = one("minecraft:oak_slab");
        // a slab path along the south edge of the plot (origin row)
        for (int x = 0; x <= 8; x++) {
            out.add(new Placement(new BlockPos(x, 1, 5), slabs));
        }
        return out;
    }
}
