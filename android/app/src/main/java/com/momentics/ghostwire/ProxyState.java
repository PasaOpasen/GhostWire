package com.momentics.ghostwire;

/** Состояния прокси. Класс намеренно не грузит нативную библиотеку. */
public final class ProxyState {
    public static final int OFFLINE = 0;
    public static final int ONLINE = 1;
    public static final int DEGRADED = 2;

    private ProxyState() {
    }
}
