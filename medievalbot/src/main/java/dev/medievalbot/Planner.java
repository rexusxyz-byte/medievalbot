package dev.medievalbot;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.item.crafting.display.RecipeDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplayContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** Menentukan langkah berikutnya untuk mendapatkan suatu barang. */
public class Planner {
    public enum Kind { MINE, HUNT, CRAFT, SMELT, FAIL }

    /** MINE: blocks. HUNT: mob. CRAFT/SMELT: take diambil dari tas, item x count dihasilkan. */
    public record Step(Kind kind, Item item, int count, Predicate<BlockState> blocks, String mob,
                       Map<Item, Integer> take, String problem, Block station) {}

    private record Made(Recipe<?> recipe, int count) {}

    private final Map<Item, List<Made>> recipes = new HashMap<>();
    private final Map<Item, Integer> bag;
    private ServerLevel level;
    private BlockPos center;

    private final Role role;

    public Planner(Map<Item, Integer> bag, Role role) {
        this.bag = bag;
        this.role = role;
    }

    static String id(Item item) { return BuiltInRegistries.ITEM.getKey(item).getPath(); }

    private static final Map<String, String> LABELS = Map.ofEntries(Map.entry("cobblestone", "batu"),
            Map.entry("stone", "batu halus"), Map.entry("sand", "pasir"), Map.entry("dirt", "tanah"),
            Map.entry("coal", "batubara"), Map.entry("raw_iron", "besi mentah"), Map.entry("iron_ingot", "besi"),
            Map.entry("raw_gold", "emas mentah"), Map.entry("gold_ingot", "emas"), Map.entry("raw_copper", "tembaga mentah"),
            Map.entry("diamond", "berlian"), Map.entry("wheat", "gandum"), Map.entry("wheat_seeds", "bibit gandum"),
            Map.entry("carrot", "wortel"), Map.entry("potato", "kentang"), Map.entry("bread", "roti"),
            Map.entry("torch", "obor"), Map.entry("stick", "tongkat"), Map.entry("glass", "kaca"),
            Map.entry("crafting_table", "meja crafting"), Map.entry("furnace", "tungku"), Map.entry("leather", "kulit"),
            Map.entry("beef", "daging sapi"), Map.entry("porkchop", "daging babi"), Map.entry("chicken", "daging ayam"),
            Map.entry("mutton", "daging domba"), Map.entry("cod", "ikan cod"), Map.entry("salmon", "ikan salmon"),
            Map.entry("string", "benang"), Map.entry("bone", "tulang"), Map.entry("feather", "bulu"));

    /** Nama yang enak dibaca di chat, misalnya oak_log jadi "kayu oak". */
    static String label(Item item) {
        String id = id(item);
        if (id.endsWith("_log")) return "kayu " + id.replace("_log", "").replace('_', ' ');
        if (id.endsWith("_planks")) return "papan " + id.replace("_planks", "").replace('_', ' ');
        return LABELS.getOrDefault(id, id.replace('_', ' '));
    }

    static Item byName(String name) {
        for (Item item : BuiltInRegistries.ITEM) if (id(item).equals(name)) return item;
        return null;
    }

    static boolean isLog(Item item) { return new ItemStack(item).is(ItemTags.LOGS); }

    public int logs() {
        int n = 0;
        for (Map.Entry<Item, Integer> e : bag.entrySet()) if (isLog(e.getKey())) n += e.getValue();
        return n;
    }

    private int has(Item item) { return bag.getOrDefault(item, 0); }

    public Step next(ServerLevel level, BlockPos center, Item item, int count) {
        this.level = level;
        this.center = center;
        if (recipes.isEmpty()) index();
        return plan(item, count, new HashSet<>());
    }

    private void index() {
        var context = SlotDisplayContext.fromLevel(level);
        for (RecipeHolder<?> holder : level.getServer().getRecipeManager().getRecipes()) {
            Recipe<?> recipe = holder.value();
            if (!(recipe instanceof CraftingRecipe) && !(recipe instanceof SmeltingRecipe)) continue;
            for (RecipeDisplay display : recipe.display()) {
                ItemStack result = display.result().resolveForFirstStack(context);
                if (result.isEmpty()) continue;
                recipes.computeIfAbsent(result.getItem(), k -> new ArrayList<>())
                        .add(new Made(recipe, result.getCount()));
                break;
            }
        }
    }

