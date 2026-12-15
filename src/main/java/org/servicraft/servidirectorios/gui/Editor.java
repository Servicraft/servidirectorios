package org.servicraft.servidirectorios.gui;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.servicraft.servidirectorios.economy.Order;
import org.servicraft.servidirectorios.model.Slot;
import org.servicraft.servidirectorios.model.Slot.Position;
import org.servicraft.servidirectorios.util.Message;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.servicraft.servidirectorios.gui.Menu.item;

final class Editor implements Listener {
    private record Rename(Slot slot, boolean admin, String name) {}
    private final Map<UUID, Rename> renaming = new ConcurrentHashMap<>();
    private static final Pattern HEX = Pattern.compile("#[a-fA-F0-9]{6}");
    private final DirectoryMenus menus;

    Editor(DirectoryMenus menus) { this.menus = menus; }

    private boolean authorized(Player player, Slot slot, boolean admin) {
        return admin ? DirectoryMenus.canAdmin(player) : slot.ownedBy(player.getName());
    }

    void open(Player player, Slot slot, boolean admin) {
        if (!authorized(player, slot, admin)) return;
        Menu menu = new Menu(27, Message.EDIT_MENU_TITLE.get(), admin);
        menu.icon(10, item(DirectoryMenus.icon(slot), Message.EDIT_ICON.get(), List.of()), (p, material) -> {
            if (material.isItem() && !material.isAir()) save(p, slot, admin, null, null, material.name(), null);
        });
        menu.button(11, item(Material.OAK_SIGN, Message.EDIT_NAME_DESCRIPTION.get(), List.of()), p -> {
            renaming.put(p.getUniqueId(), new Rename(slot, admin, null));
            p.closeInventory();
            p.sendMessage(Message.ENTER_TITLE.get());
        });
        Position pos = slot.position();
        String coords = (int) Math.floor(pos.x()) + "," + (int) Math.floor(pos.y()) + "," + (int) Math.floor(pos.z());
        menu.button(13, item(Material.COMPASS, Message.EDIT_PLACE.get(), List.of(ChatColor.GRAY + coords)),
                p -> save(p, slot, admin, null, null, null, DirectoryMenus.position(p)));
        menu.button(14, item(Material.STICK, Message.GO_TO_PLACE.get(), List.of()), p -> menus.teleport(p, slot, false));
        if (slot.tariff() != null && slot.ownedBy(player.getName())) {
            String days = String.valueOf(slot.remainingDays(System.currentTimeMillis()));
            menu.button(16, item(Material.EXPERIENCE_BOTTLE, Message.BUY_MORE_DAYS.get(),
                    List.of(Message.REMAINING_DAYS.get().replace("{days}", days))),
                    p -> menus.shop.weeks(p, slot.index(), slot.tariff(), slot));
        }
        if (admin && slot.tariff() != null) {
            menu.button(22, item(Material.BARRIER, Message.ADMIN_DELETE_REFUND.get(), List.of()),
                    p -> menus.shop.submit(p, Order.refund(slot, System.currentTimeMillis())));
        }
        menu.button(26, item(Material.BLACK_GLAZED_TERRACOTTA, Message.BACK_TO_PROMOTED.get(), List.of()),
                p -> menus.promoted(p, 1));
        menu.show(player);
    }

    private void save(Player player, Slot slot, boolean admin, String name, String description, String icon, Position position) {
        if (!authorized(player, slot, admin)) return;
        menus.load(player, () -> {
            if (!menus.database.edit(slot, name, description, icon, position)) return null;
            return menus.database.activeSlots(slot.owner()).get(slot.index());
        }, refreshed -> {
            if (refreshed == null || refreshed.id() != slot.id()) {
                player.sendMessage(Message.SLOT_CHANGED.get());
                player.closeInventory();
                return;
            }
            player.sendMessage(Message.UPDATED.get());
            open(player, refreshed, admin);
        });
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) { renaming.remove(event.getPlayer().getUniqueId()); }

    @EventHandler
    public void chat(AsyncPlayerChatEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        if (!renaming.containsKey(id)) return;
        event.setCancelled(true);
        String text = event.getMessage();
        Bukkit.getScheduler().runTask(menus.plugin, () -> {
            Player player = Bukkit.getPlayer(id);
            Rename edit = renaming.remove(id);
            if (player == null || edit == null || !authorized(player, edit.slot(), edit.admin())) return;
            if (text.equalsIgnoreCase("cancelar") || text.equalsIgnoreCase("cancel")) {
                player.sendMessage(Message.EDIT_CANCELLED.get());
                return;
            }
            String formatted = HEX.matcher(ChatColor.translateAlternateColorCodes('&', text))
                    .replaceAll(match -> net.md_5.bungee.api.ChatColor.of(match.group()).toString());
            if (edit.name() == null) {
                if (formatted.length() > 32) {
                    player.sendMessage(Message.TEXT_TOO_LONG.get());
                    return;
                }
                renaming.put(id, new Rename(edit.slot(), edit.admin(), formatted));
                player.sendMessage(Message.ENTER_LORE.get());
            } else {
                String description = Pattern.compile("\\|").splitAsStream(formatted).limit(5).collect(Collectors.joining("\n"));
                if (description.length() > 100) {
                    player.sendMessage(Message.TEXT_TOO_LONG.get());
                    return;
                }
                save(player, edit.slot(), edit.admin(), edit.name(), description, null, null);
            }
        });
    }
}
