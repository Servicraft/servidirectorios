package org.servicraft.servidirectorios.model;

import org.bukkit.configuration.file.FileConfiguration;
import org.servicraft.servidirectorios.model.Slot.Tariff;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

public final class Catalog {
    private final Map<Integer, Tariff> tariffs = new HashMap<>();
    private final int creditStart, creditEnd, moneyStart, moneyEnd;
    private final boolean repeatCredits;

    public Catalog(FileConfiguration config) {
        creditStart = config.getInt("credit-slots.start");
        creditEnd = config.getInt("credit-slots.end");
        moneyStart = config.getInt("servidolar-slots.start");
        moneyEnd = config.getInt("servidolar-slots.end");
        repeatCredits = config.getBoolean("credit-slots-stay-on-page-switch", true);
        for (String key : config.getConfigurationSection("slot-prices").getKeys(false)) {
            int index = Integer.parseInt(key);
            tariffs.put(index, new Tariff(isCredit(index), new BigDecimal(config.getString("slot-prices." + key))));
        }
    }

    private boolean isCredit(int index) {
        return index >= creditStart && index <= creditEnd;
    }

    public Tariff tariff(int index) { return tariffs.get(index); }

    public int index(int page, int cell) {
        if (isCredit(cell)) return page == 1 || repeatCredits ? cell : -1;
        if (cell < moneyStart || cell > moneyEnd) return -1;
        return cell + (page - 1) * (moneyEnd - moneyStart + 1);
    }
}
