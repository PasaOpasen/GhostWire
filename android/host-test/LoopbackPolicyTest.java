package com.momentics.ghostwire;

public final class LoopbackPolicyTest {
    public static void main(String[] args) {
        allow("127.0.0.1", 1080);
        allow("localhost", 1080);
        allow("LOCALHOST", 1);
        allow("::1", 65535);

        deny("0.0.0.0", 1080);
        deny("::", 1080);
        deny("[::1]", 1080);
        deny("::ffff:127.0.0.1", 1080);
        deny("0:0:0:0:0:0:0:1", 1080);
        deny("127.0.0.2", 1080);
        deny("127.1", 1080);
        deny("127.0.0.1.", 1080);
        deny("127.0.0.01", 1080);
        deny("0127.0.0.1", 1080);
        deny("2130706433", 1080);
        deny("0x7f000001", 1080);
        deny("127.0.0.1%lo", 1080);
        deny(" 127.0.0.1", 1080);
        deny("127.0.0.1 ", 1080);
        deny("127.0.0.1\n", 1080);
        deny("localhost.", 1080);
        deny("localhost.localdomain", 1080);
        deny("127.0.0.1.example.com", 1080);
        deny("evil.example", 1080);
        deny("10.0.0.1", 1080);
        deny("172.16.0.1", 1080);
        deny("192.168.1.10", 1080);
        deny("169.254.1.1", 1080);
        deny("8.8.8.8", 1080);
        deny("255.255.255.255", 1080);
        deny("", 1080);
        deny(null, 1080);
        deny("127.0.0.1", 0);
        deny("127.0.0.1", -1);
        deny("127.0.0.1", 65536);
        System.out.println("LoopbackPolicyTest: ok");
    }

    private static void allow(String host, int port) {
        if (!LoopbackPolicy.isAllowed(host, port)) {
            throw new AssertionError("loopback address was rejected");
        }
    }

    private static void deny(String host, int port) {
        if (LoopbackPolicy.isAllowed(host, port)) {
            throw new AssertionError("non-loopback address was accepted");
        }
    }
}
