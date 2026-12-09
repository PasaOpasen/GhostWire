package com.momentics.ghostwire;

public final class ServiceReportTest {
    public static void main(String[] args) {
        String offline = ServiceReport.snapshot(ProxyState.OFFLINE, false, "", null);
        expect(offline.contains("OFFLINE"));
        expect(offline.contains("Автозапуск: нет"));
        expect(!offline.contains("config"));
        expect(!offline.contains("0.0.0.0"));

        long[] stats = new long[] {1, 2, 9, 1, 100, 80, 3, 4, 0, 15, 2, 4};
        String online = ServiceReport.snapshot(ProxyState.ONLINE, true, "сбой\nскрыт", stats);
        expect(online.contains("ONLINE"));
        expect(online.contains("Автозапуск: да"));
        expect(online.contains("Аптайм, с: 15"));
        expect(online.contains("Ошибки: 3"));
        expect(online.contains("Смены адреса: 4 / 4"));
        expect(online.contains("Ошибка: сбой скрыт"));
        expect(!online.contains("\nскрыт"));
        expect(!online.contains("config.json"));

        String line = ServiceReport.statsLine(ProxyState.DEGRADED, stats);
        expect(line.contains("state=DEGRADED"));
        expect(line.contains("uptime=15"));
        expect(line.contains("rx=100"));
        expect(!line.contains("config"));
        expect(ServiceReport.statsLine(ProxyState.OFFLINE, null).equals("state=OFFLINE"));
        System.out.println("ServiceReportTest: ok");
    }

    private static void expect(boolean condition) {
        if (!condition) {
            throw new AssertionError("service report mismatch");
        }
    }
}
