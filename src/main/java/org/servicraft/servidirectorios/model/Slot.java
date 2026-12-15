package org.servicraft.servidirectorios.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.concurrent.TimeUnit;

/** Immutable snapshots can cross threads without retaining a Bukkit player or world. */
public record Slot(int index, int id, String owner, long purchased, long expires, Tariff tariff,
                   String name, String description, String icon, Position position) {
    public static final long DAY = TimeUnit.DAYS.toMillis(1);
    public static final long WEEK = 7 * DAY;

    public boolean ownedBy(String player) {
        return owner.equalsIgnoreCase(player);
    }

    public int remainingDays(long now) {
        return (int) Math.ceil(Math.max(0, expires - now) / (double) DAY);
    }

    public record Position(String world, double x, double y, double z, float yaw, float pitch) {}

    public record Tariff(boolean credits, BigDecimal weekly) {
        public Tariff {
            weekly = weekly.setScale(2, RoundingMode.HALF_UP);
            if (weekly.signum() <= 0 || weekly.precision() > 16) {
                throw new IllegalArgumentException("Invalid weekly price: " + weekly);
            }
        }

        public BigDecimal price(int weeks) {
            if (weeks < 1) throw new IllegalArgumentException("Invalid weeks");
            return weekly.multiply(BigDecimal.valueOf(weeks));
        }

        public BigDecimal refund(int days) {
            return weekly.multiply(BigDecimal.valueOf(days)).divide(BigDecimal.valueOf(7), 2, RoundingMode.HALF_UP);
        }
    }
}