    private static Step fail(String problem) {
        return new Step(Kind.FAIL, null, 0, null, null, null, problem, null);
    }

    private Step mine(Item item, int count, Predicate<BlockState> blocks, String tool, Set<Item> seen) {
        if (tool != null && !hasTool(tool)) return plan(byName(tool), 1, seen);
        return new Step(Kind.MINE, item, count, blocks, null, null, null, null);
    }

    /** Cukup kalau punya alat yang setingkat atau lebih bagus. */
    private boolean hasTool(String tool) {
        List<String> tiers = List.of("wooden", "stone", "iron", "diamond", "netherite");
        int need = tiers.indexOf(tool.substring(0, tool.indexOf('_')));
        // Mei sudah memegang beliung besi, jadi tidak perlu bikin lagi
        if (need <= tiers.indexOf("iron")) return true;
        for (int i = need; i < tiers.size(); i++)
            if (has(byName(tiers.get(i) + "_pickaxe")) > 0) return true;
        return false;
    }

    private static Step hunt(Item item, int count, String mob) {
        return new Step(Kind.HUNT, item, count, null, mob, null, null, null);
    }

    /** Bahan yang diambil langsung dari alam. null = harus dibuat. */
    private Step natural(Item item, int count, Set<Item> seen) {
        String name = id(item);
        if (isLog(item)) {
            Block block = Block.byItem(item);
            return mine(item, count, s -> s.is(block), null, seen);
        }
        if (name.endsWith("_wool")) return hunt(item, count, "sheep");
        return switch (name) {
            case "cobblestone" -> mine(item, count, s -> s.is(Blocks.STONE), "wooden_pickaxe", seen);
            case "coal" -> mine(item, count, s -> s.is(BlockTags.COAL_ORES), "wooden_pickaxe", seen);
            case "raw_iron" -> mine(item, count, s -> s.is(BlockTags.IRON_ORES), "stone_pickaxe", seen);
            case "raw_copper" -> mine(item, count, s -> s.is(BlockTags.COPPER_ORES), "stone_pickaxe", seen);
            case "lapis_lazuli" -> mine(item, count, s -> s.is(BlockTags.LAPIS_ORES), "stone_pickaxe", seen);
            case "raw_gold" -> mine(item, count, s -> s.is(BlockTags.GOLD_ORES), "iron_pickaxe", seen);
            case "diamond" -> mine(item, count, s -> s.is(BlockTags.DIAMOND_ORES), "iron_pickaxe", seen);
            case "redstone" -> mine(item, count, s -> s.is(BlockTags.REDSTONE_ORES), "iron_pickaxe", seen);
            case "emerald" -> mine(item, count, s -> s.is(BlockTags.EMERALD_ORES), "iron_pickaxe", seen);
            case "sand", "gravel", "dirt", "cactus", "sugar_cane", "pumpkin", "melon", "brown_mushroom",
                 "red_mushroom", "dandelion", "poppy" -> {
                Block block = Block.byItem(item);
                yield mine(item, count, s -> s.is(block), null, seen);
            }
            case "wheat_seeds" -> mine(item, count, s -> s.is(Blocks.SHORT_GRASS) || s.is(Blocks.TALL_GRASS), null, seen);
            case "wheat" -> mine(item, count, s -> s.is(Blocks.WHEAT) && s.getValue(net.minecraft.world.level.block.CropBlock.AGE) == 7, null, seen);
            case "obsidian" -> mine(item, count, s -> s.is(Blocks.OBSIDIAN), "diamond_pickaxe", seen);
            case "clay_ball" -> mine(item, count, s -> s.is(Blocks.CLAY), null, seen);
            case "flint" -> mine(item, count, s -> s.is(Blocks.GRAVEL), null, seen);
            case "leather", "beef" -> hunt(item, count, "cow");
            case "porkchop" -> hunt(item, count, "pig");
            case "mutton" -> hunt(item, count, "sheep");
            case "chicken", "feather" -> hunt(item, count, "chicken");
            case "string", "spider_eye" -> hunt(item, count, "spider");
            case "bone", "arrow" -> name.equals("bone") ? hunt(item, count, "skeleton") : null;
            case "gunpowder" -> hunt(item, count, "creeper");
            case "rotten_flesh" -> hunt(item, count, "zombie");
            case "ender_pearl" -> hunt(item, count, "enderman");
            default -> null;
        };
    }

