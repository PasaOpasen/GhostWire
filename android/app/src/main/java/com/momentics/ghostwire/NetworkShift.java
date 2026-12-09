package com.momentics.ghostwire;

/** Решает, нужно ли поднимать прокси заново после смены активной сети. */
final class NetworkShift {
    final String remembered;
    final boolean seen;
    final String announce;
    final boolean restart;

    private NetworkShift(String remembered, boolean seen, String announce, boolean restart) {
        this.remembered = remembered;
        this.seen = seen;
        this.announce = announce;
        this.restart = restart;
    }

    static NetworkShift observe(String remembered, boolean seen, String active, boolean validated) {
        if (active == null || active.isEmpty()) {
            active = "нет сети";
        }
        if (!validated || "нет сети".equals(active)) {
            String announce = "нет сети".equals(active) ? active : active + ", ждём интернет";
            return new NetworkShift(remembered, seen, announce, false);
        }
        if (!seen) {
            return new NetworkShift(active, true, active, false);
        }
        return new NetworkShift(active, true, active, !active.equals(remembered));
    }

    static boolean usable(String active, boolean validated) {
        return validated && active != null && !active.isEmpty() && !"нет сети".equals(active);
    }
}
