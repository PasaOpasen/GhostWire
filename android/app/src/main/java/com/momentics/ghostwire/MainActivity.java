package com.momentics.ghostwire;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

public final class MainActivity extends Activity {
    private static final int REQUEST_NOTIFICATIONS = 1;

    private TextView statusView;
    private Button toggleButton;
    private Button connectButton;
    private GhostWireService service;
    private boolean bound;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((GhostWireService.LocalBinder) binder).getService();
            bound = true;
            refresh();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            service = null;
            bound = false;
            refresh();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        statusView = findViewById(R.id.status);
        toggleButton = findViewById(R.id.toggle);
        connectButton = findViewById(R.id.connect);
        Button batteryButton = findViewById(R.id.battery);

        toggleButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                if (service != null && service.proxyState() != ProxyState.OFFLINE) {
                    service.requestStop();
                    refresh();
                    return;
                }
                ensureNotificationsAndStart();
            }
        });

        connectButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                Intent intent = new Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("tg://socks?server=127.0.0.1&port=1080"));
                try {
                    startActivity(intent);
                } catch (ActivityNotFoundException error) {
                    statusView.setText(R.string.telegram_missing);
                }
            }
        });

        batteryButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                askBattery();
            }
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        bindService(new Intent(this, GhostWireService.class), connection, BIND_AUTO_CREATE);
    }

    @Override
    protected void onStop() {
        if (bound) {
            unbindService(connection);
            bound = false;
            service = null;
        }
        super.onStop();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_NOTIFICATIONS
                && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startProxyService();
        } else if (requestCode == REQUEST_NOTIFICATIONS) {
            statusView.setText(R.string.status_notifications);
        }
    }

    private void ensureNotificationsAndStart() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQUEST_NOTIFICATIONS);
            return;
        }
        startProxyService();
    }

    private void askBattery() {
        if (Build.VERSION.SDK_INT < 23) {
            return;
        }
        PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
        if (power != null && power.isIgnoringBatteryOptimizations(getPackageName())) {
            statusView.setText(R.string.battery_ok);
            return;
        }
        try {
            Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            intent.setData(Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (ActivityNotFoundException error) {
            statusView.setText(R.string.battery_manual);
        }
    }

    private void startProxyService() {
        Intent intent = new Intent(this, GhostWireService.class);
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(intent);
        } else {
            startService(intent);
        }
        statusView.postDelayed(new Runnable() {
            @Override
            public void run() {
                refresh();
            }
        }, 500);
    }

    private void refresh() {
        int state = service == null ? ProxyState.OFFLINE : service.proxyState();
        String error = service == null ? "" : service.lastError();
        if (state == ProxyState.ONLINE) {
            statusView.setText(R.string.status_online);
        } else if (state == ProxyState.DEGRADED) {
            statusView.setText(R.string.status_degraded);
        } else if (error != null && !error.isEmpty()) {
            statusView.setText(error);
        } else {
            statusView.setText(R.string.status_offline);
        }
        boolean running = state != ProxyState.OFFLINE;
        toggleButton.setText(running ? R.string.stop : R.string.start);
        connectButton.setEnabled(running);
    }
}
