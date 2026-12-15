package org.servicraft.servidirectorios.economy;

import org.servicraft.servidirectorios.model.Slot;
import org.servicraft.servidirectorios.model.Slot.Position;
import org.servicraft.servidirectorios.model.Slot.Tariff;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/** The contract ID and expiration identify the exact version shown in the menu. */
public record Order(UUID token, int index, int contractId, long expires, String owner, Tariff tariff,
                    int weeks, BigDecimal amount, Position position, String description) {
    public static Order purchase(int index, String owner, Tariff tariff, int weeks, Position position, String description) {
        return new Order(UUID.randomUUID(), index, 0, 0, owner, tariff, weeks, tariff.price(weeks),
                Objects.requireNonNull(position), Objects.requireNonNull(description));
    }

    public static Order renew(Slot slot, String player, int weeks) {
        if (!slot.ownedBy(player)) throw new IllegalArgumentException("Not the owner");
        return existing(slot, weeks, slot.tariff().price(weeks));
    }

    public static Order refund(Slot slot, long now) {
        return existing(slot, 0, slot.tariff().refund(slot.remainingDays(now)));
    }

    private static Order existing(Slot slot, int weeks, BigDecimal amount) {
        return new Order(UUID.randomUUID(), slot.index(), slot.id(), slot.expires(), slot.owner(),
                slot.tariff(), weeks, amount, null, null);
    }

    public boolean refund() { return weeks == 0; }
    public boolean newContract() { return contractId == 0; }
}
