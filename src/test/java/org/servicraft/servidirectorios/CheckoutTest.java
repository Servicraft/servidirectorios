package org.servicraft.servidirectorios;

import com.zaxxer.hikari.HikariConfig;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.*;
import org.servicraft.servidirectorios.database.DatabaseManager;
import org.servicraft.servidirectorios.economy.Checkout;
import org.servicraft.servidirectorios.economy.Order;
import org.servicraft.servidirectorios.model.Catalog;
import org.servicraft.servidirectorios.model.Slot;

import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.servicraft.servidirectorios.economy.Checkout.Result.*;

class CheckoutTest {
    private static final Logger LOG = Logger.getAnonymousLogger();
    private static final Slot.Position LOCATION = new Slot.Position("world", 1, 2, 3, 0, 0);
    private final String url = "jdbc:h2:mem:" + UUID.randomUUID() + ";QUERY_STATISTICS=TRUE";
    private final Catalog catalog = new Catalog(YamlConfiguration.loadConfiguration(
            new InputStreamReader(Objects.requireNonNull(getClass().getResourceAsStream("/config.yml")))));
    private DatabaseManager db;
    private Connection inspection;

    HikariConfig config() {
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(url);
        return cfg;
    }

    @BeforeEach void setup() throws Exception {
        LOG.setLevel(Level.OFF);
        HikariConfig cfg = config();
        inspection = DriverManager.getConnection(cfg.getJdbcUrl(), cfg.getUsername(), cfg.getPassword());
        db = new DatabaseManager(cfg, catalog, LOG);
    }

    @AfterEach void tearDown() throws SQLException {
        if (db != null) db.close();
        inspection.close();
    }

    private Order buy(int index, String name) {
        return Order.purchase(index, name, catalog.tariff(index), 1, LOCATION, "shop");
    }

    private Slot purchase(int index) throws SQLException {
        Checkout checkout = new Checkout(db, (order, deposit) -> true, LOG);
        assertEquals(SUCCESS, checkout.execute(buy(index, "Alice")));
        return db.activeSlots("Alice").get(index);
    }

    private void sql(String query) throws SQLException {
        try (Statement s = inspection.createStatement()) { s.executeUpdate(query); }
    }

    private long number(String query) throws SQLException {
        try (Statement s = inspection.createStatement(); ResultSet rs = s.executeQuery(query)) {
            assertTrue(rs.next());
            return rs.getLong(1);
        }
    }

