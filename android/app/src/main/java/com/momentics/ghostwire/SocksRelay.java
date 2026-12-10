package com.momentics.ghostwire;

import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Слушает 127.0.0.1 и передаёт SOCKS5 движку, подменяя IPv6 дата-центров на IPv4. */
final class SocksRelay implements Closeable {
    static final String LOOPBACK = "127.0.0.1";

    private final int listenPort;
    private final int upstreamPort;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final Set<Socket> sockets = Collections.newSetFromMap(new ConcurrentHashMap<Socket, Boolean>());
    private ServerSocket server;
    private final AtomicInteger rewritten = new AtomicInteger();

    SocksRelay(int listenPort, int upstreamPort) {
        this.listenPort = listenPort;
        this.upstreamPort = upstreamPort;
    }

    int rewritten() {
        return rewritten.get();
    }

    static boolean loopbackConnects() {
        ServerSocket opened = null;
        Socket client = null;
        try {
            opened = new ServerSocket();
            opened.setReuseAddress(true);
            opened.bind(new InetSocketAddress(loopback(), 0));
            client = new Socket();
            client.connect(new InetSocketAddress(loopback(), opened.getLocalPort()), 1000);
            return true;
        } catch (IOException error) {
            return false;
        } finally {
            if (client != null) {
                closeQuietly(client);
            }
            if (opened != null) {
                try {
                    opened.close();
                } catch (IOException error) {
                    // пробный порт уже не нужен
                }
            }
        }
    }

    void start() throws IOException {
        ServerSocket opened = new ServerSocket();
        try {
            opened.setReuseAddress(true);
            opened.bind(new InetSocketAddress(loopback(), listenPort), 50);
        } catch (IOException error) {
            opened.close();
            throw error;
        }
        server = opened;
        pool.execute(new Runnable() {
            @Override
            public void run() {
                acceptLoop();
            }
        });
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        ServerSocket current = server;
        if (current != null) {
            try {
                current.close();
            } catch (IOException error) {
                // accept() разблокируется закрытием сокета
            }
        }
        for (Socket socket : sockets) {
            closeQuietly(socket);
        }
        pool.shutdownNow();
    }

