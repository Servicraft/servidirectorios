package org.servicraft.servidirectorios.gui;

import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemFactory;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.servicraft.servidirectorios.Workers;
import org.servicraft.servidirectorios.database.DatabaseManager;
import org.servicraft.servidirectorios.economy.Checkout;
import org.servicraft.servidirectorios.model.Catalog;
import org.servicraft.servidirectorios.model.Slot;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MenuTest {
    @Test void adminEditsAndVisitsSelectedOwnersLocation() throws Exception {
        Player admin = mock(Player.class);
        when(admin.getUniqueId()).thenReturn(UUID.randomUUID());
        when(admin.getName()).thenReturn("Admin");
        when(admin.hasPermission("servidirectorios.admin")).thenReturn(true);
        World world = mock(World.class);
        when(world.getName()).thenReturn("world");
        when(admin.getLocation()).thenReturn(new Location(world, 11, 12, 13));
        when(admin.teleport(any(Location.class))).thenReturn(true);
        var slot = new Slot(9, 4, "Alice", 1, Long.MAX_VALUE, new Slot.Tariff(false, BigDecimal.TEN),
                "Shop", "", null, new Slot.Position("world", 1, 2, 3, 0, 0));
        DatabaseManager db = mock(DatabaseManager.class);
        when(db.edit(eq(slot), isNull(), isNull(), isNull(), any())).thenReturn(true);
        when(db.activeSlots("Alice")).thenReturn(Map.of(9, slot));
        Workers workers = mock(Workers.class);
        doAnswer(invocation -> {
            Callable<?> query = invocation.getArgument(0);
            Consumer<Object> result = invocation.getArgument(1);
            result.accept(query.call());
            return null;
        }).when(workers).query(any(), any(), any());
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getPluginManager).thenReturn(mock(PluginManager.class));
            bukkit.when(Bukkit::getItemFactory).thenReturn(mock(ItemFactory.class));
            bukkit.when(() -> Bukkit.getWorld("world")).thenReturn(world);
            Inventory inventory = mock(Inventory.class);
            bukkit.when(() -> Bukkit.createInventory(any(Menu.class), eq(27), anyString())).thenReturn(inventory);
            DirectoryMenus menus = new DirectoryMenus(mock(JavaPlugin.class), db, workers, mock(Catalog.class), mock(Checkout.class));
            menus.editor.open(admin, slot, true);
            ArgumentCaptor<Menu> holder = ArgumentCaptor.forClass(Menu.class);
            bukkit.verify(() -> Bukkit.createInventory(holder.capture(), eq(27), anyString()));
            Menu menu = holder.getValue();
            menu.click(admin, 14, Material.AIR);
            verify(admin).teleport(new Location(world, 1, 2, 3));
            menu.click(admin, 13, Material.AIR);
            verify(db).edit(slot, null, null, null, new Slot.Position("world", 11, 12, 13, 0, 0));
            verify(db, never()).activeSlots("Admin");
            menu.click(admin, 16, Material.AIR);
            when(admin.hasPermission("servidirectorios.admin")).thenReturn(false);
            menu.click(admin, 22, Material.AIR);
            verify(workers, never()).payment(any(), any(), any());
        }
    }
}
