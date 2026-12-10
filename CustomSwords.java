package com.customswords;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.block.Block;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.components.UseCooldownComponent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

public class CustomSwords extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {

    enum SwordType {
        DASH("dash", "Dash Sword", NamedTextColor.GREEN),
        BOLT("bolt", "Bolt Sword", NamedTextColor.YELLOW),
        HEART("heart", "Heart Grabber Sword", NamedTextColor.RED),
        VOID("void", "Void Sword", NamedTextColor.BLACK);

        final String id;
        final String defaultName;
        final TextColor color;

        SwordType(String id, String defaultName, TextColor color) {
            this.id = id;
            this.defaultName = defaultName;
            this.color = color;
        }

        String path(String key) {
            return "swords." + id + "." + key;
        }

        static SwordType fromString(String s) {
            if (s == null) return null;
            switch (s.toLowerCase(Locale.ROOT)) {
                case "dash": return DASH;
                case "bolt": return BOLT;
                case "heart": case "heartgrabber": case "heart_grabber": case "heartstealer": return HEART;
                case "void": return VOID;
                default: return null;
            }
        }
    }

    private NamespacedKey typeKey;
    private NamespacedKey lockedKey;
    private RecipeManager recipes;
    private RitualManager rituals;
    /** Players whose Void Sword is charged: uuid -> expiry millis (0 = never expires). */
    private final Map<UUID, Long> voidArmed = new HashMap<>();
    /** Players who cannot crit anyone: victim uuid -> expiry millis. */
    private final Map<UUID, Long> noCrit = new HashMap<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        typeKey = new NamespacedKey(this, "sword_type");
        lockedKey = new NamespacedKey(this, "ritual_locked");

        recipes = new RecipeManager(this);
        recipes.load();
        rituals = new RitualManager(this);
        rituals.load();

