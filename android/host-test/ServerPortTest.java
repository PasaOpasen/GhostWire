package com.momentics.ghostwire;

import java.nio.file.Files;
import java.nio.file.Path;

public final class ServerPortTest {
    public static void main(String[] args) throws Exception {
        String sample = "{\"note\":{\"port\":443},\"server\":{\"bind_address\":\"127.0.0.1\",\"port\":1080,\"max_connections\":4}}";
        String rewritten = ServerPort.rewrite(sample, 1081);
        ConfigGuard.Listen listen = ConfigGuard.requireLoopback(rewritten);
        expect(listen.port == 1081);
        expect("127.0.0.1".equals(listen.host));
        expect(rewritten.contains("\"port\":443"));
        expect(rewritten.contains("\"port\":1081"));
        expect(!rewritten.contains("\"port\":1080"));

        String spaced = "{ \"server\" : { \"port\" : 1080, \"bind_address\" : \"::1\" } }";
        String moved = ServerPort.rewrite(spaced, 1081);
        expect(ConfigGuard.requireLoopback(moved).port == 1081);
        expect(moved.contains("1081"));
        expect(!moved.contains("1080"));

        if (args.length > 0) {
            String real = Files.readString(Path.of(args[0]));
            ConfigGuard.Listen original = ConfigGuard.requireLoopback(real);
            String next = ServerPort.rewrite(real, 1081);
            ConfigGuard.Listen after = ConfigGuard.requireLoopback(next);
            expect(after.port == 1081);
            expect(original.host.equals(after.host));
            expect(real.length() != next.length() || !real.equals(next));
        }
        System.out.println("ServerPortTest: ok");
    }

    private static void expect(boolean condition) {
        if (!condition) {
            throw new AssertionError("server port");
        }
    }
}
