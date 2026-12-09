package com.momentics.ghostwire;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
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
import java.util.Arrays;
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
    private static final long WATCH_MS = 10000L;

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
        stopRequested = true;
        main.removeCallbacks(watchdog);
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
        if (busy.get()) {
            scheduleWatch();
            return;
        }
        int state = proxyState();
        if (state == ProxyState.ONLINE || state == ProxyState.DEGRADED) {
            restarts = 0;
            scheduleWatch();
            return;
        }
        if (restarts >= MAX_RESTARTS) {
            giveUp(getString(R.string.error_restart));
            return;
        }
        restarts++;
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
