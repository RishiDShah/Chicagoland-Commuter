package com.chicagoland.commuter.commutes;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

/** Encrypts a message the way the server does, then decrypts it the way a browser does. */
class WebPushCryptoTest {

    @Test
    void browserCanDecryptWhatTheServerEncrypts() throws Exception {
        KeyPair browser = WebPushCrypto.newKeyPair();
        byte[] browserPublic = WebPushCrypto.rawPublicKey((ECPublicKey) browser.getPublic());
        byte[] auth = new byte[16];
        Arrays.fill(auth, (byte) 7);
        byte[] message = "{\"title\":\"Leave by 7:12 AM\"}".getBytes(StandardCharsets.UTF_8);

        byte[] body = WebPushCrypto.encrypt(message, browserPublic, auth);

        assertThat(decryptLikeABrowser(body, browser, browserPublic, auth)).isEqualTo(message);
    }

    @Test
    void headerHasSaltRecordSizeAndSenderKey() throws Exception {
        KeyPair browser = WebPushCrypto.newKeyPair();
        byte[] body = WebPushCrypto.encrypt(new byte[] {1, 2, 3},
                WebPushCrypto.rawPublicKey((ECPublicKey) browser.getPublic()), new byte[16]);

        assertThat(ByteBuffer.wrap(body, 16, 4).getInt()).isEqualTo(WebPushCrypto.RECORD_SIZE);
        assertThat(body[20]).isEqualTo((byte) 65);
        assertThat(body[21]).isEqualTo((byte) 4);    // uncompressed point
        // 3 bytes of message + 1 delimiter + 16 bytes of authentication tag
        assertThat(body.length).isEqualTo(16 + 4 + 1 + 65 + 3 + 1 + 16);
    }

    @Test
    void vapidTokenIsSignedWithTheServerKey() throws Exception {
        KeyPair vapid = WebPushCrypto.newKeyPair();

        String header = WebPushCrypto.vapidAuthorization("https://fcm.googleapis.com", "mailto:me@example.com",
                vapid, 2_000_000_000L);

        assertThat(header).startsWith("vapid t=");
        String token = header.substring("vapid t=".length(), header.indexOf(", k="));
        String[] parts = token.split("\\.");
        String claims = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
        assertThat(claims).isEqualTo(
                "{\"aud\":\"https://fcm.googleapis.com\",\"exp\":2000000000,\"sub\":\"mailto:me@example.com\"}");
        var verifier = Signature.getInstance("SHA256withECDSAinP1363Format");
        verifier.initVerify(vapid.getPublic());
        verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
        assertThat(verifier.verify(Base64.getUrlDecoder().decode(parts[2]))).isTrue();
        String k = header.substring(header.indexOf(", k=") + 4);
        assertThat(WebPushCrypto.fromBase64Url(k)).isEqualTo(WebPushCrypto.rawPublicKey((ECPublicKey) vapid.getPublic()));
    }

    @Test
    void rawPublicKeyRoundTrips() throws Exception {
        for (int i = 0; i < 20; i++) {
            var key = (ECPublicKey) WebPushCrypto.newKeyPair().getPublic();
            byte[] raw = WebPushCrypto.rawPublicKey(key);
            assertThat(raw).hasSize(65);
            assertThat(WebPushCrypto.publicKeyFromRaw(raw).getW()).isEqualTo(key.getW());
        }
    }

    /** RFC 8291 decryption, independent of the server's encrypt method except for the shared key derivation. */
    private static byte[] decryptLikeABrowser(byte[] body, KeyPair browser, byte[] browserPublic, byte[] auth)
            throws Exception {
        byte[] salt = Arrays.copyOfRange(body, 0, 16);
        int idLength = body[20] & 0xff;
        byte[] senderPublic = Arrays.copyOfRange(body, 21, 21 + idLength);
        byte[] ciphertext = Arrays.copyOfRange(body, 21 + idLength, body.length);

        var agreement = KeyAgreement.getInstance("ECDH");
        agreement.init(browser.getPrivate());
        agreement.doPhase(WebPushCrypto.publicKeyFromRaw(senderPublic), true);
        byte[][] keyAndNonce = WebPushCrypto.deriveKeyAndNonce(agreement.generateSecret(), auth, browserPublic,
                senderPublic, salt);
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(keyAndNonce[0], "AES"),
                new GCMParameterSpec(128, keyAndNonce[1]));
        byte[] padded = cipher.doFinal(ciphertext);
        assertThat(padded[padded.length - 1]).isEqualTo((byte) 2);
        return Arrays.copyOf(padded, padded.length - 1);
    }
}
