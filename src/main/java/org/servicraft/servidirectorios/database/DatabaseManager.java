package org.servicraft.servidirectorios.database;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.servicraft.servidirectorios.economy.Order;
import org.servicraft.servidirectorios.model.Catalog;
import org.servicraft.servidirectorios.model.Slot;
import org.servicraft.servidirectorios.model.Slot.Position;
import org.servicraft.servidirectorios.model.Slot.Tariff;

import java.io.File;
import java.sql.*;
import java.util.*;
import java.util.logging.Logger;

/** Blocking JDBC operations. Apart from startup/shutdown, only called on worker threads. */
public final class DatabaseManager implements AutoCloseable {
    private final HikariDataSource pool;

    public static DatabaseManager open(JavaPlugin plugin, Catalog catalog) throws SQLException {
        FileConfiguration cfg = plugin.getConfig();
        HikariConfig config = new HikariConfig();
        if ("mysql".equalsIgnoreCase(cfg.getString("database.type"))) {
            String prefix = "database.mysql.";
            config.setJdbcUrl("jdbc:mysql://" + cfg.getString(prefix + "host") + ":" + cfg.getString(prefix + "port")
                    + "/" + cfg.getString(prefix + "database") + "?connectTimeout=5000&socketTimeout=10000");
            config.setUsername(cfg.getString(prefix + "username"));
            config.setPassword(cfg.getString(prefix + "password"));
        } else {
            File file = new File(plugin.getDataFolder(), cfg.getString("database.file", "database"));
            config.setDriverClassName("org.h2.Driver");
            config.setJdbcUrl("jdbc:h2:" + file.getAbsolutePath());
            config.setUsername("sa");
            config.setPassword("");
        }
        return new DatabaseManager(config, catalog, plugin.getLogger());
    }

    public DatabaseManager(HikariConfig config, Catalog catalog, Logger logger) throws SQLException {
        config.setMaximumPoolSize(6);
        config.setMinimumIdle(1);
        config.setConnectionTimeout(5000);
        pool = new HikariDataSource(config);
        try (Connection db = pool.getConnection()) {
            Schema.initialize(db, catalog, logger);
        } catch (SQLException | RuntimeException e) {
            pool.close();
            throw e;
        }
    }

    @Override public void close() { pool.close(); }

    @FunctionalInterface
    private interface Transaction<T> {
        T run(Connection db) throws SQLException;
    }

