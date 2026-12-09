package com.momentics.ghostwire;

public final class DcAddressMapTest {
    public static void main(String[] args) {
        expect(bytes(DcAddressMap.ipv4For(v6(0x20, 0x01, 0x0b, 0x28, 0xf2, 0x3d, 0xf0, 0x01, 0, 0, 0, 0, 0, 0, 0, 0x0a)),
                149, 154, 175, 50));
        expect(bytes(DcAddressMap.ipv4For(v6(0x20, 0x01, 0x06, 0x7c, 0x04, 0xe8, 0xf0, 0x02, 0, 0, 0, 0, 0, 0, 0, 0x0a)),
                149, 154, 167, 51));
        expect(bytes(DcAddressMap.ipv4For(v6(0x20, 0x01, 0x0b, 0x28, 0xf2, 0x3d, 0xf0, 0x03, 0, 0, 0, 0, 0, 0, 0, 0x0a)),
                149, 154, 175, 100));
        expect(bytes(DcAddressMap.ipv4For(v6(0x20, 0x01, 0x06, 0x7c, 0x04, 0xe8, 0xf0, 0x04, 0, 0, 0, 0, 0, 0, 0, 0x0a)),
                149, 154, 167, 91));
        expect(bytes(DcAddressMap.ipv4For(v6(0x20, 0x01, 0x0b, 0x28, 0xf2, 0x3f, 0xf0, 0x05, 0, 0, 0, 0, 0, 0, 0, 0x0a)),
                149, 154, 171, 5));
        expect(DcAddressMap.ipv4For(v6(0x20, 0x01, 0x0d, 0xb8, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 1)) == null);
        byte[] mapped = v6(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xff, 0xff, 149, 154, 175, 50);
        expect(bytes(DcAddressMap.ipv4For(mapped), 149, 154, 175, 50));
        System.out.println("DcAddressMapTest: ok");
    }

    private static byte[] v6(int... values) {
        byte[] out = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            out[i] = (byte) values[i];
        }
        return out;
    }

    private static boolean bytes(byte[] actual, int a, int b, int c, int d) {
        return actual != null && actual.length == 4
                && (actual[0] & 0xff) == a
                && (actual[1] & 0xff) == b
                && (actual[2] & 0xff) == c
                && (actual[3] & 0xff) == d;
    }

    private static void expect(boolean condition) {
        if (!condition) {
            throw new AssertionError("dc address");
        }
    }
}