        Bukkit.getPluginManager().registerEvents(this, this);
        RecipeGui gui = new RecipeGui(this, recipes);
        Bukkit.getPluginManager().registerEvents(gui, this);
        for (String name : List.of("customswordrecipes", "editcustomswordrecipes")) {
            var c = getCommand(name);
            if (c != null) c.setExecutor(gui);
        }
        var cmd = getCommand("customsword");
        if (cmd != null) {
            cmd.setExecutor(this);
            cmd.setTabCompleter(this);
        }
    }

    @Override
    public void onDisable() {
        if (rituals != null) rituals.shutdown();
    }

    // ------------------------------------------------------------------ helpers

    Component msg(String key, Map<String, String> placeholders) {
        String s = getConfig().getString("messages." + key, key);
        for (Map.Entry<String, String> e : placeholders.entrySet()) {
            s = s.replace("{" + e.getKey() + "}", e.getValue());
        }
        return LegacyComponentSerializer.legacyAmpersand().deserialize(s);
    }

    Component msg(String key) {
        return msg(key, Map.of());
    }

    private double cfg(SwordType t, String key, double def) {
        return getConfig().getDouble(t.path(key), def);
    }

    private boolean roll(double percent) {
        return ThreadLocalRandom.current().nextDouble() * 100.0 < percent;
    }

    private NamespacedKey cooldownKey(SwordType t) {
        return new NamespacedKey(this, t.id + "_sword_cooldown");
    }

    SwordType getType(ItemStack item) {
        if (item == null || item.getType() != Material.NETHERITE_SWORD || !item.hasItemMeta()) return null;
        String id = item.getItemMeta().getPersistentDataContainer().get(typeKey, PersistentDataType.STRING);
        return SwordType.fromString(id);
    }

    public ItemStack createSword(SwordType t) {
        ItemStack item = new ItemStack(Material.NETHERITE_SWORD);
        ItemMeta meta = item.getItemMeta();

        String name = getConfig().getString(t.path("display-name"), t.defaultName);
        meta.displayName(Component.text(name, t.color).decoration(TextDecoration.ITALIC, false));
        meta.setUnbreakable(true);

        List<Component> lore = new ArrayList<>();
        for (String line : getConfig().getStringList(t.path("lore"))) {
            lore.add(LegacyComponentSerializer.legacyAmpersand().deserialize(line)
                    .decoration(TextDecoration.ITALIC, false));
        }
        if (!lore.isEmpty()) meta.lore(lore);

        // Replacing attribute modifiers removes the vanilla defaults, so set both damage and speed.
        double damage = cfg(t, "damage", 8.0);
        double speed = cfg(t, "attack-speed", 1.6);
        meta.addAttributeModifier(Attribute.ATTACK_DAMAGE, new AttributeModifier(
                new NamespacedKey(this, "damage_" + t.id), damage - 1.0,
                AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.MAINHAND));
        meta.addAttributeModifier(Attribute.ATTACK_SPEED, new AttributeModifier(
                new NamespacedKey(this, "speed_" + t.id), speed - 4.0,
                AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.MAINHAND));

        // Own cooldown group so only this sword type shows the hotbar cooldown overlay.
        if (t == SwordType.DASH || t == SwordType.VOID) {
            UseCooldownComponent uc = meta.getUseCooldown();
            uc.setCooldownSeconds(Math.max(0.1f, (float) cfg(t, "cooldown", 30)));
            uc.setCooldownGroup(cooldownKey(t));
            meta.setUseCooldown(uc);
        }

        meta.getPersistentDataContainer().set(typeKey, PersistentDataType.STRING, t.id);
        item.setItemMeta(meta);
        return item;
    }

    private boolean onCooldown(Player p, ItemStack item) {
        if (p.hasCooldown(item)) {
            int secs = (int) Math.ceil(p.getCooldown(item) / 20.0);
            p.sendActionBar(msg("on-cooldown", Map.of("seconds", String.valueOf(secs))));
            return true;
        }
        return false;
    }

    private void startCooldown(Player p, ItemStack item, SwordType t) {
        int ticks = (int) Math.round(cfg(t, "cooldown", 30) * 20);
        if (ticks > 0) p.setCooldown(item, ticks);
    }

    /** Damage that ignores armor (magic damage type), credited to the attacker. */
    private void trueDamage(Player attacker, LivingEntity victim, double amount) {
        if (victim.isDead() || !victim.isValid()) return;
        victim.setNoDamageTicks(0);
        DamageSource source = DamageSource.builder(DamageType.MAGIC)
                .withCausingEntity(attacker)
                .withDirectEntity(attacker)
                .build();
        victim.damage(amount, source);
    }

    // ------------------------------------------------------------------ abilities

    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        Action a = e.getAction();
        if (a != Action.RIGHT_CLICK_AIR && a != Action.RIGHT_CLICK_BLOCK) return;
        Player p = e.getPlayer();
        if (!p.isSneaking()) return;

        ItemStack item = p.getInventory().getItemInMainHand();
        SwordType t = getType(item);
        if (t == null) return;

        if (t == SwordType.DASH) dash(p, item);
        else if (t == SwordType.VOID) armVoid(p, item);
    }

    private void dash(Player p, ItemStack item) {
        if (onCooldown(p, item)) return;

        double distance = cfg(SwordType.DASH, "distance", 20);
        World world = p.getWorld();
        Location start = p.getLocation();
        Vector dir = p.getEyeLocation().getDirection().normalize();
        BoundingBox box = p.getBoundingBox();

        double step = 0.5;
        double travelled = 0;
        while (travelled + step <= distance + 1e-6) {
            BoundingBox moved = box.clone().shift(dir.clone().multiply(travelled + step));
            if (world.hasCollisionsIn(moved)) break;
            travelled += step;
        }

        if (travelled < 1.0) {
            p.sendActionBar(msg("dash-blocked"));
            return;
        }

        Location dest = start.clone().add(dir.clone().multiply(travelled));
        world.spawnParticle(Particle.CLOUD, start.clone().add(0, 1, 0), 20, 0.3, 0.5, 0.3, 0.02);
        p.teleport(dest);
        p.setFallDistance(0);
        p.setVelocity(new Vector(0, 0, 0));
        world.spawnParticle(Particle.CLOUD, dest.clone().add(0, 1, 0), 20, 0.3, 0.5, 0.3, 0.02);
        world.playSound(dest, Sound.ENTITY_ENDER_DRAGON_FLAP, 1f, 1.5f);

        startCooldown(p, item, SwordType.DASH);
    }

    private void armVoid(Player p, ItemStack item) {
        if (voidArmed.containsKey(p.getUniqueId())) {
            Long exp = voidArmed.get(p.getUniqueId());
            if (exp == 0L || System.currentTimeMillis() <= exp) {
                p.sendActionBar(msg("void-already-armed"));
                return;
            }
        }
        if (onCooldown(p, item)) return;

        double timeout = cfg(SwordType.VOID, "armed-timeout", 0);
        long expiry = timeout <= 0 ? 0L : System.currentTimeMillis() + (long) (timeout * 1000);
        voidArmed.put(p.getUniqueId(), expiry);

        p.sendActionBar(msg("void-armed"));
        p.getWorld().spawnParticle(Particle.SMOKE, p.getLocation().add(0, 1, 0), 30, 0.4, 0.6, 0.4, 0.02);
        p.getWorld().playSound(p.getLocation(), Sound.ENTITY_WITHER_SHOOT, 0.6f, 0.6f);

        startCooldown(p, item, SwordType.VOID);
    }

    // ------------------------------------------------------------------ on-hit effects

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent e) {
        if (e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) return;
        if (!(e.getDamager() instanceof Player attacker)) return;

        long now = System.currentTimeMillis();

        // Void debuff: this attacker can't crit anyone.
        Long noCritUntil = noCrit.get(attacker.getUniqueId());
        if (noCritUntil != null) {
            if (now > noCritUntil) {
                noCrit.remove(attacker.getUniqueId());
            } else if (e.isCritical()) {
                double mult = cfg(SwordType.VOID, "crit-multiplier", 1.5);
                if (mult > 0) e.setDamage(e.getDamage() / mult);
            }
        }

        SwordType t = getType(attacker.getInventory().getItemInMainHand());
        if (t == null) return;
        if (!(e.getEntity() instanceof LivingEntity victim)) return;

        switch (t) {
            case BOLT -> {
                if (!roll(cfg(t, "chance", 15))) return;
                double dmg = cfg(t, "bolt-damage", 3.0);
                victim.getWorld().strikeLightningEffect(victim.getLocation());
                Bukkit.getScheduler().runTask(this, () -> trueDamage(attacker, victim, dmg));
            }
            case HEART -> {
                if (!roll(cfg(t, "chance", 15))) return;
                double amount = cfg(t, "steal-amount", 2.0);
                Bukkit.getScheduler().runTask(this, () -> {
                    trueDamage(attacker, victim, amount);
                    AttributeInstance max = attacker.getAttribute(Attribute.MAX_HEALTH);
                    double maxHp = max != null ? max.getValue() : 20.0;
                    attacker.setHealth(Math.min(maxHp, attacker.getHealth() + amount));
                    attacker.getWorld().spawnParticle(Particle.HEART, attacker.getLocation().add(0, 2, 0), 6, 0.4, 0.3, 0.4);
                    victim.getWorld().spawnParticle(Particle.DAMAGE_INDICATOR, victim.getLocation().add(0, 1, 0), 6, 0.3, 0.3, 0.3);
                });
            }
            case VOID -> {
                Long exp = voidArmed.get(attacker.getUniqueId());
                if (exp == null) return;
                voidArmed.remove(attacker.getUniqueId());
                if (exp != 0L && now > exp) return; // charge expired

                int level = (int) cfg(t, "slowness-level", 2);
                victim.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS,
                        (int) (cfg(t, "slowness-duration", 5) * 20), Math.max(0, level - 1)));
                victim.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS,
                        (int) (cfg(t, "blindness-duration", 5) * 20), 0));
                long until = now + (long) (cfg(t, "no-crit-duration", 5) * 1000);
                noCrit.put(victim.getUniqueId(), until);
                victim.getWorld().spawnParticle(Particle.SMOKE, victim.getLocation().add(0, 1, 0), 30, 0.4, 0.6, 0.4, 0.02);
                victim.getWorld().playSound(victim.getLocation(), Sound.ENTITY_WITHER_HURT, 0.7f, 0.5f);
            }
            default -> { }
        }
    }

    // ------------------------------------------------------------------ crafting + rituals

    private ItemStack lockedItem() {
        ItemStack it = new ItemStack(Material.BARRIER);
        ItemMeta m = it.getItemMeta();
        m.displayName(msg("ritual-locked").decoration(TextDecoration.ITALIC, false));
        m.getPersistentDataContainer().set(lockedKey, PersistentDataType.BYTE, (byte) 1);
        it.setItemMeta(m);
        return it;
    }

    private boolean isLocked(ItemStack it) {
        return it != null && it.getType() == Material.BARRIER && it.hasItemMeta()
                && it.getItemMeta().getPersistentDataContainer().has(lockedKey, PersistentDataType.BYTE);
    }

    @EventHandler
    public void onPrepareCraft(PrepareItemCraftEvent e) {
        CraftingInventory ci = e.getInventory();
        if (ci.getHolder() instanceof RecipeGui.Holder) return;
        ItemStack[] matrix = ci.getMatrix();
        if (matrix.length != 9) return; // needs a real crafting table
        SwordType t = recipes.match(matrix);
        if (t == null) return;
        ci.setResult(rituals.isActive() ? lockedItem() : createSword(t));
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onCraftClick(InventoryClickEvent e) {
        if (!(e.getInventory() instanceof CraftingInventory ci)) return;
        if (ci.getHolder() instanceof RecipeGui.Holder) return;
        if (e.getClickedInventory() != ci || e.getSlotType() != InventoryType.SlotType.RESULT) return;

        ItemStack cur = e.getCurrentItem();
        if (cur == null) return;
        if (isLocked(cur)) {
            e.setCancelled(true);
            return;
        }
        SwordType t = getType(cur);
        if (t == null) return;

        // This is one of our sword results: never hand it out directly, start a ritual instead.
        e.setCancelled(true);
        Player p = (Player) e.getWhoClicked();
        ItemStack[] matrix = ci.getMatrix();
        if (recipes.match(matrix) != t) {
            ci.setResult(null);
            return;
        }
        if (rituals.isActive()) {
            p.sendActionBar(msg("ritual-locked"));
            return;
        }

        // Consume one of each ingredient.
        for (int i = 0; i < matrix.length; i++) {
            ItemStack it = matrix[i];
            if (it == null) continue;
            if (it.getAmount() <= 1) matrix[i] = null;
            else it.setAmount(it.getAmount() - 1);
        }
        ci.setMatrix(matrix);
        ci.setResult(null);

        Location loc = ci.getLocation();
        if (loc == null) {
            Block target = p.getTargetBlockExact(8);
            loc = (target != null && target.getType() == Material.CRAFTING_TABLE) ? target.getLocation() : p.getLocation();
        }
        rituals.start(p, t, loc);
        Bukkit.getScheduler().runTask(this, p::updateInventory);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        rituals.onJoin(e.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        voidArmed.remove(e.getPlayer().getUniqueId());
        noCrit.remove(e.getPlayer().getUniqueId());
    }

    // ------------------------------------------------------------------ commands

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("customswords.admin")) {
            sender.sendMessage(msg("no-permission"));
            return true;
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("reload")) {
            reloadConfig();
            recipes.load();
            sender.sendMessage(msg("reloaded"));
            return true;
        }
        if (args.length < 3 || !args[0].equalsIgnoreCase("give")) {
            sender.sendMessage(msg("usage"));
            return true;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            sender.sendMessage(msg("player-not-found"));
            return true;
        }
        SwordType t = SwordType.fromString(args[2]);
        if (t == null) {
            sender.sendMessage(msg("unknown-sword"));
            return true;
        }

        ItemStack sword = createSword(t);
        Map<Integer, ItemStack> leftover = target.getInventory().addItem(sword);
        for (ItemStack extra : leftover.values()) {
            target.getWorld().dropItemNaturally(target.getLocation(), extra);
        }

        String swordName = getConfig().getString(t.path("display-name"), t.defaultName);
        sender.sendMessage(msg("given", Map.of("sword", swordName, "player", target.getName())));
        if (sender != target) {
            target.sendMessage(msg("received", Map.of("sword", swordName)));
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (!sender.hasPermission("customswords.admin")) return out;
        if (args.length == 1) {
            for (String s : List.of("give", "reload")) if (s.startsWith(args[0].toLowerCase())) out.add(s);
        } else if (args.length == 2 && args[0].equalsIgnoreCase("give")) {
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.getName().toLowerCase().startsWith(args[1].toLowerCase())) out.add(p.getName());
            }
        } else if (args.length == 3 && args[0].equalsIgnoreCase("give")) {
            for (String s : List.of("dash", "bolt", "heart", "void")) if (s.startsWith(args[2].toLowerCase())) out.add(s);
        }
        return out;
    }
}