    private <T> T transaction(Transaction<T> work) throws SQLException {
        try (Connection db = pool.getConnection()) {
            db.setAutoCommit(false);
            try {
                T result = work.run(db);
                db.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                try { db.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
                throw e;
            }
        }
    }

    public Map<Integer, Slot> activeSlots(String owner) throws SQLException {
        String sql = """
                SELECT s.slot_index, s.owner, s.expires, s.purchased, s.weekly, s.credits, sc.*
                FROM slots s JOIN shortcuts sc ON sc.id=s.shortcut_id WHERE s.expires>?
                """ + (owner == null ? "" : " AND s.owner=?") + " ORDER BY s.slot_index";
        try (Connection db = pool.getConnection(); PreparedStatement ps = db.prepareStatement(sql)) {
            ps.setLong(1, System.currentTimeMillis());
            if (owner != null) ps.setString(2, owner);
            Map<Integer, Slot> slots = new LinkedHashMap<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    int index = rs.getInt("slot_index");
                    var weekly = rs.getBigDecimal("weekly");
                    Tariff tariff = weekly == null ? null : new Tariff(rs.getBoolean("credits"), weekly);
                    Position position = new Position(rs.getString("world"), rs.getDouble("x"), rs.getDouble("y"),
                            rs.getDouble("z"), rs.getFloat("yaw"), rs.getFloat("pitch"));
                    slots.put(index, new Slot(index, rs.getInt("id"), rs.getString("owner"), rs.getLong("purchased"),
                            rs.getLong("expires"), tariff, rs.getString("name"), Objects.toString(rs.getString("description"), ""),
                            rs.getString("icon"), position));
                }
            }
            return slots;
        }
    }

    public void cleanup() throws SQLException {
        transaction(db -> {
            try (PreparedStatement ps = db.prepareStatement("""
                    DELETE FROM slots WHERE expires<=?
                    AND NOT EXISTS (SELECT 1 FROM pending_operations p WHERE p.slot_index=slots.slot_index)
                    """)) {
                ps.setLong(1, System.currentTimeMillis());
                ps.executeUpdate();
            }
            try (Statement s = db.createStatement()) {
                s.executeUpdate("DELETE FROM shortcuts WHERE NOT EXISTS (SELECT 1 FROM slots WHERE shortcut_id=shortcuts.id)");
            }
            return null;
        });
    }

    // Lock and validate the menu snapshot before authorizing an edit or a payment.
    private static boolean matches(Connection db, int index, int id, String owner, long expires) throws SQLException {
        try (PreparedStatement ps = db.prepareStatement(
                "SELECT shortcut_id, owner, expires FROM slots WHERE slot_index=? FOR UPDATE")) {
            ps.setInt(1, index);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return id == 0;
                if (rs.getLong("expires") <= System.currentTimeMillis()) {
                    if (id != 0) return false;
                    delete(db, index, rs.getInt("shortcut_id"));
                    return true;
                }
                return rs.getInt("shortcut_id") == id && owner.equalsIgnoreCase(rs.getString("owner"))
                        && expires == rs.getLong("expires");
            }
        }
    }

    public boolean reserve(Order order) throws SQLException {
        return transaction(db -> {
            try (PreparedStatement ps = db.prepareStatement("""
                    INSERT INTO pending_operations(slot_index, token, shortcut_id, owner, credits, amount, weeks, created_at)
                    VALUES(?,?,?,?,?,?,?,?)
                    """)) {
                ps.setInt(1, order.index());
                ps.setString(2, order.token().toString());
                ps.setInt(3, order.contractId());
                ps.setString(4, order.owner());
                ps.setBoolean(5, order.tariff().credits());
                ps.setBigDecimal(6, order.amount());
                ps.setInt(7, order.weeks());
                ps.setLong(8, System.currentTimeMillis());
                try {
                    ps.executeUpdate();
                } catch (SQLException conflict) {
                    if ("23505".equals(conflict.getSQLState()) || conflict.getErrorCode() == 1062) return false;
                    throw conflict;
                }
            }
            if (matches(db, order.index(), order.contractId(), order.owner(), order.expires())) return true;
            release(db, order);
            return false;
        });
    }

    public boolean isPending(Order order) throws SQLException {
        try (Connection db = pool.getConnection();
             PreparedStatement ps = db.prepareStatement("SELECT 1 FROM pending_operations WHERE slot_index=? AND token=? FOR UPDATE")) {
            ps.setInt(1, order.index());
            ps.setString(2, order.token().toString());
            try (ResultSet rows = ps.executeQuery()) { return rows.next(); }
        }
    }

    public void cancel(Order order) throws SQLException {
        transaction(db -> { release(db, order); return null; });
    }

    private static void release(Connection db, Order order) throws SQLException {
        try (PreparedStatement ps = db.prepareStatement("DELETE FROM pending_operations WHERE slot_index=? AND token=?")) {
            ps.setInt(1, order.index());
            ps.setString(2, order.token().toString());
            requireOne(ps);
        }
    }

    public void complete(Order order) throws SQLException {
        transaction(db -> {
            // Deleting the token and publishing the slot are one commit. A rollback retains the reservation.
            release(db, order);
            if (order.refund()) {
                delete(db, order.index(), order.contractId());
            } else if (order.newContract()) {
                insert(db, order);
            } else {
                try (PreparedStatement ps = db.prepareStatement(
                        "UPDATE slots SET expires=expires+? WHERE slot_index=? AND shortcut_id=? AND owner=? AND expires=?")) {
                    ps.setLong(1, order.weeks() * Slot.WEEK);
                    ps.setInt(2, order.index());
                    ps.setInt(3, order.contractId());
                    ps.setString(4, order.owner());
                    ps.setLong(5, order.expires());
                    requireOne(ps);
                }
            }
            return null;
        });
    }

    private static void insert(Connection db, Order order) throws SQLException {
        int id;
        try (PreparedStatement ps = db.prepareStatement("""
                INSERT INTO shortcuts(name,description,world,x,y,z,yaw,pitch) VALUES(?,?,?,?,?,?,?,?)
                """, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, order.owner());
            ps.setString(2, order.description());
            bindPosition(ps, 3, order.position());
            requireOne(ps);
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (!keys.next()) throw new SQLException("Missing shortcut ID");
                id = keys.getInt(1);
            }
        }
        long now = System.currentTimeMillis();
        try (PreparedStatement ps = db.prepareStatement("""
                INSERT INTO slots(slot_index, shortcut_id, expires, owner, purchased, credits, weekly)
                VALUES(?,?,?,?,?,?,?)
                """)) {
            ps.setInt(1, order.index());
            ps.setInt(2, id);
            ps.setLong(3, now + order.weeks() * Slot.WEEK);
            ps.setString(4, order.owner());
            ps.setLong(5, now);
            ps.setBoolean(6, order.tariff().credits());
            ps.setBigDecimal(7, order.tariff().weekly());
            requireOne(ps);
        }
    }

    private static void delete(Connection db, int index, int id) throws SQLException {
        try (PreparedStatement ps = db.prepareStatement("DELETE FROM slots WHERE slot_index=? AND shortcut_id=?")) {
            ps.setInt(1, index);
            ps.setInt(2, id);
            requireOne(ps);
        }
        try (PreparedStatement ps = db.prepareStatement("DELETE FROM shortcuts WHERE id=?")) {
            ps.setInt(1, id);
            requireOne(ps);
        }
    }

    private static void requireOne(PreparedStatement ps) throws SQLException {
        if (ps.executeUpdate() != 1) throw new SQLException("Expected exactly one affected row");
    }

    private static void bindPosition(PreparedStatement ps, int offset, Position position) throws SQLException {
        ps.setString(offset, position.world());
        ps.setDouble(offset + 1, position.x());
        ps.setDouble(offset + 2, position.y());
        ps.setDouble(offset + 3, position.z());
        ps.setFloat(offset + 4, position.yaw());
        ps.setFloat(offset + 5, position.pitch());
    }

    public boolean edit(Slot slot, String name, String description, String icon, Position position) throws SQLException {
        return transaction(db -> {
            if (!matches(db, slot.index(), slot.id(), slot.owner(), slot.expires())) return false;
            String fields = position != null ? "world=?, x=?, y=?, z=?, yaw=?, pitch=?"
                    : icon != null ? "icon=?" : "name=?, description=?";
            try (PreparedStatement ps = db.prepareStatement("UPDATE shortcuts SET " + fields + " WHERE id=?")) {
                int last;
                if (position != null) {
                    bindPosition(ps, 1, position);
                    last = 7;
                } else if (icon != null) {
                    ps.setString(1, icon);
                    last = 2;
                } else {
                    ps.setString(1, name);
                    ps.setString(2, description);
                    last = 3;
                }
                ps.setInt(last, slot.id());
                requireOne(ps);
                return true;
            }
        });
    }

    public void recordClick(int index, long timestamp) throws SQLException {
        try (Connection db = pool.getConnection();
             PreparedStatement ps = db.prepareStatement("INSERT INTO clicks(slot_index, timestamp) VALUES(?,?)")) {
            ps.setInt(1, index);
            ps.setLong(2, timestamp);
            ps.executeUpdate();
        }
    }

    /** One indexed range count per displayed bucket, fetched in a single round trip. */
    public Map<Integer, Long> counts(int index, long since, Map<Integer, long[]> ranges) throws SQLException {
        Map<Integer, Long> counts = new LinkedHashMap<>();
        if (ranges.isEmpty()) return counts;
        String part = "SELECT CAST(? AS DECIMAL(10,0)) AS bucket, COUNT(*) AS total FROM clicks WHERE slot_index=? AND timestamp>=? AND timestamp<?";
        String sql = String.join(" UNION ALL ", Collections.nCopies(ranges.size(), part));
        try (Connection db = pool.getConnection(); PreparedStatement ps = db.prepareStatement(sql)) {
            int i = 1;
            for (var entry : ranges.entrySet()) {
                ps.setInt(i++, entry.getKey());
                ps.setInt(i++, index);
                ps.setLong(i++, Math.max(since, entry.getValue()[0]));
                ps.setLong(i++, entry.getValue()[1]);
            }
            try (ResultSet rows = ps.executeQuery()) {
                while (rows.next()) counts.put(rows.getInt(1), rows.getLong(2));
            }
        }
        return counts;
    }
}
