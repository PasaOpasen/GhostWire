package com.momentics.ghostwire;

/**
 * Прокси можно слушать только на трёх точных именах loopback.
 * Другие записи вроде 127.0.0.2, восьмеричного 0127.0.0.1 или ::ffff:127.0.0.1
 * здесь запрещены: их легко перепутать с адресом всей сети.
 */
public final class LoopbackPolicy {
    private LoopbackPolicy() {
    }

    public static boolean isAllowed(String host, int port) {
        if (host == null || port < 1 || port > 65535) {
            return false;
        }
        return "127.0.0.1".equals(host)
                || "localhost".equalsIgnoreCase(host)
                || "::1".equals(host);
    }
}
