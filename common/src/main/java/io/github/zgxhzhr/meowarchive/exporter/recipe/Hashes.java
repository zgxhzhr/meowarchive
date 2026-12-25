package io.github.zgxhzhr.meowarchive.exporter.recipe;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 稳定哈希工具。背景键、变体哈希、配方回退 id 都用它。
 */
public final class Hashes {
    private Hashes() {
    }

    public static String sha256Hex(byte[] data) {
        if (data == null) {
            return "";
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return toHex(digest.digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static String sha256Hex(String text) {
        return sha256Hex(text == null
                ? new byte[0] : text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
