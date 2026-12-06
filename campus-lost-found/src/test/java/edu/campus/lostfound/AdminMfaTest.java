package edu.campus.lostfound;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class AdminMfaTest {
    private final AdminMfa mfa = new AdminMfa("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=");

    @Test
    void matchesRfc6238Sha1ReferenceVectors() {
        byte[] secret = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
        long[] times = {59, 1111111109, 1111111111, 1234567890, 2000000000, 20000000000L};
        String[] expected = {"287082", "081804", "050471", "005924", "279037", "353130"};
        for (int index = 0; index < times.length; index++) {
            assertThat(AdminMfa.code(secret, times[index] / 30)).isEqualTo(expected[index]);
        }
        assertThat(AdminMfa.base32(secret)).isEqualTo("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");
    }

    @Test
    void rejectsReplaysInvalidCodesAndCodesOutsideTheClockWindow() {
        byte[] secret = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
        Instant now = Instant.ofEpochSecond(1_700_000_000L);
        long step = now.getEpochSecond() / 30;
        assertThat(AdminMfa.matchingStep(secret, AdminMfa.code(secret, step), now, -1)).isEqualTo(step);
        assertThat(AdminMfa.matchingStep(secret, AdminMfa.code(secret, step), now, step)).isEqualTo(-1);
        assertThat(AdminMfa.matchingStep(secret, AdminMfa.code(secret, step - 2), now, -1)).isEqualTo(-1);
        assertThat(AdminMfa.matchingStep(secret, "abcdef", now, -1)).isEqualTo(-1);
    }

    @Test
    void encryptsSecretsWithRandomNoncesAndRejectsTampering() {
        byte[] secret = mfa.newSecret();
        String first = mfa.encrypt(secret);
        assertThat(mfa.decrypt(first)).containsExactly(secret);
        assertThat(mfa.encrypt(secret)).isNotEqualTo(first);
        byte[] changed = Base64.getDecoder().decode(first);
        changed[changed.length - 1] ^= 1;
        assertThatThrownBy(() -> mfa.decrypt(Base64.getEncoder().encodeToString(changed)))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void qrCodeContainsStandardAuthenticatorSetupData() throws Exception {
        byte[] secret = mfa.newSecret();
        String dataUri = mfa.qrImage("admin@example.test", secret);
        var image = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(dataUri.split(",", 2)[1])));
        int[] pixels = image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
        var bitmap = new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(image.getWidth(), image.getHeight(), pixels)));
        assertThat(new QRCodeReader().decode(bitmap).getText())
            .startsWith("otpauth://totp/")
            .contains("admin%40example.test", "secret=" + AdminMfa.base32(secret), "algorithm=SHA1&digits=6&period=30");
    }
}
