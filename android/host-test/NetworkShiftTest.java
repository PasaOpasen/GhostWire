package com.momentics.ghostwire;

public final class NetworkShiftTest {
    public static void main(String[] args) {
        NetworkShift first = NetworkShift.observe("", false, "wifi", true);
        expect(!first.restart);
        expect(first.seen);
        expect("wifi".equals(first.remembered));
        expect("wifi".equals(first.announce));

        NetworkShift same = NetworkShift.observe(first.remembered, first.seen, "wifi", true);
        expect(!same.restart);

        NetworkShift vpn = NetworkShift.observe(same.remembered, same.seen, "vpn", true);
        expect(vpn.restart);
        expect("vpn".equals(vpn.remembered));

        NetworkShift waiting = NetworkShift.observe("wifi", true, "cellular", false);
        expect(!waiting.restart);
        expect("wifi".equals(waiting.remembered));
        expect("cellular, ждём интернет".equals(waiting.announce));

        NetworkShift mobile = NetworkShift.observe(waiting.remembered, waiting.seen, "cellular", true);
        expect(mobile.restart);
        expect("cellular".equals(mobile.remembered));

        NetworkShift offline = NetworkShift.observe(mobile.remembered, mobile.seen, "нет сети", false);
        expect(!offline.restart);
        expect("cellular".equals(offline.remembered));
        expect("нет сети".equals(offline.announce));

        NetworkShift back = NetworkShift.observe(offline.remembered, offline.seen, "wifi", true);
        expect(back.restart);

        NetworkShift blink = NetworkShift.observe("wifi", true, "wifi", false);
        expect(!blink.restart);
        expect("wifi".equals(blink.remembered));
        NetworkShift restored = NetworkShift.observe(blink.remembered, blink.seen, "wifi", true);
        expect(!restored.restart);
        expect(NetworkShift.usable("cellular", true));
        expect(!NetworkShift.usable("cellular", false));
        expect(!NetworkShift.usable("нет сети", false));
        expect(!NetworkShift.usable("нет сети", true));

        System.out.println("NetworkShiftTest: ok");
    }

    private static void expect(boolean condition) {
        if (!condition) {
            throw new AssertionError("network shift");
        }
    }
}
