package org.servicraft.servidirectorios;

import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.logging.Level;

/** Slow payment providers must not starve directory reads or queue unbounded work. */
public final class Workers implements AutoCloseable {
    private final ExecutorService queries = pool("queries", 4, 256);
    private final ExecutorService payments = pool("payments", 2, 32);
    private final JavaPlugin plugin;
    private volatile boolean closed;

    public Workers(JavaPlugin plugin) { this.plugin = plugin; }

    private static ExecutorService pool(String name, int threads, int capacity) {
        return new ThreadPoolExecutor(threads, threads, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(capacity),
                runnable -> {
                    Thread thread = new Thread(runnable, "Servidirectorios-" + name);
                    thread.setDaemon(true);
                    return thread;
                });
    }

    public <T> void query(Callable<T> work, Consumer<T> success, Runnable failure) {
        submit(queries, work, success, failure);
    }

    public <T> void payment(Callable<T> work, Consumer<T> success, Runnable failure) {
        submit(payments, work, success, failure);
    }

    public void background(Callable<Void> work) {
        submit(queries, work, null, null);
    }

    private <T> void submit(ExecutorService pool, Callable<T> work, Consumer<T> success, Runnable failure) {
        try {
            pool.execute(() -> {
                if (closed) return;
                try {
                    T value = work.call();
                    if (success != null) onMain(() -> success.accept(value));
                } catch (Exception | LinkageError e) {
                    plugin.getLogger().log(Level.SEVERE, "Directory operation failed", e);
                    if (failure != null) onMain(failure);
                }
            });
        } catch (RejectedExecutionException busy) {
            if (failure != null) failure.run();
            else plugin.getLogger().warning("Directory work queue full");
        }
    }

    private void onMain(Runnable callback) {
        if (!closed) Bukkit.getScheduler().runTask(plugin, callback);
    }

    @Override public void close() {
        closed = true;
        queries.shutdownNow();
        payments.shutdown();
        try {
            if (!payments.awaitTermination(3, TimeUnit.SECONDS)) payments.shutdownNow();
            queries.awaitTermination(1, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            payments.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
