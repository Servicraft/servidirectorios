package org.servicraft.servidirectorios;

import net.leaderos.plugin.api.LeaderOSAPI;
import net.leaderos.plugin.api.modules.credit.CreditManager;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.Test;
import org.servicraft.servidirectorios.economy.BukkitPayments;
import org.servicraft.servidirectorios.economy.Order;
import org.servicraft.servidirectorios.model.Slot;

import java.math.BigDecimal;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BukkitPaymentsTest {
    private final JavaPlugin plugin = mock(JavaPlugin.class);
    private final Economy vault = mock(Economy.class);
    private final BukkitScheduler scheduler = mock(BukkitScheduler.class);
    private final BukkitPayments payments = new BukkitPayments(plugin, vault);

    private Order order(boolean credits) {
        return Order.purchase(credits ? 0 : 9, "Alice", new Slot.Tariff(credits, new BigDecimal("1.25")), 2,
                new Slot.Position("world", 0, 0, 0, 0, 0), "shop");
    }

    @Test void creditsUseLeaderOSInBothDirections() throws Exception {
        var manager = mock(CreditManager.class);
        when(manager.add("Alice", 2.5)).thenReturn(true);
        when(manager.remove("Alice", 2.5)).thenReturn(true);
        try (var api = mockStatic(LeaderOSAPI.class); var bukkit = mockStatic(Bukkit.class)) {
            api.when(LeaderOSAPI::getCreditManager).thenReturn(manager);
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            assertTrue(payments.transfer(order(true), false));
            assertTrue(payments.transfer(order(true), true));
            verify(manager).remove("Alice", 2.5);
            verify(manager).add("Alice", 2.5);
            verifyNoInteractions(vault);
        }
    }

    @Test void vaultChecksProviderResponseOnMainThread() throws Exception {
        var account = mock(OfflinePlayer.class);
        when(vault.has(account, 2.5)).thenReturn(true);
        when(vault.withdrawPlayer(account, 2.5)).thenReturn(new EconomyResponse(2.5, 1, EconomyResponse.ResponseType.SUCCESS, ""));
        when(vault.depositPlayer(account, 2.5)).thenReturn(new EconomyResponse(0, 1, EconomyResponse.ResponseType.FAILURE, ""));
        when(scheduler.callSyncMethod(eq(plugin), any())).thenAnswer(call -> {
            Callable<?> task = call.getArgument(1);
            return CompletableFuture.completedFuture(task.call());
        });
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            bukkit.when(() -> Bukkit.getOfflinePlayer("Alice")).thenReturn(account);
            assertTrue(payments.transfer(order(false), false));
            assertFalse(payments.transfer(order(false), true));
            verify(scheduler, times(2)).callSyncMethod(eq(plugin), any());
            verify(vault).depositPlayer(account, 2.5);
        }
    }
}
