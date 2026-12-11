package com.example.freeclipsound;

import java.io.Closeable;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

final class BluetoothDeadline {
    private static final int ACTIVE = 0, FINISHED = 1, EXPIRED = 2;
    private static final ScheduledThreadPoolExecutor TIMER = new ScheduledThreadPoolExecutor(2, task -> {
        Thread thread = new Thread(task, "box-tone-bluetooth-timeout");
        thread.setDaemon(true);
        return thread;
    });

    static {
        TIMER.setRemoveOnCancelPolicy(true);
    }

    private BluetoothDeadline() { }

    interface Action<T> { T run() throws IOException; }

    static <T> T run(Closeable socket, long timeoutMillis, String message, Action<T> action) throws IOException {
        AtomicInteger state = new AtomicInteger(ACTIVE);
        // Closing a BluetoothSocket from another thread aborts blocking connect and I/O.
        ScheduledFuture<?> timeout = TIMER.schedule(() -> {
            if (state.compareAndSet(ACTIVE, EXPIRED)) close(socket);
        }, timeoutMillis, TimeUnit.MILLISECONDS);
        T result = null;
        IOException failure = null;
        try {
            result = action.run();
        } catch (IOException e) {
            failure = e;
        } finally {
            state.compareAndSet(ACTIVE, FINISHED);
            timeout.cancel(false);
        }
        if (state.get() == EXPIRED) {
            SocketTimeoutException error = new SocketTimeoutException(message);
            if (failure != null) error.initCause(failure);
            throw error;
        }
        if (failure != null) throw failure;
        return result;
    }

    static void close(Closeable socket) {
        if (socket == null) return;
        try { socket.close(); } catch (IOException ignored) { }
    }
}
