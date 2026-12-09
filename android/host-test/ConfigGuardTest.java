package com.momentics.ghostwire;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

public final class ConfigGuardTest {
    public static void main(String[] args) throws Exception {
        accept("{\"server\":{\"bind_address\":\"127.0.0.1\",\"port\":1080}}", "127.0.0.1", 1080);
        accept("{\"server\":{\"bind_address\":\"::1\",\"port\":1}}", "::1", 1);
        accept("{\"server\":{\"bind_address\":\"LocalHost\",\"port\":65535}}", "LocalHost", 65535);
        accept("{\"server\":{\"bind_address\":\"\\u0031\\u0032\\u0037.0.0.1\",\"port\":1080}}", "127.0.0.1", 1080);
        accept("{\"note\":\"bind_address\",\"server\":{\"port\":1080,\"bind_address\":\"127.0.0.1\"},\"n\":[1,true,null]}",
                "127.0.0.1", 1080);
        accept("{\"server\":{\"bind_address\":\"127.0.0.1\",\"port\":1080,\"max_connections\":10}}",
                "127.0.0.1", 1080);
        accept("{\"server\":{\"bind_address\":\"127.0.0.1\",\"port\":1080},\"note\":\"0.0.0.0 is not the bind\"}",
                "127.0.0.1", 1080);

        reject("{\"server\":{\"bind_address\":\"0.0.0.0\",\"port\":1080}}");
        reject("{\"server\":{\"bind_address\":\"8.8.8.8\",\"port\":1080}}");
        reject("{\"server\":{\"bind_address\":\"\\u0030.0.0.0\",\"port\":1080}}");
        reject("{\"server\":{\"bind_address\":\"127.0.0.1\",\"port\":1080}}{\"server\":{\"bind_address\":\"0.0.0.0\",\"port\":80}}");
        reject("{\"server\":{\"bind_address\":\"127.0.0.1\",\"bind_address\":\"0.0.0.0\",\"port\":1080}}");
        reject("{\"server\":{\"bind_address\":\"127.0.0.1\",\"port\":1080},\"server\":{\"bind_address\":\"127.0.0.1\",\"port\":1080}}");
        reject("{\"bind_address\":\"0.0.0.0\",\"server\":{\"bind_address\":\"127.0.0.1\",\"port\":1080}}");
        reject("{\"bind_address\":\"127.0.0.1\",\"server\":{\"port\":1080}}");
        reject("{\"server\":{\"bind_address\":\"127.0.0.1\",\"port\":1080.0}}");
        reject("{\"server\":{\"bind_address\":\"127.0.0.1\",\"port\":1e3}}");
        reject("{\"server\":{\"bind_address\":\"127.0.0.1\",\"port\":01080}}");
        reject("{\"server\":{\"bind_address\":\"127.0.0.1\",\"port\":0}}");
        reject("{\"server\":{\"bind_address\":\"127.0.0.1\",\"port\":-1}}");
        reject("{\"server\":{\"bind_address\":\"127.0.0.1\"}}");
        reject("{\"server\":[{\"bind_address\":\"127.0.0.1\",\"port\":1080}]}");
        reject("[{\"server\":{\"bind_address\":\"127.0.0.1\",\"port\":1080}}]");
        reject("{\"server\":{\"bind_address\":\"127.0.0.1\",\"port\":1080}} trailing");
        reject("{\"server\":{\"bind_\\u0061ddress\":\"0.0.0.0\",\"port\":1080}}");
        reject("{\"server\":{\"bind_address\":\"127.0.0.1\",\"bind_\\u0061ddress\":\"0.0.0.0\",\"port\":1080}}");
        reject("{\"server\":{\"bind_address\":\"127.0.0.1 \",\"port\":1080}}");
        reject("{\"server\":{\"bind_address\":\"::ffff:127.0.0.1\",\"port\":1080}}");
        reject("");
        reject("null");

        if (args.length == 1) {
            byte[] bytes = Files.readAllBytes(Paths.get(args[0]));
            ConfigGuard.Listen listen = ConfigGuard.requireLoopback(new String(bytes, StandardCharsets.UTF_8));
            if (!LoopbackPolicy.isAllowed(listen.host, listen.port) || listen.port != 1080) {
                throw new AssertionError("installed config is not the expected loopback listener");
            }
        }
        System.out.println("ConfigGuardTest: ok");
    }

    private static void accept(String json, String host, int port) {
        ConfigGuard.Listen listen = ConfigGuard.requireLoopback(json);
        if (!host.equals(listen.host) || port != listen.port) {
            throw new AssertionError("accepted config did not keep the loopback listener");
        }
    }

    private static void reject(String json) {
        try {
            ConfigGuard.requireLoopback(json);
        } catch (IllegalArgumentException error) {
            String message = error.getMessage();
            if (!ConfigGuard.REJECTED.equals(message) && !ConfigGuard.NOT_LOOPBACK.equals(message)) {
                throw new AssertionError("rejection leaked parser details");
            }
            if (message.contains("0.0.0.0") || message.contains("8.8.8.8") || message.contains("bind_address")) {
                throw new AssertionError("rejection leaked a bind address");
            }
            return;
        }
        throw new AssertionError("unsafe config was accepted");
    }
}
