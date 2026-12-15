package org.servicraft.servidirectorios.gui;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.servicraft.servidirectorios.economy.Checkout;
import org.servicraft.servidirectorios.economy.Order;
import org.servicraft.servidirectorios.model.Slot;
import org.servicraft.servidirectorios.model.Slot.Tariff;
import org.servicraft.servidirectorios.util.Message;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static org.servicraft.servidirectorios.gui.Menu.item;

final class Shop {
    private final DirectoryMenus menus;
    private final Checkout checkout;

    Shop(DirectoryMenus menus, Checkout checkout) {
        this.menus = menus;
        this.checkout = checkout;
    }

    void open(Player player, int page, Map<Integer, Slot> slots) {
        Menu menu = new Menu(27, Message.PROMOTED_SLOTS_TITLE.get().replace("{page}", String.valueOf(page)), false);
        long now = System.currentTimeMillis();
        for (int cell = 0; cell < 26; cell++) {
            int index = menus.catalog.index(page, cell);
            Slot slot = slots.get(index);
            Tariff tariff = slot == null ? menus.catalog.tariff(index) : slot.tariff();
            if (tariff == null) continue;
            boolean mine = slot != null && slot.ownedBy(player.getName());
            Material material = slot == null ? Material.LIME_STAINED_GLASS_PANE
                    : mine ? Material.ORANGE_STAINED_GLASS_PANE : Material.RED_STAINED_GLASS_PANE;
            ChatColor color = slot == null ? ChatColor.GREEN : mine ? ChatColor.GOLD : ChatColor.RED;
            String title = color + Message.SLOT_NAME.get().replace("{number}", String.valueOf(index + 1));
            List<String> lines = new ArrayList<>();
            if (slot == null) {
                lines.add(ChatColor.GRAY + Message.SLOT_CLICK_TO_BUY_1.get());
                lines.add(ChatColor.GRAY + Message.SLOT_CLICK_TO_BUY_2.get());
            } else {
                lines.add(ChatColor.GRAY + Message.SLOT_CONTRACT_EXPIRES.get());
                lines.add(ChatColor.GRAY + Message.SLOT_REMAINING_DAYS.get().replace("{days}", String.valueOf(slot.remainingDays(now))));
                if (mine) lines.add(Message.CLICK_TO_EDIT.get());
            }
            lines.add(" ");
            lines.add(ChatColor.GRAY + Message.WEEKLY_PRICE.get());
            lines.add(money(tariff, tariff.weekly()));
            menu.button(cell, item(material, title, lines), p -> {
                if (mine) menus.editor.open(p, slot, false);
                else if (slot == null) weeks(p, index, tariff, null);
            });
        }
        DirectoryMenus.navigation(menu, page, p -> {
            int next = page == 1 ? 2 : 1;
            Message message = page == 1 ? Message.CHANGING_PAGE : Message.RETURNING_PAGE;
            p.sendMessage(message.get().replace("{page}", String.valueOf(next)));
            menus.promoted(p, next);
        });
        menu.show(player);
    }

    static String money(Tariff tariff, BigDecimal amount) {
        NumberFormat format = NumberFormat.getInstance(Locale.GERMAN);
        if (tariff.credits()) format.setMinimumFractionDigits(2);
        return (tariff.credits() ? Message.CREDIT_AMOUNT : Message.MONEY_AMOUNT).get()
                .replace("{amount}", format.format(amount));
    }

    void weeks(Player player, int index, Tariff tariff, Slot renewal) {
        Menu menu = new Menu(27, Message.BUY_SLOT_TITLE.get(), false);
        class Selection {
            int weeks = 1;
            void render() {
                List<String> summary = List.of(ChatColor.GRAY + Message.ORDER_SUMMARY.get(), " ",
                        ChatColor.GRAY + Message.WEEKS_LINE.get().replace("{weeks}", String.valueOf(weeks)),
                        money(tariff, tariff.price(weeks)));
                menu.button(13, item(Material.EXPERIENCE_BOTTLE, ChatColor.GREEN + Message.PAY.get(), summary), p -> {
                    Order order = renewal == null
                            ? Order.purchase(index, p.getName(), tariff, weeks, DirectoryMenus.position(p),
                                    Message.DEFAULT_DESCRIPTION.get().replace("{name}", p.getName()))
                            : Order.renew(renewal, p.getName(), weeks);
                    submit(p, order);
                });
            }
        }
        Selection selection = new Selection();
        menu.button(11, item(Material.IRON_NUGGET, ChatColor.RED + Message.DECREASE_WEEK.get(), List.of()), p -> {
            if (selection.weeks > 1) {
                selection.weeks--;
                selection.render();
            }
        });
        menu.button(15, item(Material.GOLD_NUGGET, ChatColor.GREEN + Message.INCREASE_WEEK.get(), List.of()), p -> {
            selection.weeks++;
            selection.render();
        });
        selection.render();
        menu.show(player);
    }

    void submit(Player player, Order order) {
        if (order.refund() && !DirectoryMenus.canAdmin(player)) return;
        player.closeInventory();
        if (order.tariff().credits() && !Bukkit.getPluginManager().isPluginEnabled("LeaderOS")) {
            player.sendMessage(Message.ECONOMY_NOT_AVAILABLE.get());
            return;
        }
        if (!order.refund() && order.tariff().credits()) player.sendMessage(Message.PROCESSING_CREDITS.get());
        UUID actor = player.getUniqueId();
        menus.workers.payment(() -> checkout.execute(order), result -> {
            Player sender = Bukkit.getPlayer(actor);
            if (result == Checkout.Result.SUCCESS && order.refund()) {
                String amount = money(order.tariff(), order.amount());
                Player owner = Bukkit.getPlayerExact(order.owner());
                if (owner != null) owner.sendMessage(Message.DIRECTORY_REMOVED_OWNER.get().replace("{amount}", amount));
                if (sender != null) sender.sendMessage(Message.DIRECTORY_REMOVED.get().replace("{amount}", amount));
                return;
            }
            if (sender == null) return;
            Message message = switch (result) {
                case SUCCESS -> Message.BUY_SUCCESS;
                case STALE -> Message.SLOT_CHANGED;
                case REVIEW -> Message.PAYMENT_REVIEW;
                case FAILED -> Message.PAYMENT_RETURNED;
                case DECLINED -> order.refund() ? Message.REFUND_FAILED
                        : order.tariff().credits() ? Message.NOT_ENOUGH_CREDITS : Message.TRANSACTION_FAILED;
            };
            sender.sendMessage(message.get());
        }, () -> {
            Player sender = Bukkit.getPlayer(actor);
            if (sender != null) sender.sendMessage(Message.DATABASE_ERROR.get());
        });
    }
}
