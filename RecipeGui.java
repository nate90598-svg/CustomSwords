package com.customswords;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * /customswordrecipes      - view recipes (menu -> crafting-table view)
 * /editcustomswordrecipes  - edit recipes (menu -> crafting-table editor, saved when closed)
 *
 * The editor is "ghost" based: items you click into the grid are copied, never taken from your
 * inventory, so nothing can be duplicated or lost.
 */
class RecipeGui implements Listener, CommandExecutor {

    enum Kind { VIEW_MENU, VIEW_RECIPE, EDIT_MENU, EDIT_RECIPE }

    static class Holder implements InventoryHolder {
        final Kind kind;
        final CustomSwords.SwordType sword;
        Inventory inv;

        Holder(Kind kind, CustomSwords.SwordType sword) {
            this.kind = kind;
            this.sword = sword;
        }

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    private static final int[] MENU_SLOTS = {1, 3, 5, 7};

    private final CustomSwords plugin;
    private final RecipeManager recipes;

    RecipeGui(CustomSwords plugin, RecipeManager recipes) {
        this.plugin = plugin;
        this.recipes = recipes;
    }

    // ------------------------------------------------------------------ commands

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Players only.");
            return true;
        }
        boolean edit = command.getName().equalsIgnoreCase("editcustomswordrecipes");
        if (edit && !p.hasPermission("customswords.admin")) {
            p.sendMessage(plugin.msg("no-permission"));
            return true;
        }
        openMenu(p, edit);
        return true;
    }

    // ------------------------------------------------------------------ opening GUIs

    private void openMenu(Player p, boolean edit) {
        Holder h = new Holder(edit ? Kind.EDIT_MENU : Kind.VIEW_MENU, null);
        Inventory inv = Bukkit.createInventory(h, 9,
                Component.text(edit ? "Edit Sword Recipes" : "Sword Recipes"));
        h.inv = inv;

        ItemStack filler = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta fm = filler.getItemMeta();
        fm.displayName(Component.text(" "));
        filler.setItemMeta(fm);
        for (int i = 0; i < 9; i++) inv.setItem(i, filler);

        CustomSwords.SwordType[] types = CustomSwords.SwordType.values();
        for (int i = 0; i < types.length; i++) {
            inv.setItem(MENU_SLOTS[i], menuIcon(types[i], edit));
        }
        p.openInventory(inv);
    }

    private ItemStack menuIcon(CustomSwords.SwordType t, boolean edit) {
        ItemStack it = plugin.createSword(t);
        ItemMeta m = it.getItemMeta();
        List<Component> lore = m.lore() != null ? new ArrayList<>(m.lore()) : new ArrayList<>();
        lore.add(Component.empty());
        lore.add(Component.text(edit ? "Click to edit recipe" : "Click to view recipe", NamedTextColor.GRAY)
                .decoration(TextDecoration.ITALIC, false));
        m.lore(lore);
        it.setItemMeta(m);
        return it;
    }

    private void openRecipe(Player p, CustomSwords.SwordType t, boolean edit) {
        Holder h = new Holder(edit ? Kind.EDIT_RECIPE : Kind.VIEW_RECIPE, t);
        String name = plugin.getConfig().getString(t.path("display-name"), t.defaultName);
        Inventory inv = Bukkit.createInventory(h, InventoryType.WORKBENCH,
                Component.text(edit ? "Editing: " + name + " (close to save)" : "Recipe: " + name));
        h.inv = inv;

        String[] r = recipes.get(t);
        for (int i = 0; i < 9; i++) {
            inv.setItem(i + 1, recipes.icon(r[i])); // slot 0 is the result, 1-9 the grid
        }
        inv.setItem(0, plugin.createSword(t));
        p.openInventory(inv);
        if (edit) p.sendMessage(plugin.msg("edit-hint"));
    }

    private CustomSwords.SwordType typeForSlot(int slot) {
        CustomSwords.SwordType[] types = CustomSwords.SwordType.values();
        for (int i = 0; i < MENU_SLOTS.length; i++) {
            if (MENU_SLOTS[i] == slot) return types[i];
        }
        return null;
    }

    // ------------------------------------------------------------------ events

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        Inventory top = e.getView().getTopInventory();
        if (!(top.getHolder() instanceof Holder h)) return;
        Player p = (Player) e.getWhoClicked();

        switch (h.kind) {
            case VIEW_MENU, EDIT_MENU -> {
                e.setCancelled(true);
                if (e.getClickedInventory() != top) return;
                CustomSwords.SwordType t = typeForSlot(e.getRawSlot());
                if (t == null) return;
                boolean edit = h.kind == Kind.EDIT_MENU;
                Bukkit.getScheduler().runTask(plugin, () -> openRecipe(p, t, edit));
            }
            case VIEW_RECIPE -> e.setCancelled(true);
            case EDIT_RECIPE -> {
                if (e.getRawSlot() < top.getSize()) {
                    e.setCancelled(true);
                    int slot = e.getRawSlot();
                    if (slot < 1 || slot > 9) return; // result slot is read-only
                    ItemStack src = e.getClick() == ClickType.NUMBER_KEY
                            ? p.getInventory().getItem(e.getHotbarButton())
                            : e.getCursor();
                    if (src == null || src.getType().isAir()) {
                        top.setItem(slot, null);
                    } else {
                        ItemStack copy = src.clone();
                        copy.setAmount(1);
                        top.setItem(slot, copy);
                    }
                } else if (e.isShiftClick() || e.getAction() == InventoryAction.COLLECT_TO_CURSOR) {
                    e.setCancelled(true); // never push into / pull from the ghost grid
                }
            }
            default -> { }
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        Inventory top = e.getView().getTopInventory();
        if (!(top.getHolder() instanceof Holder)) return;
        for (int slot : e.getRawSlots()) {
            if (slot < top.getSize()) {
                e.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent e) {
        if (!(e.getInventory().getHolder() instanceof Holder h) || h.kind != Kind.EDIT_RECIPE) return;
        Player p = (Player) e.getPlayer();
        String swordName = plugin.getConfig().getString(h.sword.path("display-name"), h.sword.defaultName);

        String[] arr = new String[9];
        boolean any = false;
        for (int i = 0; i < 9; i++) {
            arr[i] = RecipeManager.key(e.getInventory().getItem(i + 1));
            if (arr[i] != null) any = true;
        }
        if (!any) {
            p.sendMessage(plugin.msg("recipe-empty"));
            return;
        }
        CustomSwords.SwordType clash = recipes.conflict(h.sword, arr);
        if (clash != null) {
            String other = plugin.getConfig().getString(clash.path("display-name"), clash.defaultName);
            p.sendMessage(plugin.msg("recipe-conflict", Map.of("other", other)));
            return;
        }
        recipes.set(h.sword, arr);
        p.sendMessage(plugin.msg("recipe-saved", Map.of("sword", swordName)));
    }
}