    private List<Item> options(Ingredient ingredient) {
        List<Item> options = new ArrayList<>();
        for (Item item : BuiltInRegistries.ITEM) if (ingredient.test(new ItemStack(item))) options.add(item);
        BlockPos tree = Resources.nearest(level, center, s -> s.is(BlockTags.LOGS), Set.of());
        String species = tree == null ? "oak"
                : id(level.getBlockState(tree).getBlock().asItem()).replace("_log", "");
        // utamakan yang sudah ada di tas, lalu yang sesuai pohon terdekat
        options.sort((a, b) -> score(b, species) - score(a, species));
        return options;
    }

    private int score(Item item, String species) {
        if (has(item) > 0) return 1000 + has(item);
        for (Made made : recipes.getOrDefault(item, List.of()))
            for (Ingredient in : made.recipe().placementInfo().ingredients())
                for (Item owned : bag.keySet())
                    if (has(owned) > 0 && isLog(owned) && in.test(new ItemStack(owned))) return 500;
        return id(item).startsWith(species + "_") ? 100 : 0;
    }

    private Step plan(Item item, int count, Set<Item> seen) {
        if (item == null) return fail("aku nggak kenal barang itu");
        if (has(item) >= count) return null;
        if (!seen.add(item) || seen.size() > 14) return fail("resepnya muter-muter di " + label(item));
        Step natural = natural(item, count, seen);
        if (natural != null) return natural;
        Step problem = fail("belum tahu cara dapat " + label(item));
        for (Made made : recipes.getOrDefault(item, List.of())) {
            Step step = fromRecipe(item, count, made, new HashSet<>(seen));
            if (step != null && step.kind() != Kind.FAIL) return step;
            if (step != null) problem = step;
        }
        // tidak punya resep: cari bloknya langsung di alam
        if (!recipes.containsKey(item) && Block.byItem(item) != Blocks.AIR) {
            Block block = Block.byItem(item);
            return mine(item, count, s -> s.is(block), null, seen);
        }
        return problem;
    }

    private boolean nearby(Block block) {
        return Resources.nearest(level, center, s -> s.is(block), Set.of()) != null;
    }

    private Step fromRecipe(Item item, int count, Made made, Set<Item> seen) {
        List<Ingredient> ingredients = made.recipe().placementInfo().ingredients();
        if (ingredients.isEmpty()) return fail("resep " + label(item) + " khusus");
        Map<Item, Integer> take = new HashMap<>();
        Map<Item, Integer> short_ = new HashMap<>();
        for (Ingredient ingredient : ingredients) {
            List<Item> options = options(ingredient);
            if (options.isEmpty()) return fail("bahan " + label(item) + " tidak ada");
            Item chosen = options.get(0);
            for (Item option : options)
                if (has(option) > take.getOrDefault(option, 0)) { chosen = option; break; }
            take.merge(chosen, 1, Integer::sum);
            if (take.get(chosen) > has(chosen)) short_.put(chosen, take.get(chosen));
        }
        for (Map.Entry<Item, Integer> e : short_.entrySet())
            return plan(e.getKey(), e.getValue(), seen);

        if (made.recipe() instanceof SmeltingRecipe) {
            if (!nearby(Blocks.FURNACE) && has(Items.FURNACE) == 0) return plan(Items.FURNACE, 1, seen);
            if (has(Items.COAL) > 0) take.merge(Items.COAL, 1, Integer::sum);
            else return plan(Items.COAL, 1, seen);
            return new Step(Kind.SMELT, item, made.count(), null, null, take, null, Blocks.FURNACE);
        }
        Block station = null;
        String name = id(item);
        if (ingredients.size() > 4 || name.endsWith("_pickaxe") || name.endsWith("_axe")
                || name.endsWith("_sword") || name.endsWith("_shovel") || name.endsWith("_hoe")
                || name.endsWith("_door") || name.equals("bread")) {
            station = Blocks.CRAFTING_TABLE;
            if (!nearby(station) && has(Items.CRAFTING_TABLE) == 0) return plan(Items.CRAFTING_TABLE, 1, seen);
        }
        return new Step(Kind.CRAFT, item, made.count(), null, null, take, null, station);
    }
}
