package com.momentics.ghostwire;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

public final class MainActivity extends Activity {
    private static final int REQUEST_NOTIFICATIONS = 1;
    private static final int REQUEST_EXPORT = 2;
    private static final String PREFS = "ghostwire_ui";
    private static final String KEY_SEEN_VERSION = "lastSeenVersion";

    private TextView statusView;
    private TextView logView;
    private Button toggleButton;
    private Button connectButton;
    private GhostWireService service;
    private boolean bound;
    private String pendingExport = "";
    private String appVersion = "";
    private String changelogText = "";

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            refresh();
            logView.postDelayed(this, 2000);
        }
    };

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
        logView = findViewById(R.id.log);
        toggleButton = findViewById(R.id.toggle);
        connectButton = findViewById(R.id.connect);
        Button batteryButton = findViewById(R.id.battery);
        Button exportButton = findViewById(R.id.export_log);
        Button repositoryButton = findViewById(R.id.repository);
        Button latestReleaseButton = findViewById(R.id.latest_release);
        TextView versionView = findViewById(R.id.version);

        appVersion = readAppVersion();
        changelogText = AppDocs.changelog(this);
        versionView.setText(getString(R.string.version_label, appVersion));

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

        exportButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                exportLog();
            }
        });

        repositoryButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                openUrl(AppDocs.REPOSITORY_URL);
            }
        });

        latestReleaseButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                openUrl(AppDocs.LATEST_RELEASE_URL);
            }
        });

        versionView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                showChangelog(false);
            }
        });

        if (shouldShowUpdatedChangelog()) {
            showChangelog(true);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        bindService(new Intent(this, GhostWireService.class), connection, BIND_AUTO_CREATE);
        logView.removeCallbacks(poll);
        logView.post(poll);
    }

    @Override
    protected void onStop() {
        logView.removeCallbacks(poll);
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

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_EXPORT || resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        String text = pendingExport;
        pendingExport = "";
        try (OutputStream output = getContentResolver().openOutputStream(data.getData())) {
            if (output == null) {
                statusView.setText(R.string.log_export_failed);
                return;
            }
            output.write(text.getBytes(StandardCharsets.UTF_8));
            statusView.setText(R.string.log_exported);
        } catch (IOException error) {
            statusView.setText(R.string.log_export_failed);
        }
    }

    private void exportLog() {
        pendingExport = service == null ? getString(R.string.log_unavailable) : service.exportText();
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_TITLE, "ghostwire-log.txt");
        try {
            startActivityForResult(intent, REQUEST_EXPORT);
        } catch (ActivityNotFoundException error) {
            statusView.setText(R.string.log_export_failed);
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
        if (state == ProxyState.ONLINE && service.tunnelSilent()) {
            statusView.setText(R.string.status_tunnel_down);
        } else if (state == ProxyState.ONLINE) {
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
        String journal = service == null ? getString(R.string.log_unavailable) : service.exportText();
        if (!journal.equals(logView.getText().toString())) {
            logView.setText(journal);
        }
    }

    private String readAppVersion() {
        try {
            String version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            return version == null ? "" : version;
        } catch (PackageManager.NameNotFoundException error) {
            return "";
        }
    }

    private SharedPreferences uiPrefs() {
        return getSharedPreferences(PREFS, MODE_PRIVATE);
    }

    private boolean shouldShowUpdatedChangelog() {
        return !changelogText.isEmpty()
                && !appVersion.isEmpty()
                && !appVersion.equals(uiPrefs().getString(KEY_SEEN_VERSION, ""));
    }

    private void showChangelog(final boolean markSeen) {
        if (changelogText.isEmpty()) {
            statusView.setText(R.string.changelog_missing);
            return;
        }
        TextView text = new TextView(this);
        int padding = (int) (16 * getResources().getDisplayMetrics().density);
        text.setPadding(padding, padding, padding, padding);
        text.setText(changelogText);
        text.setTextIsSelectable(true);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(text);
        new AlertDialog.Builder(this)
                .setTitle(R.string.changelog_title)
                .setView(scroll)
                .setPositiveButton(R.string.changelog_close, null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override
                    public void onDismiss(DialogInterface dialog) {
                        if (markSeen && !appVersion.isEmpty()) {
                            uiPrefs().edit().putString(KEY_SEEN_VERSION, appVersion).apply();
                        }
                    }
                })
                .show();
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException error) {
            statusView.setText(R.string.browser_missing);
        }
    }
}