    private void acceptLoop() {
        while (!closed.get()) {
            final Socket client;
            try {
                client = server.accept();
            } catch (IOException error) {
                return;
            }
            sockets.add(client);
            pool.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        handle(client);
                    } catch (IOException error) {
                        closeQuietly(client);
                    } finally {
                        sockets.remove(client);
                    }
                }
            });
        }
    }

    private void handle(Socket client) throws IOException {
        client.setTcpNoDelay(true);
        client.setSoTimeout(10000);
        InputStream input = client.getInputStream();
        OutputStream output = client.getOutputStream();
        byte[] methods = readMethods(input);
        if (!offersNoAuth(methods)) {
            output.write(new byte[] {5, (byte) 0xff});
            closeQuietly(client);
            return;
        }
        output.write(new byte[] {5, 0});
        byte[] header = readFully(input, 4);
        if (header[0] != 5 || header[1] != 1 || header[2] != 0) {
            refuse(output, 7);
            closeQuietly(client);
            return;
        }
        byte[] address = readAddress(input, header[3]);
        byte[] port = readFully(input, 2);
        Target forwarded = forwardAddress(header[3], address);
        if (forwarded == null) {
            refuse(output, 2);
            closeQuietly(client);
            return;
        }
        Socket upstream = new Socket();
        sockets.add(upstream);
        try {
            upstream.setTcpNoDelay(true);
            upstream.connect(new InetSocketAddress(loopback(), upstreamPort), 5000);
            upstream.setSoTimeout(10000);
            OutputStream upOut = upstream.getOutputStream();
            InputStream upIn = upstream.getInputStream();
            upOut.write(new byte[] {5, 1, 0});
            if (!replyOk(readFully(upIn, 2))) {
                refuse(output, 1);
                return;
            }
            upOut.write(request(forwarded.atyp, forwarded.address, port));
            byte[] reply = readReply(upIn);
            output.write(reply);
            if (reply.length < 2 || reply[1] != 0) {
                return;
            }
            client.setSoTimeout(0);
            upstream.setSoTimeout(0);
            CountDownLatch done = new CountDownLatch(2);
            pump(done, input, upOut, upstream);
            pump(done, upIn, output, client);
            done.await();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        } finally {
            sockets.remove(upstream);
            closeQuietly(upstream);
            closeQuietly(client);
        }
    }

    private Target forwardAddress(byte atyp, byte[] address) {
        if (atyp == 1 && address.length == 4) {
            return new Target((byte) 1, address);
        }
        if (atyp == 3) {
            return new Target((byte) 3, address);
        }
        if (atyp == 4 && address.length == 16) {
            byte[] ipv4 = DcAddressMap.ipv4For(address);
            if (ipv4 == null) {
                return null;
            }
            rewritten.incrementAndGet();
            return new Target((byte) 1, ipv4);
        }
        return null;
    }

    private static final class Target {
        final byte atyp;
        final byte[] address;

        Target(byte atyp, byte[] address) {
            this.atyp = atyp;
            this.address = address;
        }
    }

    private static byte[] request(byte atyp, byte[] address, byte[] port) {
        byte[] out = new byte[4 + address.length + port.length];
        out[0] = 5;
        out[1] = 1;
        out[2] = 0;
        out[3] = atyp;
        System.arraycopy(address, 0, out, 4, address.length);
        System.arraycopy(port, 0, out, 4 + address.length, port.length);
        return out;
    }

    private static byte[] readAddress(InputStream input, byte atyp) throws IOException {
        if (atyp == 1) {
            return readFully(input, 4);
        }
        if (atyp == 4) {
            return readFully(input, 16);
        }
        if (atyp == 3) {
            int length = readFully(input, 1)[0] & 0xff;
            if (length == 0) {
                throw new EOFException();
            }
            byte[] name = readFully(input, length);
            byte[] out = new byte[length + 1];
            out[0] = (byte) length;
            System.arraycopy(name, 0, out, 1, length);
            return out;
        }
        throw new EOFException();
    }

    private static byte[] readReply(InputStream input) throws IOException {
        byte[] header = readFully(input, 4);
        byte[] address = readAddress(input, header[3]);
        byte[] port = readFully(input, 2);
        if (header[3] == 3) {
            byte[] out = new byte[4 + address.length + 2];
            System.arraycopy(header, 0, out, 0, 4);
            System.arraycopy(address, 0, out, 4, address.length);
            System.arraycopy(port, 0, out, 4 + address.length, 2);
            return out;
        }
        byte[] raw = new byte[header[3] == 4 ? 16 : 4];
        if (address.length != raw.length) {
            throw new EOFException();
        }
        byte[] out = new byte[4 + raw.length + 2];
        System.arraycopy(header, 0, out, 0, 4);
        System.arraycopy(address, 0, out, 4, raw.length);
        System.arraycopy(port, 0, out, 4 + raw.length, 2);
        return out;
    }

    private void pump(final CountDownLatch done, final InputStream input, final OutputStream output, final Socket peer) {
        pool.execute(new Runnable() {
            @Override
            public void run() {
                byte[] buffer = new byte[8192];
                try {
                    int read;
                    while ((read = input.read(buffer)) >= 0) {
                        if (read == 0) {
                            continue;
                        }
                        output.write(buffer, 0, read);
                        output.flush();
                    }
                } catch (IOException error) {
                    // соседняя сторона закроет сокет
                } finally {
                    try {
                        peer.shutdownOutput();
                    } catch (IOException error) {
                        closeQuietly(peer);
                    }
                    done.countDown();
                }
            }
        });
    }

    private static void refuse(OutputStream output, int code) throws IOException {
        output.write(new byte[] {5, (byte) code, 0, 1, 0, 0, 0, 0, 0, 0});
    }

    private static boolean replyOk(byte[] reply) {
        return reply.length == 2 && reply[0] == 5 && reply[1] == 0;
    }

    private static byte[] readMethods(InputStream input) throws IOException {
        byte[] head = readFully(input, 2);
        if (head[0] != 5) {
            throw new EOFException();
        }
        int count = head[1] & 0xff;
        if (count == 0) {
            throw new EOFException();
        }
        return readFully(input, count);
    }

    private static boolean offersNoAuth(byte[] methods) {
        for (byte method : methods) {
            if (method == 0) {
                return true;
            }
        }
        return false;
    }

    private static byte[] readFully(InputStream input, int length) throws IOException {
        byte[] buffer = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = input.read(buffer, offset, length - offset);
            if (read < 0) {
                throw new EOFException();
            }
            offset += read;
        }
        return buffer;
    }

    private static InetAddress loopback() throws IOException {
        return InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException error) {
            // уже закрыт
        }
    }
}
