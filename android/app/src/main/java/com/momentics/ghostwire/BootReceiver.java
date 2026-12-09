package com.momentics.ghostwire;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * Поднимает прокси только если его уже включали и не нажимали «Остановить».
 * BOOT_COMPLETED и MY_PACKAGE_REPLACED шлёт только система.
 */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) {
            return;
        }
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return;
        }
        if (!GhostWireService.isEnabled(context)) {
            return;
        }
        Intent start = new Intent(context, GhostWireService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(start);
            } else {
                context.startService(start);
            }
        } catch (RuntimeException ignored) {
            // Система не дала старт из фона. Прокси включится со следующей кнопки «Запустить».
        }
    }
}
