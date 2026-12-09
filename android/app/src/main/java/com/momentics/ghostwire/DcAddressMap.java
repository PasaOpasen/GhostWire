package com.momentics.ghostwire;

/**
 * IPv6-адреса дата-центров Telegram, которые клиент подставляет на мобильной сети.
 * Движок их не принимает, поэтому они становятся теми же IPv4, что клиент шлёт с Wi-Fi.
 */
final class DcAddressMap {
    private static final byte[][] PREFIXES = {
            {0x20, 0x01, 0x0b, 0x28, (byte) 0xf2, 0x3d},
            {0x20, 0x01, 0x0b, 0x28, (byte) 0xf2, 0x3f},
            {0x20, 0x01, 0x0b, 0x28, (byte) 0xf2, 0x3c},
            {0x20, 0x01, 0x0b, 0x28, (byte) 0xf2, 0x3e},
            {0x20, 0x01, 0x06, 0x7c, 0x04, (byte) 0xe8},
    };
    private static final byte[][] IPV4 = {
            null,
            { (byte) 149, (byte) 154, (byte) 175, 50 },
            { (byte) 149, (byte) 154, (byte) 167, 51 },
            { (byte) 149, (byte) 154, (byte) 175, 100 },
            { (byte) 149, (byte) 154, (byte) 167, 91 },
            { (byte) 149, (byte) 154, (byte) 171, 5 },
    };

    private DcAddressMap() {
    }

    static byte[] ipv4For(byte[] ipv6) {
        if (ipv6 == null || ipv6.length != 16) {
            return null;
        }
        if (isMappedIpv4(ipv6)) {
            byte[] ipv4 = new byte[4];
            System.arraycopy(ipv6, 12, ipv4, 0, 4);
            return ipv4;
        }
        int dc = datacenter(ipv6);
        if (dc < 1 || dc > 5) {
            return null;
        }
        return IPV4[dc].clone();
    }

    private static boolean isMappedIpv4(byte[] ipv6) {
        for (int i = 0; i < 10; i++) {
            if (ipv6[i] != 0) {
                return false;
            }
        }
        return ipv6[10] == (byte) 0xff && ipv6[11] == (byte) 0xff;
    }

    private static int datacenter(byte[] ipv6) {
        boolean known = false;
        for (byte[] prefix : PREFIXES) {
            boolean match = true;
            for (int i = 0; i < prefix.length; i++) {
                if (ipv6[i] != prefix[i]) {
                    match = false;
                    break;
                }
            }
            if (match) {
                known = true;
                break;
            }
        }
        if (!known) {
            return 0;
        }
        int hextet = ((ipv6[6] & 0xff) << 8) | (ipv6[7] & 0xff);
        if (hextet < 0xf001 || hextet > 0xf005) {
            return 0;
        }
        return hextet - 0xf000;
    }
}
