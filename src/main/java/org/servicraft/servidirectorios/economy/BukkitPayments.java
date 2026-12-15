package org.servicraft.servidirectorios.economy;

import net.leaderos.plugin.api.LeaderOSAPI;
import net.leaderos.plugin.api.handlers.UpdateCacheEvent;
import net.leaderos.shared.modules.credit.enums.UpdateType;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

public final class BukkitPayments implements Checkout.Payments {
    private final JavaPlugin plugin;
    private final Economy economy;

    public BukkitPayments(JavaPlugin plugin, Economy economy) {
        this.plugin = plugin;
        this.economy = economy;
    }

    @Override
    public boolean transfer(Order order, boolean deposit) throws Exception {
        double amount = order.amount().doubleValue();
        if (order.tariff().credits()) return Credits.transfer(plugin, order, deposit, amount);
        Future<Boolean> transfer = Bukkit.getScheduler().callSyncMethod(plugin, () -> {
            OfflinePlayer account = Bukkit.getPlayerExact(order.owner());
            if (account == null) account = Bukkit.getOfflinePlayer(order.owner());
            if (!deposit && !economy.has(account, amount)) return false;
            return (deposit ? economy.depositPlayer(account, amount) : economy.withdrawPlayer(account, amount))
                    .transactionSuccess();
        });
        try {
            return transfer.get(10, TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException | InterruptedException e) {
            transfer.cancel(false);
            throw e;
        }
    }

    // Keep the optional LeaderOS classes out of the Vault adapter's class-loading path.
    private static final class Credits {
        static boolean transfer(JavaPlugin plugin, Order order, boolean deposit, double amount) {
            boolean ok = deposit ? LeaderOSAPI.getCreditManager().add(order.owner(), amount)
                                 : LeaderOSAPI.getCreditManager().remove(order.owner(), amount);
            if (ok) {
                try {
                    Bukkit.getScheduler().runTask(plugin, () -> Bukkit.getPluginManager().callEvent(
                            new UpdateCacheEvent(order.owner(), amount, deposit ? UpdateType.ADD : UpdateType.REMOVE)));
                } catch (RuntimeException e) {
                    plugin.getLogger().log(Level.WARNING, "Could not update LeaderOS cache", e);
                }
            }
            return ok;
        }
    }
}
