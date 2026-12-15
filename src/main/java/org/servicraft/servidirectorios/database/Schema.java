package org.servicraft.servidirectorios.database;

import org.servicraft.servidirectorios.model.Catalog;
import org.servicraft.servidirectorios.model.Slot.Tariff;

import java.sql.*;
import java.util.logging.Logger;

final class Schema {
    private Schema() {}

    static void initialize(Connection db, Catalog catalog, Logger logger) throws SQLException {
        try (Statement s = db.createStatement()) {
            s.executeUpdate("""
                CREATE TABLE IF NOT EXISTS shortcuts (
                  id INT AUTO_INCREMENT PRIMARY KEY, name VARCHAR(32) NOT NULL, description VARCHAR(100),
                  icon VARCHAR(64) DEFAULT 'CHEST', world VARCHAR(32) NOT NULL,
                  x DOUBLE NOT NULL, y DOUBLE NOT NULL, z DOUBLE NOT NULL, yaw FLOAT NOT NULL, pitch FLOAT NOT NULL)
                """);
            s.executeUpdate("""
                CREATE TABLE IF NOT EXISTS slots (
                  slot_index INT PRIMARY KEY, shortcut_id INT NOT NULL, expires BIGINT NOT NULL,
                  owner VARCHAR(32) NOT NULL, purchased BIGINT NOT NULL, credits BOOLEAN, weekly DECIMAL(16,2))
                """);
            s.executeUpdate("CREATE TABLE IF NOT EXISTS clicks (slot_index INT NOT NULL, timestamp BIGINT NOT NULL)");
            // A committed reservation survives restarts and prevents a second charge on another server.
            s.executeUpdate("""
                CREATE TABLE IF NOT EXISTS pending_operations (
                  slot_index INT PRIMARY KEY, token VARCHAR(36) NOT NULL, shortcut_id INT NOT NULL,
                  owner VARCHAR(32) NOT NULL, credits BOOLEAN NOT NULL, amount DECIMAL(26,2) NOT NULL,
                  weeks INT NOT NULL, created_at BIGINT NOT NULL)
                """);
            ensureColumn(db, "slots", "owner", "VARCHAR(32) NOT NULL DEFAULT ''");
            ensureColumn(db, "slots", "purchased", "BIGINT NOT NULL DEFAULT 0");
            ensureColumn(db, "slots", "credits", "BOOLEAN");
            ensureColumn(db, "slots", "weekly", "DECIMAL(16,2)");
            ensureColumn(db, "shortcuts", "icon", "VARCHAR(64) DEFAULT 'CHEST'");
            ensureIndex(db, "clicks", "idx_clicks_slot_time", "slot_index, timestamp");
            ensureIndex(db, "slots", "idx_slots_shortcut", "shortcut_id");
            try (ResultSet rows = s.executeQuery("SELECT slot_index FROM slots WHERE weekly IS NULL OR credits IS NULL");
                 PreparedStatement update = db.prepareStatement("UPDATE slots SET credits=?, weekly=? WHERE slot_index=? AND (weekly IS NULL OR credits IS NULL)")) {
                while (rows.next()) {
                    int index = rows.getInt(1);
                    Tariff price = catalog.tariff(index);
                    if (price == null) {
                        logger.warning("No tariff for legacy slot " + index + ". Billing disabled for this slot.");
                        continue;
                    }
                    update.setBoolean(1, price.credits());
                    update.setBigDecimal(2, price.weekly());
                    update.setInt(3, index);
                    update.addBatch();
                }
                update.executeBatch();
            }
            try (ResultSet rows = s.executeQuery("SELECT slot_index, token FROM pending_operations")) {
                while (rows.next()) {
                    logger.warning("Check pending_operations before retrying payment for slot "
                            + rows.getInt(1) + ", token " + rows.getString(2));
                }
            }
        }
    }

    private static void ensureColumn(Connection db, String table, String column, String definition) throws SQLException {
        try (Statement s = db.createStatement()) {
            try (ResultSet rows = s.executeQuery("SELECT * FROM " + table + " WHERE 1=0")) {
                ResultSetMetaData meta = rows.getMetaData();
                for (int i = 1; i <= meta.getColumnCount(); i++) {
                    if (meta.getColumnName(i).equalsIgnoreCase(column)) return;
                }
            }
            s.executeUpdate("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
        }
    }

    private static void ensureIndex(Connection db, String table, String name, String columns) throws SQLException {
        DatabaseMetaData meta = db.getMetaData();
        String tableName = meta.storesUpperCaseIdentifiers() ? table.toUpperCase(java.util.Locale.ROOT) : table;
        try (ResultSet rows = meta.getIndexInfo(db.getCatalog(), null, tableName, false, false)) {
            while (rows.next()) if (name.equalsIgnoreCase(rows.getString("INDEX_NAME"))) return;
        }
        try (Statement s = db.createStatement()) {
            s.executeUpdate("CREATE INDEX " + name + " ON " + table + "(" + columns + ")");
        }
    }
}
