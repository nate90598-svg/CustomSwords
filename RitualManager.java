package com.customswords;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Item;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Only one ritual can run at a time. State survives restarts (data.yml). */
class RitualManager {

    private final CustomSwords plugin;
    private final File file;

    private CustomSwords.SwordType sword;
    private String world = "world";
    private int x, y_, z;
    private long endMillis, totalMillis;
    private UUID crafter;
    private BossBar bar;
    private BukkitTask task;
    private final Map<UUID, List<String>> pending = new HashMap<>();

    RitualManager(CustomSwords plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "data.yml");
    }

    boolean isActive() {
        return sword != null;
    }

    // ------------------------------------------------------------------ persistence

    void load() {
        if (!file.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);

        ConfigurationSection ps = y.getConfigurationSection("pending");
        if (ps != null) {
            for (String k : ps.getKeys(false)) {
                try {
                    pending.put(UUID.fromString(k), new ArrayList<>(ps.getStringList(k)));
                } catch (IllegalArgumentException ignored) {
                }
            }
        }

        if (y.getBoolean("ritual.active")) {
            CustomSwords.SwordType t = CustomSwords.SwordType.fromString(y.getString("ritual.sword"));
            if (t == null) return;
            sword = t;
            world = y.getString("ritual.world", "world");
            x = y.getInt("ritual.x");
            y_ = y.getInt("ritual.y");
            z = y.getInt("ritual.z");
            endMillis = y.getLong("ritual.end");
            totalMillis = Math.max(1000L, y.getLong("ritual.total"));
            try {
                String c = y.getString("ritual.crafter");
                crafter = c == null ? null : UUID.fromString(c);
            } catch (IllegalArgumentException ex) {
                crafter = null;
            }
            if (System.currentTimeMillis() >= endMillis) finish();
            else beginBar();
        }
    }

    void save() {
        plugin.getDataFolder().mkdirs();
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("ritual.active", sword != null);
        if (sword != null) {
            cfg.set("ritual.sword", sword.id);
            cfg.set("ritual.world", world);
            cfg.set("ritual.x", x);
            cfg.set("ritual.y", y_);
            cfg.set("ritual.z", z);
            cfg.set("ritual.end", endMillis);
            cfg.set("ritual.total", totalMillis);
            cfg.set("ritual.crafter", crafter == null ? null : crafter.toString());
        }
        for (Map.Entry<UUID, List<String>> e : pending.entrySet()) {
            if (!e.getValue().isEmpty()) cfg.set("pending." + e.getKey(), e.getValue());
        }
        try {
            cfg.save(file);
        } catch (IOException ex) {
            plugin.getLogger().warning("Could not save data.yml: " + ex.getMessage());
        }
    }

    // ------------------------------------------------------------------ lifecycle

    void start(Player player, CustomSwords.SwordType t, Location table) {
        sword = t;
        world = table.getWorld().getName();
        x = table.getBlockX();
        y_ = table.getBlockY();
        z = table.getBlockZ();
        crafter = player.getUniqueId();
        totalMillis = Math.max(1, plugin.getConfig().getLong("ritual.duration-seconds", 900)) * 1000L;
        endMillis = System.currentTimeMillis() + totalMillis;
        save();

        Bukkit.broadcast(plugin.msg("ritual-started", placeholders()));
        // Exact coordinates are sent 1 second after the first message.
        Bukkit.getScheduler().runTaskLater(plugin,
                () -> Bukkit.broadcast(plugin.msg("ritual-coordinates", placeholders())), 20L);

        beginBar();

        if (plugin.getConfig().getString("ritual.give-sword", "end").equalsIgnoreCase("start")) {
            giveOrQueue(player.getUniqueId(), t);
        }
    }

    private void beginBar() {
        bar = BossBar.bossBar(title(), progress(), barColor(), BossBar.Overlay.PROGRESS);
        Bukkit.getServer().showBossBar(bar);
        if (task != null) task.cancel();
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
    }

    private void tick() {
        if (sword == null) return;
        if (System.currentTimeMillis() >= endMillis) {
            finish();
            return;
        }
        bar.name(title());
        bar.progress(progress());
    }

    private void finish() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        if (bar != null) {
            Bukkit.getServer().hideBossBar(bar);
            bar = null;
        }
        CustomSwords.SwordType t = sword;
        UUID c = crafter;
        sword = null;
        crafter = null;

        if (t != null) {
            Bukkit.broadcast(plugin.msg("ritual-ended", Map.of("sword", nameOf(t))));
            String mode = plugin.getConfig().getString("ritual.give-sword", "drop");
            if (mode.equalsIgnoreCase("drop")) {
                dropAtTable(t, c);
            } else if (mode.equalsIgnoreCase("end") && c != null) {
                giveOrQueue(c, t);
            }
        }
        save();
    }

    void shutdown() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        if (bar != null) {
            Bukkit.getServer().hideBossBar(bar);
            bar = null;
        }
        save();
    }

    void onJoin(Player p) {
        if (bar != null) p.showBossBar(bar);
        List<String> list = pending.remove(p.getUniqueId());
        if (list != null) {
            for (String id : list) {
                CustomSwords.SwordType t = CustomSwords.SwordType.fromString(id);
                if (t != null) deliver(p, t);
            }
            save();
        }
    }

    // ------------------------------------------------------------------ delivery

    /** Drops the finished sword on top of the crafting table for anyone to pick up. */
    private void dropAtTable(CustomSwords.SwordType t, UUID fallbackCrafter) {
        World w = Bukkit.getWorld(world);
        if (w == null) {
            if (fallbackCrafter != null) giveOrQueue(fallbackCrafter, t);
            return;
        }
        Location loc = new Location(w, x + 0.5, y_ + 1.0, z + 0.5);
        loc.getChunk().load();
        Item item = w.dropItem(loc, plugin.createSword(t));
        item.setVelocity(new org.bukkit.util.Vector(0, 0, 0));
        item.setInvulnerable(true);
        item.setUnlimitedLifetime(true);
        item.setGlowing(true);
        Bukkit.broadcast(plugin.msg("ritual-dropped", Map.of(
                "sword", nameOf(t),
                "x", String.valueOf(x),
                "y", String.valueOf(y_),
                "z", String.valueOf(z),
                "world", world,
                "dimension", dimension())));
    }

    private void giveOrQueue(UUID uuid, CustomSwords.SwordType t) {
        Player p = Bukkit.getPlayer(uuid);
        if (p != null) {
            deliver(p, t);
        } else {
            pending.computeIfAbsent(uuid, k -> new ArrayList<>()).add(t.id);
            save();
        }
    }

    private void deliver(Player p, CustomSwords.SwordType t) {
        for (ItemStack extra : p.getInventory().addItem(plugin.createSword(t)).values()) {
            p.getWorld().dropItemNaturally(p.getLocation(), extra);
        }
        p.sendMessage(plugin.msg("sword-ready", Map.of("sword", nameOf(t))));
    }

    // ------------------------------------------------------------------ boss bar helpers

    private String nameOf(CustomSwords.SwordType t) {
        return plugin.getConfig().getString(t.path("display-name"), t.defaultName);
    }

    /** Overworld / The Nether / The End (falls back to the world name for custom dimensions). */
    private String dimension() {
        World w = Bukkit.getWorld(world);
        if (w == null) return world;
        return switch (w.getEnvironment()) {
            case NORMAL -> "Overworld";
            case NETHER -> "The Nether";
            case THE_END -> "The End";
            default -> world;
        };
    }

    private Map<String, String> placeholders() {
        return Map.of(
                "sword", nameOf(sword),
                "x", String.valueOf(x),
                "y", String.valueOf(y_),
                "z", String.valueOf(z),
                "world", world,
                "dimension", dimension());
    }

    private float progress() {
        long rem = Math.max(0L, endMillis - System.currentTimeMillis());
        return Math.max(0f, Math.min(1f, (float) rem / (float) totalMillis));
    }

    private Component title() {
        long rem = Math.max(0L, endMillis - System.currentTimeMillis());
        long secs = (rem + 999) / 1000;
        String s = plugin.getConfig().getString("ritual.bossbar-title", "{sword} - {x}, {y}, {z} - {dimension} - {time}")
                .replace("{sword}", nameOf(sword))
                .replace("{x}", String.valueOf(x))
                .replace("{y}", String.valueOf(y_))
                .replace("{z}", String.valueOf(z))
                .replace("{world}", world)
                .replace("{dimension}", dimension())
                .replace("{time}", String.format(Locale.ROOT, "%d:%02d", secs / 60, secs % 60));
        // Black text is hard to read over the game world, so Void's title is dark gray.
        TextColor color = sword == CustomSwords.SwordType.VOID ? NamedTextColor.DARK_GRAY : sword.color;
        return Component.text(s, color);
    }

    private BossBar.Color barColor() {
        String def = switch (sword) {
            case DASH -> "GREEN";
            case BOLT -> "YELLOW";
            case HEART -> "RED";
            case VOID -> "PURPLE"; // Minecraft has no black boss bar color
        };
        String name = plugin.getConfig().getString("ritual.bossbar-colors." + sword.id, def);
        try {
            return BossBar.Color.valueOf(name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return BossBar.Color.valueOf(def);
        }
    }
}
