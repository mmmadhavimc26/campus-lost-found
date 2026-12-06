package edu.campus.lostfound;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.qrcode.QRCodeWriter;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.imageio.ImageIO;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class AdminMfa {
    private final SecureRandom random = new SecureRandom();
    private final SecretKeySpec encryptionKey;

    AdminMfa(@Value("${app.admin.mfa-key}") String key) {
        if (key.isBlank()) {
            encryptionKey = null;
            return;
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(key);
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("ADMIN_MFA_KEY must be a Base64-encoded 32-byte key.");
        }
        if (decoded.length != 32) throw new IllegalStateException("ADMIN_MFA_KEY must contain 32 random bytes.");
        encryptionKey = new SecretKeySpec(decoded, "AES");
    }

    boolean configured() { return encryptionKey != null; }

    byte[] newSecret() {
        byte[] secret = new byte[20];
        random.nextBytes(secret);
        return secret;
    }

    String encrypt(byte[] secret) {
        try {
            byte[] nonce = new byte[12];
            random.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, encryptionKey, new GCMParameterSpec(128, nonce));
            byte[] encrypted = cipher.doFinal(secret);
            return Base64.getEncoder().encodeToString(ByteBuffer.allocate(nonce.length + encrypted.length)
                .put(nonce).put(encrypted).array());
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Could not protect authenticator data.", exception);
        }
    }

    byte[] decrypt(String value) {
        try {
            byte[] encrypted = Base64.getDecoder().decode(value);
            if (encrypted.length < 29) throw new IllegalArgumentException("Invalid encrypted data");
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, encryptionKey, new GCMParameterSpec(128, encrypted, 0, 12));
            return cipher.doFinal(encrypted, 12, encrypted.length - 12);
        } catch (GeneralSecurityException | IllegalArgumentException exception) {
            throw new IllegalStateException("Could not read authenticator data. Check ADMIN_MFA_KEY.");
        }
    }

    static String base32(byte[] value) {
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
        StringBuilder encoded = new StringBuilder();
        int buffer = 0;
        int bits = 0;
        for (byte next : value) {
            buffer = (buffer << 8) | (next & 255);
            bits += 8;
            while (bits >= 5) {
                bits -= 5;
                encoded.append(alphabet.charAt((buffer >> bits) & 31));
            }
        }
        if (bits > 0) encoded.append(alphabet.charAt((buffer << (5 - bits)) & 31));
        return encoded.toString();
    }

    static String code(byte[] secret, long step) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(secret, "HmacSHA1"));
            byte[] hash = mac.doFinal(ByteBuffer.allocate(8).putLong(step).array());
            int offset = hash[hash.length - 1] & 15;
            int number = ByteBuffer.wrap(hash, offset, 4).getInt() & 0x7fffffff;
            return String.format(Locale.ROOT, "%06d", number % 1_000_000);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Could not verify the authenticator code.", exception);
        }
    }

    static long matchingStep(byte[] secret, String supplied, Instant now, long lastUsedStep) {
        if (!supplied.matches("[0-9]{6}")) return -1;
        long current = now.getEpochSecond() / 30;
        for (long candidate = current - 1; candidate <= current + 1; candidate++) {
            if (candidate > lastUsedStep && MessageDigest.isEqual(code(secret, candidate).getBytes(StandardCharsets.US_ASCII),
                    supplied.getBytes(StandardCharsets.US_ASCII))) return candidate;
        }
        return -1;
    }

    String newRecoveryCode() {
        byte[] code = new byte[12];
        random.nextBytes(code);
        String hex = HexFormat.of().formatHex(code);
        return hex.substring(0, 8) + "-" + hex.substring(8, 16) + "-" + hex.substring(16);
    }

    static String recoveryHash(String code) {
        try {
            String normalized = code.replace("-", "").replace(" ", "").toLowerCase(Locale.ROOT);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(normalized.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException(exception);
        }
    }

    String qrImage(String email, byte[] secret) {
        try {
            String label = URLEncoder.encode("Campus Lost and Found:" + email, StandardCharsets.UTF_8).replace("+", "%20");
            String uri = "otpauth://totp/" + label + "?secret=" + base32(secret)
                + "&issuer=Campus%20Lost%20and%20Found&algorithm=SHA1&digits=6&period=30";
            var matrix = new QRCodeWriter().encode(uri, BarcodeFormat.QR_CODE, 280, 280);
            BufferedImage image = new BufferedImage(matrix.getWidth(), matrix.getHeight(), BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < matrix.getHeight(); y++) {
                for (int x = 0; x < matrix.getWidth(); x++) image.setRGB(x, y, matrix.get(x, y) ? 0 : 0xffffff);
            }
            var bytes = new ByteArrayOutputStream();
            ImageIO.write(image, "png", bytes);
            return "data:image/png;base64," + Base64.getEncoder().encodeToString(bytes.toByteArray());
        } catch (Exception exception) {
            throw new IllegalStateException("Could not create the authenticator QR code.", exception);
        }
    }
}
