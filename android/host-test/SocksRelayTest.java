package com.momentics.ghostwire;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.atomic.AtomicReference;

public final class SocksRelayTest {
    public static void main(String[] args) throws Exception {
        InetAddress loop = InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
        try (ServerSocket upstream = new ServerSocket()) {
            upstream.setReuseAddress(true);
            upstream.bind(new InetSocketAddress(loop, 0));
            AtomicReference<byte[]> seen = new AtomicReference<>();
            Thread accept = new Thread(() -> capture(upstream, seen));
            accept.start();
            SocksRelay relay = new SocksRelay(freePort(loop), upstream.getLocalPort());
            relay.start();
            try (Socket client = new Socket()) {
                client.connect(new InetSocketAddress(loop, relayListen(relay)), 2000);
                client.setSoTimeout(2000);
                OutputStream out = client.getOutputStream();
                InputStream in = client.getInputStream();
                out.write(new byte[] {5, 1, 0});
                readExact(in, 2);
                byte[] request = new byte[4 + 16 + 2];
                request[0] = 5;
                request[1] = 1;
                request[3] = 4;
                byte[] ipv6 = new byte[] {
                        0x20, 0x01, 0x0b, 0x28, (byte) 0xf2, 0x3f, (byte) 0xf0, 0x05,
                        0, 0, 0, 0, 0, 0, 0, 0x0a
                };
                System.arraycopy(ipv6, 0, request, 4, 16);
                request[20] = 0x01;
                request[21] = (byte) 0xbb;
                out.write(request);
                byte[] reply = readExact(in, 10);
                expect(reply[1] == 0);
            }
            accept.join(3000);
            byte[] got = seen.get();
            expect(got != null && got.length == 4);
            expect((got[0] & 0xff) == 149 && (got[1] & 0xff) == 154 && (got[2] & 0xff) == 171 && (got[3] & 0xff) == 5);
            expect(relay.rewritten() == 1);
            relay.close();
        }

        try (ServerSocket upstream = new ServerSocket()) {
            upstream.setReuseAddress(true);
            upstream.bind(new InetSocketAddress(loop, 0));
            upstream.setSoTimeout(500);
            SocksRelay relay = new SocksRelay(freePort(loop), upstream.getLocalPort());
            relay.start();
            try (Socket client = new Socket()) {
                client.connect(new InetSocketAddress(loop, relayListen(relay)), 2000);
                client.setSoTimeout(2000);
                client.getOutputStream().write(new byte[] {5, 1, 0});
                readExact(client.getInputStream(), 2);
                byte[] request = new byte[4 + 16 + 2];
                request[0] = 5;
                request[1] = 1;
                request[3] = 4;
                request[4] = 0x20;
                request[5] = 0x01;
                request[6] = 0x0d;
                request[7] = (byte) 0xb8;
                client.getOutputStream().write(request);
                byte[] reply = readExact(client.getInputStream(), 10);
                expect(reply[1] == 2);
            }
            boolean accepted = false;
            try {
                Socket extra = upstream.accept();
                extra.close();
                accepted = true;
            } catch (java.net.SocketTimeoutException error) {
                accepted = false;
            }
            expect(!accepted);
            expect(relay.rewritten() == 0);
            relay.close();
        }
        System.out.println("SocksRelayTest: ok");
    }

    private static void capture(ServerSocket upstream, AtomicReference<byte[]> seen) {
        try (Socket socket = upstream.accept()) {
            socket.setSoTimeout(2000);
            InputStream in = socket.getInputStream();
            readExact(in, 3);
            socket.getOutputStream().write(new byte[] {5, 0});
            byte[] head = readExact(in, 4);
            byte[] address = readExact(in, head[3] == 1 ? 4 : 16);
            readExact(in, 2);
            seen.set(address);
            socket.getOutputStream().write(new byte[] {5, 0, 0, 1, 0, 0, 0, 0, 0, 0});
            socket.getOutputStream().flush();
            while (in.read() >= 0) {
                // ждём закрытия клиента
            }
        } catch (Exception error) {
            seen.compareAndSet(null, new byte[0]);
        }
    }

    private static int freePort(InetAddress loop) throws Exception {
        try (ServerSocket socket = new ServerSocket()) {
            socket.bind(new InetSocketAddress(loop, 0));
            return socket.getLocalPort();
        }
    }

    private static int relayListen(SocksRelay relay) throws Exception {
        java.lang.reflect.Field field = SocksRelay.class.getDeclaredField("server");
        field.setAccessible(true);
        ServerSocket socket = (ServerSocket) field.get(relay);
        return socket.getLocalPort();
    }

    private static byte[] readExact(InputStream input, int length) throws Exception {
        byte[] buffer = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = input.read(buffer, offset, length - offset);
            if (read < 0) {
                throw new java.io.EOFException();
            }
            offset += read;
        }
        return buffer;
    }

    private static void expect(boolean condition) {
        if (!condition) {
            throw new AssertionError("socks relay");
        }
    }
}
