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
import android.net.LinkAddress;
import android.net.LinkProperties;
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
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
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
    private static final int PUBLIC_PORT = 1080;
    private static final int ENGINE_PORT = 1081;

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
    private boolean tunnelNoted;
    private volatile boolean networkRestarting;
    private volatile boolean restartDeferred;
    private boolean outboundLogged;
    private long pinnedHandle = -1;
    private long loggedErrors = -1;
    private SocksRelay relay;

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

    boolean tunnelSilent() {
        return ServiceReport.tunnelSilent(sampleStats());
    }

    private void startProxy() {
        if (fatal || stopRequested) {
            return;
        }
        if (!busy.compareAndSet(false, true)) {
            return;
        }
        boolean openedRelay = false;
        boolean keepRelay = false;
        try {
            synchronized (proxyLock) {
                if (handle != 0 || stopRequested || fatal) {
                    return;
                }
            }

            int enginePort = PUBLIC_PORT;
            SocksRelay local = new SocksRelay(PUBLIC_PORT, ENGINE_PORT);
            try {
                local.start();
                synchronized (proxyLock) {
                    if (stopRequested || fatal) {
                        local.close();
                        return;
                    }
                    relay = local;
                }
                openedRelay = true;
                enginePort = ENGINE_PORT;
                logEvent("IPv6-адреса Telegram переписываются в IPv4");
            } catch (IOException error) {
                local.close();
                logEvent("прямой SOCKS без переписывания IPv6");
            }

            publishOutboundNetwork();

            final File config;
            try {
                config = copyConfig(enginePort);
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
                keepRelay = true;
            }
            tunnelNoted = false;
            loggedErrors = -1;
            lastError = "";
            logEvent("прокси запущен");
            logEvent(statsLine(ProxyState.ONLINE, sampleStats()));
            main.post(() -> {
                NotificationManager manager = notifications();
                if (manager != null) {
                    manager.notify(NOTIFICATION_ID, buildNotification(getString(R.string.notify_running)));
                }
            });
        } finally {
            if (openedRelay && !keepRelay) {
                closeRelay();
            }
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

    private void closeRelay() {
        final SocksRelay current;
        synchronized (proxyLock) {
            current = relay;
            relay = null;
        }
        if (current != null) {
            current.close();
        }
    }

    private void releaseHandle() {
        closeRelay();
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
            long[] stats = sampleStats();
            logEvent(statsLine(state, stats));
            noteTunnel(stats);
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
        main.removeCallbacks(networkRestart);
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

    private void noteTunnel(long[] stats) {
        if (!ServiceReport.tunnelSilent(stats)) {
            if (!tunnelNoted) {
                return;
            }
            tunnelNoted = false;
            main.post(() -> {
                NotificationManager manager = notifications();
                if (manager != null) {
                    manager.notify(NOTIFICATION_ID, buildNotification(getString(R.string.notify_running)));
                }
            });
            return;
        }
        if (tunnelNoted) {
            return;
        }
        tunnelNoted = true;
        logEvent("туннель молчит");
        main.post(() -> {
            NotificationManager manager = notifications();
            if (manager != null) {
                manager.notify(NOTIFICATION_ID, buildNotification(getString(R.string.status_tunnel_down)));
            }
        });
    }

    private File copyConfig(int port) throws IOException {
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
            int filePort = server.getInt("port");
            if (!listen.host.equals(host) || listen.port != filePort || !LoopbackPolicy.isAllowed(host, filePort)) {
                throw new BindRejected();
            }
        } catch (org.json.JSONException error) {
            throw new BindRejected();
        }
        byte[] written = bytes;
        if (port != listen.port) {
            String rewritten;
            try {
                rewritten = ServerPort.rewrite(text, port);
            } catch (IllegalArgumentException error) {
                throw new IOException("config rejected");
            }
            ConfigGuard.Listen moved = ConfigGuard.requireLoopback(rewritten);
            if (!listen.host.equals(moved.host) || moved.port != port || !LoopbackPolicy.isAllowed(moved.host, port)) {
                throw new BindRejected();
            }
            written = rewritten.getBytes(StandardCharsets.UTF_8);
        }

        File directory = getFilesDir();
        File out = new File(directory, "config.json");
        File temporary = new File(directory, "config.json.tmp");
        try {
            try (OutputStream output = new FileOutputStream(temporary)) {
                output.write(written);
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
                if (!Arrays.equals(written, readFully(input))) {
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
        restartDeferred = false;
        outboundLogged = false;
        pinnedHandle = -1;
        releaseProcessNetwork();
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
        String line = shift.announce;
        if (snap.validated && !"нет сети".equals(line) && line.indexOf(' ') < 0) {
            String families = addressFamilies();
            if (!families.isEmpty()) {
                line = line + " " + families;
            }
        }
        if (!line.equals(announced)) {
            announced = line;
            logEvent("сеть: " + announced);
        }
        if (shift.restart) {
            scheduleNetworkRestart();
        }
        publishOutboundNetwork();
    }

    private void publishOutboundNetwork() {
        long handle = 0;
        Network network = null;
        boolean hooked;
        if (Build.VERSION.SDK_INT >= 23) {
            ConnectivityManager manager = connectivity();
            network = manager == null ? null : manager.getActiveNetwork();
            NetSnap snap = readActive();
            if (network != null && NetworkShift.usable(snap.transport, snap.validated)) {
                handle = network.getNetworkHandle();
            }
        }
        if (handle != pinnedHandle) {
            boolean pinned = handle != 0 && pinProcess(network);
            if (!pinned) {
                releaseProcessNetwork();
            }
            pinnedHandle = handle;
            logEvent(pinned
                    ? "процесс привязан к активной сети"
                    : "процесс не привязан к сети");
        }
        try {
            hooked = GhostWireNative.setOutboundNetwork(handle);
        } catch (UnsatisfiedLinkError error) {
            hooked = false;
        }
        if (outboundLogged) {
            return;
        }
        outboundLogged = true;
        int slots = 0;
        try {
            slots = GhostWireNative.patchedConnectSlots();
        } catch (UnsatisfiedLinkError error) {
            slots = 0;
        }
        logEvent(hooked && slots > 0
                ? "исходящие сокеты привязаны, слотов connect: " + slots
                : "не удалось привязать исходящие сокеты к сети");
    }

    private boolean pinProcess(Network network) {
        ConnectivityManager manager = connectivity();
        if (manager == null || network == null || Build.VERSION.SDK_INT < 23) {
            return false;
        }
        if (!manager.bindProcessToNetwork(network)) {
            return false;
        }
        if (SocksRelay.loopbackConnects()) {
            return true;
        }
        manager.bindProcessToNetwork(null);
        return false;
    }

    private void releaseProcessNetwork() {
        if (Build.VERSION.SDK_INT < 23) {
            return;
        }
        ConnectivityManager manager = connectivity();
        if (manager != null) {
            manager.bindProcessToNetwork(null);
        }
    }

    private void scheduleNetworkRestart() {
        main.removeCallbacks(networkRestart);
        main.postDelayed(networkRestart, NETWORK_RESTART_MS);
    }

    private String statsLine(int state, long[] stats) {
        String line = ServiceReport.statsLine(state, stats);
        if (stats != null && stats.length >= 12) {
            long delta = loggedErrors < 0 ? stats[6] : stats[6] - loggedErrors;
            loggedErrors = stats[6];
            line = line + " new=" + delta;
        }
        SocksRelay current;
        synchronized (proxyLock) {
            current = relay;
        }
        if (current != null) {
            line = line + " ipv6rewrites=" + current.rewritten();
        }
        try {
            line = line + " out=" + GhostWireNative.outboundConnects()
                    + " markfail=" + GhostWireNative.outboundMarkFailures();
        } catch (UnsatisfiedLinkError error) {
            return line;
        }
        return line;
    }

    private void recycleForNetwork() {
        if (stopRequested || fatal || !isEnabled(this)) {
            return;
        }
        NetSnap snap = readActive();
        if (!NetworkShift.usable(snap.transport, snap.validated)) {
            if (!restartDeferred) {
                restartDeferred = true;
                logEvent("перезапуск отложен: сети нет");
            }
            scheduleNetworkRestart();
            return;
        }
        restartDeferred = false;
        networkRestarting = true;
        try {
            if (!busy.compareAndSet(false, true)) {
                scheduleNetworkRestart();
                return;
            }
            try {
                logEvent("перезапуск из-за смены сети: " + snap.transport);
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

    private String addressFamilies() {
        ConnectivityManager manager = connectivity();
        if (manager == null || Build.VERSION.SDK_INT < 23) {
            return "";
        }
        Network network = manager.getActiveNetwork();
        if (network == null) {
            return "";
        }
        LinkProperties properties = manager.getLinkProperties(network);
        if (properties == null) {
            return "";
        }
        boolean ipv4 = false;
        boolean ipv6 = false;
        for (LinkAddress link : properties.getLinkAddresses()) {
            InetAddress address = link.getAddress();
            if (address.isLoopbackAddress() || address.isLinkLocalAddress()) {
                continue;
            }
            if (address instanceof Inet4Address) {
                ipv4 = true;
            } else if (address instanceof Inet6Address) {
                ipv6 = true;
            }
        }
        String nat64 = "нет";
        if (Build.VERSION.SDK_INT >= 30 && properties.getNat64Prefix() != null) {
            nat64 = "да";
        }
        return "ipv4=" + (ipv4 ? "да" : "нет") + " ipv6=" + (ipv6 ? "да" : "нет") + " nat64=" + nat64;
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
