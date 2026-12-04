package ir.motioncam;

/** Standard Base64 encoding without a dependency on API 26. */
final class CompatBase64 {
    private static final char[] ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();
    static String encode(byte[] bytes) {
        StringBuilder out = new StringBuilder((bytes.length + 2) / 3 * 4);
        for (int i = 0; i < bytes.length; i += 3) {
            int n = (bytes[i] & 255) << 16;
            if (i + 1 < bytes.length) n |= (bytes[i + 1] & 255) << 8;
            if (i + 2 < bytes.length) n |= bytes[i + 2] & 255;
            out.append(ALPHABET[n >>> 18]).append(ALPHABET[(n >>> 12) & 63]);
            out.append(i + 1 < bytes.length ? ALPHABET[(n >>> 6) & 63] : '=');
            out.append(i + 2 < bytes.length ? ALPHABET[n & 63] : '=');
        }
        return out.toString();
    }
    static byte[] decode(String value) {
        if (value.length() % 4 != 0) throw new IllegalArgumentException("Invalid Base64");
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        for (int i = 0; i < value.length(); i += 4) {
            int a = digit(value.charAt(i)), b = digit(value.charAt(i + 1));
            char c = value.charAt(i + 2), d = value.charAt(i + 3);
            if (c == '=' && d != '=' || (c == '=' || d == '=') && i + 4 != value.length()) throw new IllegalArgumentException("Invalid Base64 padding");
            int n = a << 18 | b << 12 | (c == '=' ? 0 : digit(c) << 6) | (d == '=' ? 0 : digit(d));
            out.write(n >>> 16); if (c != '=') out.write(n >>> 8); if (d != '=') out.write(n);
        }
        return out.toByteArray();
    }
    private static int digit(char c) {
        if (c >= 'A' && c <= 'Z') return c - 'A';
        if (c >= 'a' && c <= 'z') return c - 'a' + 26;
        if (c >= '0' && c <= '9') return c - '0' + 52;
        if (c == '+') return 62; if (c == '/') return 63;
        throw new IllegalArgumentException("Invalid Base64");
    }
}
