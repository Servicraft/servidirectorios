package org.servicraft.servidirectorios.gui;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Actions belong to this inventory only, never to a title, item label or retained player ID. */
final class Menu implements InventoryHolder {
    private final Inventory inventory;
    private final Map<Integer, BiConsumer<Player, Material>> actions = new HashMap<>();
    final boolean admin;
    boolean allowCursor;

    Menu(int size, String title, boolean admin) {
        this.admin = admin;
        inventory = Bukkit.createInventory(this, size, title);
        ItemStack glass = item(Material.BLACK_STAINED_GLASS_PANE, " ", List.of());
        for (int i = 0; i < size; i++) inventory.setItem(i, glass);
    }

    @Override public Inventory getInventory() { return inventory; }

    void show(Player player) { player.openInventory(inventory); }

    void click(Player player, int cell, Material cursor) {
        var action = actions.get(cell);
        if (action != null) action.accept(player, cursor);
    }

    void icon(int cell, ItemStack item, BiConsumer<Player, Material> action) {
        allowCursor = true;
        inventory.setItem(cell, item);
        actions.put(cell, action);
    }

    void button(int cell, ItemStack item, Consumer<Player> action) {
        inventory.setItem(cell, item);
        if (action != null) actions.put(cell, (player, cursor) -> action.accept(player));
    }

    static ItemStack item(Material material, String name, List<String> lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(name);
            if (!lore.isEmpty()) meta.setLore(lore);
            item.setItemMeta(meta);
        }
        return item;
    }
}
