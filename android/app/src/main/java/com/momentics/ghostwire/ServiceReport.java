package com.momentics.ghostwire;

/** Текст состояния прокси. Сюда не попадает путь или содержимое config.json. */
public final class ServiceReport {
    private ServiceReport() {
    }

    public static String stateName(int state) {
        if (state == ProxyState.ONLINE) {
            return "ONLINE";
        }
        if (state == ProxyState.DEGRADED) {
            return "DEGRADED";
        }
        if (state == ProxyState.OFFLINE) {
            return "OFFLINE";
        }
        return "UNKNOWN";
    }

    public static String snapshot(int state, boolean enabled, String error, long[] stats) {
        StringBuilder out = new StringBuilder();
        out.append("Состояние: ").append(stateName(state)).append('\n');
        out.append("Автозапуск: ").append(enabled ? "да" : "нет").append('\n');
        if (error != null && !error.isEmpty()) {
            out.append("Ошибка: ").append(error.replace('\n', ' ').replace('\r', ' ')).append('\n');
        }
        if (stats == null || stats.length < 12 || state == ProxyState.OFFLINE) {
            return out.toString();
        }
        out.append("Движок: ").append(stats[0] != 0 ? "работает" : "остановлен").append('\n');
        out.append("Аптайм, с: ").append(stats[9]).append('\n');
        out.append("Активные: ").append(stats[1])
                .append(", websocket: ").append(stats[3])
                .append(", всего: ").append(stats[2])
                .append(", пик: ").append(stats[10])
                .append('\n');
        out.append("Принято, байт: ").append(stats[4]).append('\n');
        out.append("Отправлено, байт: ").append(stats[5]).append('\n');
        out.append("Ошибки: ").append(stats[6]).append('\n');
        out.append("Смены адреса: ").append(stats[7]).append(" / ").append(stats[11]).append('\n');
        if (tunnelSilent(stats)) {
            out.append("Туннель: молчит, через сеть байты не идут").append('\n');
        }
        return out.toString();
    }

    public static boolean tunnelSilent(long[] stats) {
        return stats != null
                && stats.length >= 12
                && stats[9] >= 8
                && stats[3] == 0
                && stats[4] == 0
                && stats[5] == 0
                && stats[6] >= 20;
    }

    public static String statsLine(int state, long[] stats) {
        if (stats == null || stats.length < 12) {
            return "state=" + stateName(state);
        }
        return "state=" + stateName(state)
                + " uptime=" + stats[9]
                + " socks=" + stats[1]
                + " ws=" + stats[3]
                + " rx=" + stats[4]
                + " tx=" + stats[5]
                + " errors=" + stats[6]
                + " rotations=" + stats[7] + "/" + stats[11];
    }
}