    @Test void simultaneousBuyersAndStaleMenusCannotReplaceAContract() throws Exception {
        CountDownLatch debitStarted = new CountDownLatch(1);
        CountDownLatch finishDebit = new CountDownLatch(1);
        AtomicInteger charges = new AtomicInteger();
        Checkout checkout = new Checkout(db, (order, deposit) -> {
            charges.incrementAndGet();
            debitStarted.countDown();
            return finishDebit.await(5, TimeUnit.SECONDS);
        }, LOG);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            var first = executor.submit(() -> checkout.execute(buy(9, "Alice")));
            assertTrue(debitStarted.await(5, TimeUnit.SECONDS));
            assertEquals(STALE, checkout.execute(buy(9, "Bob")));
            finishDebit.countDown();
            assertEquals(SUCCESS, first.get(5, TimeUnit.SECONDS));
            assertEquals(STALE, checkout.execute(buy(9, "Bob")));
            assertEquals(1, charges.get());
            assertEquals("Alice", db.activeSlots(null).get(9).owner());
        } finally {
            finishDebit.countDown();
            executor.shutdownNow();
        }
    }

    @Test void failedWriteRollsBackBothRowsAndCompensatesOnce() throws Exception {
        sql("ALTER TABLE slots ADD CONSTRAINT test_fail CHECK (slot_index <> 9)");
        List<Boolean> deposits = new ArrayList<>();
        Checkout checkout = new Checkout(db, (order, deposit) -> {
            assertEquals(new BigDecimal("7000.00"), order.amount());
            return deposits.add(deposit);
        }, LOG);
        assertEquals(FAILED, checkout.execute(buy(9, "Alice")));
        assertEquals(List.of(false, true), deposits);
        assertEquals(0, number("SELECT COUNT(*) FROM shortcuts"));
        assertEquals(0, number("SELECT COUNT(*) FROM slots"));
        assertEquals(0, number("SELECT COUNT(*) FROM pending_operations"));
    }

    @Test void rejectedRefundKeepsDirectoryAndSuccessfulRefundPaysOnce() throws Exception {
        Slot slot = purchase(0);
        AtomicInteger deposits = new AtomicInteger();
        Checkout checkout = new Checkout(db, (order, deposit) -> {
            assertTrue(deposit);
            assertTrue(order.tariff().credits());
            assertEquals(new BigDecimal("1.25"), order.amount());
            return deposits.incrementAndGet() > 1;
        }, LOG);
        assertEquals(DECLINED, checkout.execute(Order.refund(slot, slot.purchased())));
        assertEquals(slot.id(), db.activeSlots(null).get(0).id());
        assertEquals(SUCCESS, checkout.execute(Order.refund(slot, slot.purchased())));
        assertEquals(STALE, checkout.execute(Order.refund(slot, slot.purchased())));
        assertEquals(2, deposits.get());
        assertEquals(0, number("SELECT COUNT(*) FROM shortcuts"));
        assertTrue(db.activeSlots(null).isEmpty());
    }

    @Test void rejectedChargeReleasesReservation() throws SQLException {
        Checkout checkout = new Checkout(db, (order, deposit) -> false, LOG);
        assertEquals(DECLINED, checkout.execute(buy(9, "Bob")));
        assertEquals("Alice", purchase(9).owner());
    }

    @Test void uncertaintySurvivesRestartAndPreventsDoublePayment() throws SQLException {
        Slot slot = purchase(0);
        Order refund = Order.refund(slot, slot.purchased());
        Checkout checkout = new Checkout(db, (order, deposit) -> { throw new TimeoutException(); }, LOG);
        assertEquals(REVIEW, checkout.execute(refund));
        db.close();
        db = new DatabaseManager(config(), catalog, LOG);
        assertTrue(db.isPending(refund));
        assertEquals(STALE, new Checkout(db, (order, deposit) -> fail(), LOG)
                .execute(Order.refund(slot, slot.purchased())));
    }

    @Test void failedCompensationIsNotReportedAsSuccessful() throws Exception {
        sql("ALTER TABLE slots ADD CONSTRAINT test_fail CHECK (slot_index <> 0)");
        Order order = buy(0, "Alice");
        Checkout checkout = new Checkout(db, (request, deposit) -> !deposit, LOG);
        assertEquals(REVIEW, checkout.execute(order));
        assertTrue(db.isPending(order));
    }

    @Test void databaseFailureAfterRefundCannotTriggerAnotherDeposit() throws Exception {
        Slot slot = purchase(9);
        sql("CREATE TABLE test_reference (slot_index INT)");
        try {
            sql("ALTER TABLE test_reference ADD CONSTRAINT prevent_delete FOREIGN KEY (slot_index) REFERENCES slots(slot_index)");
            sql("INSERT INTO test_reference VALUES (9)");
            AtomicInteger deposits = new AtomicInteger();
            Checkout checkout = new Checkout(db, (order, deposit) -> {
                assertTrue(deposit);
                deposits.incrementAndGet();
                return true;
            }, LOG);
            var refund = Order.refund(slot, slot.purchased());
            assertEquals(REVIEW, checkout.execute(refund));
            assertTrue(db.isPending(refund));
            assertEquals(STALE, checkout.execute(Order.refund(slot, slot.purchased())));
            assertEquals(1, deposits.get());
        } finally {
            sql("DROP TABLE test_reference");
        }
    }

    @Test void renewalsAreVersionedAndOnlyApplyToTheOwner() throws Exception {
        Slot old = purchase(9);
        assertThrows(IllegalArgumentException.class, () -> Order.renew(old, "Bob", 1));
        Checkout checkout = new Checkout(db, (order, deposit) -> true, LOG);
        assertEquals(SUCCESS, checkout.execute(Order.renew(old, "Alice", 2)));
        assertEquals(STALE, checkout.execute(Order.renew(old, "Alice", 2)));
        assertEquals(STALE, checkout.execute(Order.refund(old, old.purchased())));
        Slot renewed = db.activeSlots("Alice").get(9);
        assertEquals(old.expires() + 2 * Slot.WEEK, renewed.expires());
        assertEquals(old.purchased(), renewed.purchased());
        assertEquals(old.id(), renewed.id());
    }

    @Test void editsFollowTheSelectedContractAndNeverItsReplacement() throws Exception {
        Slot slot = purchase(9);
        var destination = new Slot.Position("other", 5, 6, 7, 20, 10);
        assertTrue(db.edit(slot, null, null, null, destination));
        assertEquals(destination, db.activeSlots("Alice").get(9).position());
        sql("UPDATE slots SET expires=1");
        assertEquals(SUCCESS, new Checkout(db, (order, deposit) -> true, LOG).execute(buy(9, "Bob")));
        assertFalse(db.edit(slot, null, null, "STONE", null));
        assertEquals("CHEST", db.activeSlots("Bob").get(9).icon());
        assertEquals(1, number("SELECT COUNT(*) FROM shortcuts"));
    }

    @Test void cleanupKeepsHistoryAndReservedContracts() throws Exception {
        Slot active = purchase(0);
        purchase(9);
        Order renewal = Order.renew(active, "Alice", 1);
        assertTrue(db.reserve(renewal));
        sql("UPDATE slots SET expires=1");
        db.recordClick(9, 15);
        db.cleanup();
        assertEquals(1, number("SELECT COUNT(*) FROM shortcuts"));
        assertEquals(1, number("SELECT COUNT(*) FROM slots WHERE slot_index=0"));
        assertEquals(1, number("SELECT COUNT(*) FROM clicks"));
        db.cancel(renewal);
        db.cleanup();
        assertEquals(0, number("SELECT COUNT(*) FROM shortcuts"));
    }

    @Test void statsUseHalfOpenRangesAndPurchaseCutoff() throws Exception {
        for (long timestamp : new long[]{9, 10, 14, 19, 20, 30}) db.recordClick(0, timestamp);
        db.recordClick(9, 18);
        var ranges = Map.of(1, new long[]{10,20}, 2, new long[]{20,30});
        assertEquals(Map.of(1, 2L, 2, 1L), db.counts(0, 14, ranges));
        assertEquals(Map.of(1, 3L, 2, 1L), db.counts(0, 0, ranges));
    }

    @Test void migrationPreservesContractsAndFreezesOriginalCurrency() throws SQLException {
        purchase(0);
        purchase(9);
        db.close();
        sql("ALTER TABLE slots DROP COLUMN weekly");
        sql("ALTER TABLE slots DROP COLUMN credits");
        db = new DatabaseManager(config(), catalog, LOG);
        assertTrue(db.activeSlots(null).get(0).tariff().credits());
        assertFalse(db.activeSlots(null).get(9).tariff().credits());
        db.close();
        var changed = new YamlConfiguration();
        changed.set("credit-slots.start", 10);
        changed.set("slot-prices.0", 4000);
        db = new DatabaseManager(config(), new Catalog(changed), LOG);
        assertEquals(catalog.tariff(0), db.activeSlots(null).get(0).tariff());
    }

    @Test void pageUsesOneSelectWithoutCleanupWrites() throws Exception {
        Assumptions.assumeTrue(inspection.getMetaData().getDatabaseProductName().equals("H2"));
        sql("SET QUERY_STATISTICS FALSE");
        sql("SET QUERY_STATISTICS TRUE");
        db.activeSlots(null);
        assertEquals(1, number("SELECT COALESCE(SUM(EXECUTION_COUNT),0) FROM INFORMATION_SCHEMA.QUERY_STATISTICS WHERE SQL_STATEMENT LIKE '%FROM slots%'"));
        assertEquals(35, catalog.index(2, 18));
    }
}
