package com.customswords;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionType;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Recipes are 3x3 grids stored in recipes.yml, row by row (top-left to bottom-right).
 * Each entry is a MATERIAL name, optionally with a potion type (SPLASH_POTION:strong_healing),
 * or AIR for an empty slot.
 */
class RecipeManager {

    private final CustomSwords plugin;
    private final File file;
    private final Map<CustomSwords.SwordType, String[]> recipes = new EnumMap<>(CustomSwords.SwordType.class);

    RecipeManager(CustomSwords plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "recipes.yml");
    }

    private static String[] defaults(CustomSwords.SwordType t) {
        String N = "NETHERITE_INGOT", GA = "GOLDEN_APPLE", ST = "STICK";
        return switch (t) {
            case DASH -> new String[]{
                    "FEATHER", "DIAMOND_SWORD", "FEATHER",
                    "COBWEB", N, "COBWEB",
                    "FEATHER", "DIAMOND_SWORD", "FEATHER"};
            case BOLT -> new String[]{
                    "LIGHTNING_ROD", "TORCH", "LIGHTNING_ROD",
                    GA, N, GA,
                    "LIGHTNING_ROD", "TORCH", "LIGHTNING_ROD"};
            case HEART -> new String[]{
                    "SPLASH_POTION:strong_healing", GA, "SPLASH_POTION:strong_healing",
                    "REDSTONE", N, "REDSTONE",
                    "SPLASH_POTION:strong_healing", ST, "SPLASH_POTION:strong_healing"};
            case VOID -> new String[]{
                    "SCULK_SENSOR", GA, "SCULK_SENSOR",
                    "COAL", N, "COAL",
                    "SCULK_SENSOR", ST, "SCULK_SENSOR"};
        };
    }

    void load() {
        recipes.clear();
        YamlConfiguration y = file.exists() ? YamlConfiguration.loadConfiguration(file) : new YamlConfiguration();
        for (CustomSwords.SwordType t : CustomSwords.SwordType.values()) {
            String[] arr = defaults(t);
            List<String> list = y.getStringList("recipes." + t.id);
            if (list.size() == 9) {
                String[] parsed = new String[9];
                boolean ok = true;
                for (int i = 0; i < 9; i++) {
                    String s = list.get(i).trim();
                    if (s.isEmpty() || s.equalsIgnoreCase("AIR")) {
                        parsed[i] = null;
                    } else if (icon(s) == null) {
                        plugin.getLogger().warning("Invalid item '" + s + "' in recipes.yml (" + t.id + ", slot " + (i + 1) + "), using default recipe.");
                        ok = false;
                        break;
                    } else {
                        parsed[i] = s;
                    }
                }
                if (ok) arr = parsed;
            }
            recipes.put(t, arr);
        }
        save();
    }

    void save() {
        plugin.getDataFolder().mkdirs();
        YamlConfiguration y = new YamlConfiguration();
        for (Map.Entry<CustomSwords.SwordType, String[]> e : recipes.entrySet()) {
            List<String> list = new ArrayList<>();
            for (String s : e.getValue()) list.add(s == null ? "AIR" : s);
            y.set("recipes." + e.getKey().id, list);
        }
        try {
            y.save(file);
        } catch (IOException ex) {
            plugin.getLogger().warning("Could not save recipes.yml: " + ex.getMessage());
        }
    }

    String[] get(CustomSwords.SwordType t) {
        return recipes.get(t).clone();
    }

    void set(CustomSwords.SwordType t, String[] arr) {
        recipes.put(t, arr.clone());
        save();
    }

    /** Another sword that already uses exactly this recipe, or null. */
    CustomSwords.SwordType conflict(CustomSwords.SwordType self, String[] arr) {
        for (Map.Entry<CustomSwords.SwordType, String[]> e : recipes.entrySet()) {
            if (e.getKey() != self && Arrays.equals(e.getValue(), arr)) return e.getKey();
        }
        return null;
    }

    /** Key for an item: MATERIAL, or MATERIAL:potiontype for potions. Null for empty. */
    static String key(ItemStack it) {
        if (it == null || it.getType().isAir()) return null;
        String k = it.getType().name();
        if (it.hasItemMeta() && it.getItemMeta() instanceof PotionMeta pm && pm.getBasePotionType() != null) {
            k += ":" + pm.getBasePotionType().getKey().getKey();
        }
        return k;
    }

    /** Builds a display item from a stored key, or null if invalid. */
    ItemStack icon(String key) {
        if (key == null) return null;
        String[] p = key.split(":", 2);
        Material m = Material.matchMaterial(p[0]);
        if (m == null || m.isAir() || !m.isItem()) return null;
        ItemStack it = new ItemStack(m);
        if (p.length == 2 && it.getItemMeta() instanceof PotionMeta pm) {
            PotionType pt = Registry.POTION.get(NamespacedKey.minecraft(p[1].toLowerCase()));
            if (pt == null) return null;
            pm.setBasePotionType(pt);
            it.setItemMeta(pm);
        }
        return it;
    }

    /** Which sword (if any) the 3x3 grid crafts. */
    CustomSwords.SwordType match(ItemStack[] matrix) {
        if (matrix == null || matrix.length != 9) return null;
        outer:
        for (Map.Entry<CustomSwords.SwordType, String[]> e : recipes.entrySet()) {
            String[] r = e.getValue();
            for (int i = 0; i < 9; i++) {
                String actual = key(matrix[i]);
                if (r[i] == null ? actual != null : !r[i].equals(actual)) continue outer;
            }
            return e.getKey();
        }
        return null;
    }
}
