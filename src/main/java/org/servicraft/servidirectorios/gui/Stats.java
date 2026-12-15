package org.servicraft.servidirectorios.gui;

import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.servicraft.servidirectorios.model.Slot;
import org.servicraft.servidirectorios.util.Message;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.WeekFields;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.servicraft.servidirectorios.gui.Menu.item;

final class Stats {
    private final DirectoryMenus menus;

    Stats(DirectoryMenus menus) { this.menus = menus; }

    void open(Player player, Slot slot, Integer year, Integer month, boolean since) {
        if (!slot.ownedBy(player.getName())) return;
        Map<Integer, long[]> periods = periods(year, month);
        long start = since ? slot.purchased() : 0;
        menus.load(player, () -> menus.database.counts(slot.index(), start, periods), counts -> {
            String title = year == null ? Message.STATS_YEARS_TITLE.get()
                    : month == null ? Message.STATS_MONTHS_TITLE.get().replace("{year}", year.toString())
                    : Message.STATS_WEEKS_TITLE.get().replace("{month}", month.toString()).replace("{year}", year.toString());
            int size = DirectoryMenus.size(periods.size() + 2);
            Menu menu = new Menu(size, title, false);
            int cell = 0;
            for (int key : periods.keySet()) {
                String label = year != null && month == null ? Message.valueOf("MONTH_" + key).get() : String.valueOf(key);
                String count = Message.CLICKS_COUNT.get().replace("{count}", String.valueOf(counts.getOrDefault(key, 0L)));
                menu.button(cell++, item(Material.CHEST, ChatColor.WHITE + label, List.of(count)), p -> {
                    if (year == null) open(p, slot, key, null, since);
                    else if (month == null) open(p, slot, year, key, since);
                });
            }
            Material toggle = since ? Material.RED_STAINED_GLASS_PANE : Material.LIME_STAINED_GLASS_PANE;
            String label = (since ? Message.TOGGLE_SINCE_PURCHASE : Message.TOGGLE_ALL_TIME).get();
            menu.button(size - 2, item(toggle, label, List.of()), p -> open(p, slot, year, month, !since));
            menu.button(size - 1, item(Material.BLACK_GLAZED_TERRACOTTA, Message.STATS_BACK.get(), List.of()), p -> {
                if (year == null) menus.owned(p, true);
                else open(p, slot, month == null ? null : year, null, since);
            });
            menu.show(player);
        });
    }

    private static Map<Integer, long[]> periods(Integer year, Integer month) {
        Map<Integer, long[]> ranges = new LinkedHashMap<>();
        if (year == null) {
            for (int y = 2025; y <= LocalDate.now().getYear(); y++) {
                LocalDate start = LocalDate.of(y, 1, 1);
                ranges.put(y, range(start, start.plusYears(1)));
            }
        } else if (month == null) {
            for (int m = year == 2025 ? 6 : 1; m <= 12; m++) {
                LocalDate start = LocalDate.of(year, m, 1);
                ranges.put(m, range(start, start.plusMonths(1)));
            }
        } else {
            LocalDate first = LocalDate.of(year, month, 1);
            LocalDate end = first.plusMonths(1);
            for (LocalDate start = first; start.isBefore(end); ) {
                LocalDate next = start.plusDays(8 - start.getDayOfWeek().getValue());
                ranges.put(start.get(WeekFields.ISO.weekOfMonth()), range(start, next.isAfter(end) ? end : next));
                start = next;
            }
        }
        return ranges;
    }

    private static long[] range(LocalDate start, LocalDate end) {
        ZoneId zone = ZoneId.systemDefault();
        return new long[] { start.atStartOfDay(zone).toInstant().toEpochMilli(), end.atStartOfDay(zone).toInstant().toEpochMilli() };
    }
}
