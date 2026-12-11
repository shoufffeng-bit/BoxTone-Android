package com.example.freeclipsound;

import android.bluetooth.BluetoothSocketException;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.SystemClock;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.StringJoiner;
import java.util.concurrent.atomic.AtomicInteger;

final class DiagnosticLog {
    private static final int MAX_ENTRIES = 200;
    private static final AtomicInteger NEXT_ID = new AtomicInteger();
    private static DiagnosticLog instance;

    private final SharedPreferences prefs;
    private final ArrayDeque<String> entries = new ArrayDeque<>();
    private final String version;

    static synchronized DiagnosticLog get(Context context) {
        if (instance == null) instance = new DiagnosticLog(context.getApplicationContext());
        return instance;
    }

    private DiagnosticLog(Context context) {
        prefs = context.getSharedPreferences("diagnostic_log", Context.MODE_PRIVATE);
        String appVersion;
        try {
            appVersion = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException ignored) {
            appVersion = "unknown";
        }
        version = clean(appVersion);
        for (String line : prefs.getString("entries", "").split("\n")) {
            if (!line.isEmpty()) entries.addLast(line);
            if (entries.size() > MAX_ENTRIES) entries.removeFirst();
        }
    }

    synchronized void record(String event) {
        entries.addLast(Instant.now() + " " + clean(event));
        if (entries.size() > MAX_ENTRIES) entries.removeFirst();
        prefs.edit().putString("entries", String.join("\n", entries)).apply();
    }

    synchronized String report() {
        if (entries.isEmpty()) return "";
        return "盒音工坊 " + version + " · 蓝牙诊断日志（UTC）\n"
                + "手机 " + clean(Build.MANUFACTURER) + " " + clean(Build.MODEL)
                + " · Android " + clean(Build.VERSION.RELEASE) + " (API " + Build.VERSION.SDK_INT + ")\n\n"
                + String.join("\n", entries);
    }

    synchronized void clear() {
        entries.clear();
        prefs.edit().remove("entries").apply();
    }

    Operation start(String name) {
        Operation operation = new Operation(name);
        operation.event("start");
        return operation;
    }

    // Only log structured error types and Android Bluetooth error codes, never exception messages.
    static String errorCode(Throwable error) {
        StringJoiner codes = new StringJoiner(">");
        for (int i = 0; error != null && i < 5; i++, error = error.getCause()) {
            String code = error.getClass().getSimpleName();
            if (Build.VERSION.SDK_INT >= 34 && error instanceof BluetoothSocketException) {
                code += "(" + ((BluetoothSocketException) error).getErrorCode() + ")";
            }
            codes.add(code);
        }
        return codes.toString();
    }

    private static String clean(String value) {
        if (value == null) return "unknown";
        String sanitized = value.replaceAll("[\\p{Cc}\\p{Cf}]", " ").trim();
        return sanitized.length() > 200 ? sanitized.substring(0, 200) : sanitized;
    }

    final class Operation {
        private final int id = NEXT_ID.incrementAndGet();
        private final long started = SystemClock.elapsedRealtime();
        private final String name;

        Operation(String name) { this.name = name; }

        void event(String event) {
            record("#" + id + " " + name + " +" + (SystemClock.elapsedRealtime() - started) + "ms " + event);
        }

        void failure(String stage, Throwable error) {
            event(stage + " error=" + errorCode(error));
        }
    }
}
