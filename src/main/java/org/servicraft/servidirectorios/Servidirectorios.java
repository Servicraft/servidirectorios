package org.servicraft.servidirectorios;

import net.milkbowl.vault.economy.Economy;
import org.bukkit.plugin.java.JavaPlugin;
import org.servicraft.servidirectorios.commands.AdminCommand;
import org.servicraft.servidirectorios.commands.DirectoriosCommand;
import org.servicraft.servidirectorios.database.DatabaseManager;
import org.servicraft.servidirectorios.economy.BukkitPayments;
import org.servicraft.servidirectorios.economy.Checkout;
import org.servicraft.servidirectorios.gui.DirectoryMenus;
import org.servicraft.servidirectorios.model.Catalog;
import org.servicraft.servidirectorios.util.Message;

import java.sql.SQLException;
import java.util.logging.Level;

public class Servidirectorios extends JavaPlugin {
    private DatabaseManager database;
    private Workers workers;

    @Override
    public void onEnable() {
        Message.load(this);
        saveDefaultConfig();
        Economy economy = getServer().getServicesManager().load(Economy.class);
        if (economy == null) {
            getLogger().severe(Message.NO_VAULT.get());
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        Catalog catalog;
        try {
            catalog = new Catalog(getConfig());
            database = DatabaseManager.open(this, catalog);
        } catch (SQLException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "Cannot initialize directory storage or prices. Disabling payments.", e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        workers = new Workers(this);
        Checkout checkout = new Checkout(database, new BukkitPayments(this, economy), getLogger());
        DirectoryMenus menus = new DirectoryMenus(this, database, workers, catalog, checkout);
        getServer().getPluginManager().registerEvents(menus, this);
        DirectoriosCommand command = new DirectoriosCommand(menus);
        getCommand("directorios").setExecutor(command);
        getCommand("directorios").setTabCompleter(command);
        getCommand("servidirectorios").setExecutor(new AdminCommand(menus));
        getServer().getScheduler().runTaskTimer(this, () -> workers.background(() -> {
            database.cleanup();
            return null;
        }), 1L, 20L * 60 * 5);
        getLogger().info(Message.PLUGIN_ENABLED.get());
    }

    @Override
    public void onDisable() {
        DirectoryMenus.closeAll();
        if (workers != null) workers.close();
        if (database != null) database.close();
        getLogger().info(Message.PLUGIN_DISABLED.get());
    }
}
