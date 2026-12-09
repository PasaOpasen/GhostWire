package com.momentics.ghostwire;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.net.NetworkRequest;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class GhostWireService extends Service {
    public static final String ACTION_STOP = "com.momentics.ghostwire.STOP";

    private static final String CHANNEL_ID = "ghostwire";
    private static final String PREFS = "ghostwire";
    private static final String KEY_ENABLED = "enabled";
    private static final int NOTIFICATION_ID = 1;
    private static final int MAX_RESTARTS = 8;
    private static final int MAX_LOG_LINES = 300;
    private static final int MAX_LOG_BYTES = 256 * 1024;
    private static final long WATCH_MS = 10000L;
    private static final long NETWORK_RESTART_MS = 4000L;

    private final IBinder binder = new LocalBinder();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean busy = new AtomicBoolean(false);
    private final Object proxyLock = new Object();
    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            watchOnce();
        }
    };

    private long handle;
    private int restarts;
    private volatile boolean stopRequested;
    private volatile boolean fatal;
    private volatile String lastError = "";
    private final ArrayDeque<String> events = new ArrayDeque<>();
    private final Object logLock = new Object();
    private final SimpleDateFormat logStamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
    private final Runnable networkRestart = new Runnable() {
        @Override
        public void run() {
            if (stopRequested || fatal || !isEnabled(GhostWireService.this)) {
                return;
            }
            worker.execute(GhostWireService.this::recycleForNetwork);
        }
    };
    private ConnectivityManager.NetworkCallback networkCallback;
    private String rememberedTransport = "";
    private String announced = "";
    private boolean seenNetwork;
    private volatile boolean networkRestarting;

    static boolean isEnabled(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false);
    }

    static void setEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, enabled).commit();
    }

    public final class LocalBinder extends Binder {
        GhostWireService getService() {
            return GhostWireService.this;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        loadLog();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            setEnabled(this, false);
            stopProxy();
            dismissForeground();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent == null && !isEnabled(this)) {
            showForeground(getString(R.string.status_offline));
            dismissForeground();
            stopSelf();
            return START_NOT_STICKY;
        }

        setEnabled(this, true);
        fatal = false;
        restarts = 0;
        stopRequested = false;
        showForeground(getString(R.string.notify_starting));
        watchNetwork();
        worker.execute(this::startProxy);
        scheduleWatch();
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public void onDestroy() {
        main.removeCallbacks(watchdog);
        main.removeCallbacks(networkRestart);
        stopProxy();
        worker.shutdownNow();
        super.onDestroy();
    }

    int proxyState() {
        synchronized (proxyLock) {
            if (handle == 0) {
                return ProxyState.OFFLINE;
            }
            return GhostWireNative.state(handle);
        }
    }

    String lastError() {
        return lastError;
    }

    String exportText() {
        String report = statusReport();
        String history = logText();
        if (history.isEmpty()) {
            return report;
        }
        return report + "\n" + history;
    }

    void requestStop() {
        setEnabled(this, false);
        stopProxy();
        dismissForeground();
        stopSelf();
    }

    private void startProxy() {
        if (fatal || stopRequested) {
            return;
        }
        if (!busy.compareAndSet(false, true)) {
            return;
        }
        try {
            synchronized (proxyLock) {
                if (handle != 0 || stopRequested || fatal) {
                    return;
                }
            }

            final File config;
            try {
                config = copyConfig();
            } catch (BindRejected error) {
                giveUp(getString(R.string.error_bind));
                return;
            } catch (IOException error) {
                fail(getString(R.string.error_config));
                return;
            }

            final long created;
            try {
                created = GhostWireNative.create(config.getAbsolutePath());
                if (created == 0) {
                    giveUp(getString(R.string.error_config));
                    return;
                }
                if (GhostWireNative.start(created) != 0) {
                    GhostWireNative.freeProxy(created);
                    fail(getString(R.string.error_start));
                    return;
                }
            } catch (UnsatisfiedLinkError error) {
                giveUp(getString(R.string.error_library));
                return;
            }

            synchronized (proxyLock) {
                if (stopRequested) {
                    GhostWireNative.stop(created);
                    GhostWireNative.freeProxy(created);
                    return;
                }
                handle = created;
            }
            lastError = "";
            logEvent("прокси запущен");
            logEvent(ServiceReport.statsLine(ProxyState.ONLINE, sampleStats()));
            main.post(() -> {
                NotificationManager manager = notifications();
                if (manager != null) {
                    manager.notify(NOTIFICATION_ID, buildNotification(getString(R.string.notify_running)));
                }
            });
        } finally {
            busy.set(false);
            if (stopRequested) {
                deletePrivateFiles();
            }
        }
    }

    private void stopProxy() {
        if (!stopRequested) {
            logEvent("остановка");
        }
        stopRequested = true;
        main.removeCallbacks(watchdog);
        main.removeCallbacks(networkRestart);
        unwatchNetwork();
        releaseHandle();
        deletePrivateFiles();
    }

    private void deletePrivateFiles() {
        File directory = getFilesDir();
        new File(directory, "config.json").delete();
        new File(directory, "config.json.tmp").delete();
    }

    private void releaseHandle() {
        final long current;
        synchronized (proxyLock) {
            current = handle;
            handle = 0;
        }
        if (current != 0) {
            GhostWireNative.stop(current);
            GhostWireNative.freeProxy(current);
        }
    }

    private void watchOnce() {
        if (stopRequested || fatal || !isEnabled(this)) {
            return;
        }
        if (busy.get() || networkRestarting) {
            scheduleWatch();
            return;
        }
        int state = proxyState();
        if (state == ProxyState.ONLINE || state == ProxyState.DEGRADED) {
            restarts = 0;
            logEvent(ServiceReport.statsLine(state, sampleStats()));
            scheduleWatch();
            return;
        }
        if (restarts >= MAX_RESTARTS) {
            giveUp(getString(R.string.error_restart));
            return;
        }
        restarts++;
        logEvent("повторный запуск " + restarts);
        releaseHandle();
        worker.execute(this::startProxy);
        scheduleWatch();
    }

    private void scheduleWatch() {
        main.removeCallbacks(watchdog);
        main.postDelayed(watchdog, WATCH_MS);
    }

    private void giveUp(String message) {
        fatal = true;
        setEnabled(this, false);
        main.removeCallbacks(watchdog);
        deletePrivateFiles();
        fail(message);
    }

    @SuppressWarnings("deprecation")
    private void dismissForeground() {
        if (Build.VERSION.SDK_INT >= 24) {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } else {
            stopForeground(true);
        }
    }

    private void showForeground(String text) {
        Notification notification = buildNotification(text);
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void fail(String message) {
        lastError = message;
        logEvent("ошибка: " + message);
        main.post(() -> {
            NotificationManager manager = notifications();
            if (manager != null) {
                manager.notify(NOTIFICATION_ID, buildNotification(message));
            }
        });
    }

    private File copyConfig() throws IOException {
        final byte[] bytes;
        try (InputStream input = getAssets().open("config.json")) {
            bytes = readFully(input);
        }
        final String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException error) {
            throw new IOException("config is not utf-8");
        }
        final ConfigGuard.Listen listen;
        try {
            listen = ConfigGuard.requireLoopback(text);
        } catch (IllegalArgumentException error) {
            if (ConfigGuard.NOT_LOOPBACK.equals(error.getMessage())) {
                throw new BindRejected();
            }
            throw new IOException("config rejected");
        }
        try {
            JSONObject server = new JSONObject(text).getJSONObject("server");
            String host = server.getString("bind_address");
            int port = server.getInt("port");
            if (!listen.host.equals(host) || listen.port != port || !LoopbackPolicy.isAllowed(host, port)) {
                throw new BindRejected();
            }
        } catch (org.json.JSONException error) {
            throw new BindRejected();
        }

        File directory = getFilesDir();
        File out = new File(directory, "config.json");
        File temporary = new File(directory, "config.json.tmp");
        try {
            try (OutputStream output = new FileOutputStream(temporary)) {
                output.write(bytes);
            }
            ownerOnly(temporary);
            if (out.exists() && !out.delete()) {
                throw new IOException("config replace failed");
            }
            if (!temporary.renameTo(out)) {
                throw new IOException("config replace failed");
            }
            ownerOnly(out);
            try (InputStream input = new FileInputStream(out)) {
                if (!Arrays.equals(bytes, readFully(input))) {
                    throw new IOException("config changed before start");
                }
            }
            return out;
        } catch (IOException error) {
            temporary.delete();
            out.delete();
            throw error;
        }
    }

    private static byte[] readFully(InputStream input) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int read;
        while ((read = input.read(chunk)) >= 0) {
            buffer.write(chunk, 0, read);
        }
        return buffer.toByteArray();
    }

    private static void ownerOnly(File file) {
        file.setReadable(false, false);
        file.setWritable(false, false);
        file.setExecutable(false, false);
        file.setReadable(true, true);
    }

    private static final class BindRejected extends IOException {
        BindRejected() {
            super("bind address is not loopback");
        }
    }

    private String statusReport() {
        String report = ServiceReport.snapshot(proxyState(), isEnabled(this), lastError, sampleStats());
        if (announced.isEmpty()) {
            return report;
        }
        return "Сеть: " + announced + "\n" + report;
    }

    private void watchNetwork() {
        if (networkCallback != null) {
            return;
        }
        final ConnectivityManager manager = connectivity();
        if (manager == null) {
            return;
        }
        ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                main.post(GhostWireService.this::onNetworkChanged);
            }

            @Override
            public void onLost(Network network) {
                main.post(GhostWireService.this::onNetworkChanged);
            }

            @Override
            public void onCapabilitiesChanged(Network network, NetworkCapabilities capabilities) {
                main.post(GhostWireService.this::onNetworkChanged);
            }
        };
        try {
            if (Build.VERSION.SDK_INT >= 24) {
                manager.registerDefaultNetworkCallback(callback);
            } else {
                NetworkRequest request = new NetworkRequest.Builder()
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .build();
                manager.registerNetworkCallback(request, callback);
            }
        } catch (RuntimeException error) {
            logEvent("нет доступа к состоянию сети");
            return;
        }
        networkCallback = callback;
        onNetworkChanged();
    }

    private void unwatchNetwork() {
        ConnectivityManager manager = connectivity();
        ConnectivityManager.NetworkCallback callback = networkCallback;
        networkCallback = null;
        rememberedTransport = "";
        announced = "";
        seenNetwork = false;
        if (manager == null || callback == null) {
            return;
        }
        try {
            manager.unregisterNetworkCallback(callback);
        } catch (RuntimeException error) {
            return;
        }
    }

    private void onNetworkChanged() {
        if (stopRequested || !isEnabled(this)) {
            return;
        }
        NetSnap snap = readActive();
        NetworkShift shift = NetworkShift.observe(rememberedTransport, seenNetwork, snap.transport, snap.validated);
        rememberedTransport = shift.remembered;
        seenNetwork = shift.seen;
        if (!shift.announce.equals(announced)) {
            announced = shift.announce;
            logEvent("сеть: " + announced);
        }
        if (shift.restart) {
            scheduleNetworkRestart();
        }
    }

    private void scheduleNetworkRestart() {
        main.removeCallbacks(networkRestart);
        main.postDelayed(networkRestart, NETWORK_RESTART_MS);
    }

    private void recycleForNetwork() {
        if (stopRequested || fatal || !isEnabled(this)) {
            return;
        }
        networkRestarting = true;
        try {
            if (!busy.compareAndSet(false, true)) {
                scheduleNetworkRestart();
                return;
            }
            try {
                logEvent("перезапуск из-за смены сети");
                restarts = 0;
                releaseHandle();
            } finally {
                busy.set(false);
            }
            startProxy();
        } finally {
            networkRestarting = false;
        }
    }

    private ConnectivityManager connectivity() {
        return (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
    }

    private NetSnap readActive() {
        ConnectivityManager manager = connectivity();
        if (manager == null) {
            return new NetSnap("нет сети", false);
        }
        if (Build.VERSION.SDK_INT >= 23) {
            return readActiveModern(manager);
        }
        return readActiveLegacy(manager);
    }

    private NetSnap readActiveModern(ConnectivityManager manager) {
        Network network = manager.getActiveNetwork();
        if (network == null) {
            return new NetSnap("нет сети", false);
        }
        NetworkCapabilities caps = manager.getNetworkCapabilities(network);
        if (caps == null) {
            return new NetSnap("нет сети", false);
        }
        StringBuilder label = new StringBuilder();
        addTransport(label, caps, NetworkCapabilities.TRANSPORT_WIFI, "wifi");
        addTransport(label, caps, NetworkCapabilities.TRANSPORT_CELLULAR, "cellular");
        addTransport(label, caps, NetworkCapabilities.TRANSPORT_ETHERNET, "ethernet");
        addTransport(label, caps, NetworkCapabilities.TRANSPORT_VPN, "vpn");
        if (label.length() == 0) {
            label.append("другая");
        }
        boolean usable = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                || caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        return new NetSnap(label.toString(), usable);
    }

    @SuppressWarnings("deprecation")
    private NetSnap readActiveLegacy(ConnectivityManager manager) {
        NetworkInfo info = manager.getActiveNetworkInfo();
        if (info == null || !info.isConnected()) {
            return new NetSnap("нет сети", false);
        }
        int type = info.getType();
        String name = "другая";
        if (type == ConnectivityManager.TYPE_WIFI) {
            name = "wifi";
        } else if (type == ConnectivityManager.TYPE_MOBILE) {
            name = "cellular";
        } else if (type == ConnectivityManager.TYPE_ETHERNET) {
            name = "ethernet";
        } else if (type == ConnectivityManager.TYPE_VPN) {
            name = "vpn";
        }
        return new NetSnap(name, true);
    }

    private static void addTransport(StringBuilder label, NetworkCapabilities caps, int transport, String name) {
        if (!caps.hasTransport(transport)) {
            return;
        }
        if (label.length() > 0) {
            label.append('+');
        }
        label.append(name);
    }

    private static final class NetSnap {
        final String transport;
        final boolean validated;

        NetSnap(String transport, boolean validated) {
            this.transport = transport;
            this.validated = validated;
        }
    }

    private long[] sampleStats() {
        synchronized (proxyLock) {
            if (handle == 0) {
                return null;
            }
            long[] values = new long[12];
            if (!GhostWireNative.stats(handle, values)) {
                return null;
            }
            return values;
        }
    }

    private String logText() {
        synchronized (logLock) {
            StringBuilder out = new StringBuilder();
            for (String line : events) {
                if (out.length() > 0) {
                    out.append('\n');
                }
                out.append(line);
            }
            return out.toString();
        }
    }

    private void logEvent(String message) {
        if (message == null || message.isEmpty()) {
            return;
        }
        synchronized (logLock) {
            String line = logStamp.format(new Date()) + " " + message.replace('\n', ' ');
            while (events.size() >= MAX_LOG_LINES) {
                events.removeFirst();
            }
            events.addLast(line);
            appendLogFile(line);
        }
    }

    private void loadLog() {
        synchronized (logLock) {
            File file = logFile();
            if (!file.isFile()) {
                return;
            }
            byte[] data;
            try (InputStream input = new FileInputStream(file)) {
                data = readFully(input);
            } catch (IOException error) {
                return;
            }
            int start = 0;
            if (data.length > MAX_LOG_BYTES / 2) {
                start = data.length - MAX_LOG_BYTES / 2;
            }
            String text = new String(data, start, data.length - start, StandardCharsets.UTF_8);
            events.clear();
            for (String line : text.split("\n")) {
                if (line.isEmpty()) {
                    continue;
                }
                while (events.size() >= MAX_LOG_LINES) {
                    events.removeFirst();
                }
                events.addLast(line);
            }
        }
    }

    private void appendLogFile(String line) {
        File file = logFile();
        try (OutputStream output = new FileOutputStream(file, true)) {
            output.write((line + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException error) {
            return;
        }
        ownerOnly(file);
        if (file.length() <= MAX_LOG_BYTES) {
            return;
        }
        byte[] data;
        try (InputStream input = new FileInputStream(file)) {
            data = readFully(input);
        } catch (IOException error) {
            return;
        }
        int start = Math.max(0, data.length - MAX_LOG_BYTES / 2);
        try (OutputStream output = new FileOutputStream(file, false)) {
            output.write(data, start, data.length - start);
        } catch (IOException error) {
            return;
        }
        ownerOnly(file);
    }

    private File logFile() {
        File directory = getFilesDir();
        return new File(directory, "service.log");
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                getString(R.string.channel_name),
                NotificationManager.IMPORTANCE_LOW);
        NotificationManager manager = notifications();
        if (manager != null) {
            manager.createNotificationChannel(channel);
        }
    }

    private NotificationManager notifications() {
        return (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
    }

    @SuppressWarnings("deprecation")
    private Notification buildNotification(String text) {
        Intent stop = new Intent(this, GhostWireService.class);
        stop.setAction(ACTION_STOP);
        int pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            pendingFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent stopIntent = PendingIntent.getService(this, 0, stop, pendingFlags);

        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return builder
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(text)
                .setOngoing(true)
                .addAction(0, getString(R.string.stop), stopIntent)
                .build();
    }
}
