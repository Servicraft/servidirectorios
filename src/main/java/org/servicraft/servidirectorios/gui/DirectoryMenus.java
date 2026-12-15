package org.servicraft.servidirectorios.gui;

import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.servicraft.servidirectorios.Workers;
import org.servicraft.servidirectorios.database.DatabaseManager;
import org.servicraft.servidirectorios.economy.Checkout;
import org.servicraft.servidirectorios.model.Catalog;
import org.servicraft.servidirectorios.model.Slot;
import org.servicraft.servidirectorios.model.Slot.Position;
import org.servicraft.servidirectorios.util.Message;

import java.util.*;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

import static org.servicraft.servidirectorios.gui.Menu.item;

public final class DirectoryMenus implements Listener {
    final JavaPlugin plugin;
    final DatabaseManager database;
    final Workers workers;
    final Catalog catalog;
    final Shop shop;
    final Editor editor;
    private final Stats stats;
    private final Map<UUID, Object> requests = new HashMap<>();

    public DirectoryMenus(JavaPlugin plugin, DatabaseManager database, Workers workers, Catalog catalog, Checkout checkout) {
        this.plugin = plugin;
        this.database = database;
        this.workers = workers;
        this.catalog = catalog;
        shop = new Shop(this, checkout);
        editor = new Editor(this);
        stats = new Stats(this);
        Bukkit.getPluginManager().registerEvents(editor, plugin);
    }

    @EventHandler
    public void click(InventoryClickEvent event) {
        var top = event.getView().getTopInventory();
        if (!(top.getHolder() instanceof Menu menu) || !(event.getWhoClicked() instanceof Player player)) return;
        int cell = event.getRawSlot();
        if (cell >= top.getSize() && menu.allowCursor && !event.isShiftClick()
                && event.getAction() != org.bukkit.event.inventory.InventoryAction.COLLECT_TO_CURSOR) return;
        event.setCancelled(true);
        if (cell < 0 || cell >= top.getSize()) return;
        ItemStack cursor = event.getCursor();
        Material material = cursor == null ? Material.AIR : cursor.getType();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!player.isOnline() || player.getOpenInventory().getTopInventory().getHolder() != menu) return;
            if (menu.admin && !canAdmin(player)) {
                player.closeInventory();
                return;
            }
            menu.click(player, cell, material);
        });
    }

    @EventHandler
    public void drag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Menu) event.setCancelled(true);
    }

    @EventHandler
    public void close(InventoryCloseEvent event) { requests.remove(event.getPlayer().getUniqueId()); }

    @EventHandler
    public void quit(PlayerQuitEvent event) { requests.remove(event.getPlayer().getUniqueId()); }

    public static void closeAll() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getOpenInventory().getTopInventory().getHolder() instanceof Menu) player.closeInventory();
        }
    }

    static boolean canAdmin(Player player) { return player.hasPermission("servidirectorios.admin"); }

    <T> void load(Player player, Callable<T> query, Consumer<T> render) {
        UUID id = player.getUniqueId();
        Object token = new Object();
        requests.put(id, token);
        workers.query(query, result -> {
            if (requests.remove(id, token) && player.isOnline()) render.accept(result);
        }, () -> {
            if (requests.remove(id, token) && player.isOnline()) player.sendMessage(Message.DATABASE_ERROR.get());
        });
    }

    public void directory(Player player, int page, boolean admin) {
        load(player, () -> database.activeSlots(null), slots -> {
            if (admin && !canAdmin(player)) return;
            Menu menu = new Menu(27, Message.DIRECTORIES_TITLE.get(), admin);
            for (int cell = 0; cell < 26; cell++) {
                Slot slot = slots.get(catalog.index(page, cell));
                if (slot == null) continue;
                menu.button(cell, item(icon(slot), ChatColor.GREEN + slot.name(), lore(slot)), p -> {
                    if (admin) editor.open(p, slot, true);
                    else teleport(p, slot, true);
                });
            }
            navigation(menu, page, p -> directory(p, page == 1 ? 2 : 1, admin));
            menu.show(player);
        });
    }

    public void promoted(Player player, int page) {
        load(player, () -> database.activeSlots(null), slots -> shop.open(player, page, slots));
    }

    static void navigation(Menu menu, int page, Consumer<Player> action) {
        Message label = page == 1 ? Message.NEXT_PAGE : Message.PREVIOUS_PAGE;
        menu.button(26, item(Material.MAGENTA_GLAZED_TERRACOTTA, label.get(), List.of()), action);
    }

    public void owned(Player player, boolean statistics) {
        String name = player.getName();
        load(player, () -> database.activeSlots(name), slots -> {
            Message title = statistics ? Message.STATS_TITLE : Message.EDIT_DIRECTORIES_TITLE;
            Menu menu = new Menu(size(slots.size()), title.get(), false);
            int cell = 0;
            for (Slot slot : slots.values()) {
                List<String> lines = statistics ? List.of(Message.CLICK_TO_VIEW.get()) : lore(slot);
                menu.button(cell++, item(icon(slot), slot.name(), lines), p -> {
                    if (statistics) stats.open(p, slot, null, null, false);
                    else editor.open(p, slot, false);
                });
            }
            menu.show(player);
        });
    }

    static int size(int count) { return Math.max(9, (count + 8) / 9 * 9); }

    static Material icon(Slot slot) {
        Material material = slot.icon() == null ? null : Material.matchMaterial(slot.icon());
        return material == null || !material.isItem() || material.isAir() ? Material.CHEST : material;
    }

    private static List<String> lore(Slot slot) {
        return slot.description().lines().map(line -> ChatColor.GRAY + line).toList();
    }

    static Position position(Player player) {
        Location loc = player.getLocation();
        return new Position(loc.getWorld().getName(), loc.getX(), loc.getY(), loc.getZ(), loc.getYaw(), loc.getPitch());
    }

    void teleport(Player player, Slot slot, boolean record) {
        Position pos = slot.position();
        World world = Bukkit.getWorld(pos.world());
        long now = System.currentTimeMillis();
        if (world == null || slot.expires() <= now
                || !player.teleport(new Location(world, pos.x(), pos.y(), pos.z(), pos.yaw(), pos.pitch()))) {
            player.sendMessage(Message.LOCATION_UNAVAILABLE.get());
            return;
        }
        if (record) {
            player.closeInventory();
            player.sendMessage(Message.TELEPORTED_TO.get().replace("{name}", slot.name()));
            workers.background(() -> { database.recordClick(slot.index(), now); return null; });
        }
    }
}
