package com.chicagoland.commuter.commutes;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * The encryption Web Push requires, using only Java's built-in crypto:
 * <ul>
 *   <li>RFC 8291 message encryption (ECDH on P-256, HKDF, AES-128-GCM, "aes128gcm" content coding)</li>
 *   <li>RFC 8292 VAPID: a signed token that identifies this server to the browser's push service</li>
 * </ul>
 */
public final class WebPushCrypto {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder B64URL = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64URL_DECODER = Base64.getUrlDecoder();
    static final int RECORD_SIZE = 4096;

    private WebPushCrypto() {
    }

    public static KeyPair newKeyPair() {
        try {
            var gen = KeyPairGenerator.getInstance("EC");
            gen.initialize(new ECGenParameterSpec("secp256r1"), RANDOM);
            return gen.generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A public key as the 65-byte "uncompressed point" browsers use: 0x04 || X || Y. */
    public static byte[] rawPublicKey(ECPublicKey key) {
        byte[] out = new byte[65];
        out[0] = 4;
        copyUnsigned(key.getW().getAffineX(), out, 1);
        copyUnsigned(key.getW().getAffineY(), out, 33);
        return out;
    }

    /** The reverse of {@link #rawPublicKey}. */
    public static ECPublicKey publicKeyFromRaw(byte[] raw) throws GeneralSecurityException {
        if (raw.length != 65 || raw[0] != 4) {
            throw new GeneralSecurityException("not an uncompressed P-256 point");
        }
        ECParameterSpec params = ((ECPublicKey) newKeyPair().getPublic()).getParams();
        var point = new ECPoint(new BigInteger(1, Arrays.copyOfRange(raw, 1, 33)),
                new BigInteger(1, Arrays.copyOfRange(raw, 33, 65)));
        return (ECPublicKey) KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(point, params));
    }

    /**
     * Encrypts a message for one browser.
     *
     * @param receiverPublicRaw the subscription's p256dh key (65 bytes)
     * @param authSecret        the subscription's auth secret (16 bytes)
     * @return the request body: header (salt, record size, sender key) followed by the ciphertext
     */
    public static byte[] encrypt(byte[] plaintext, byte[] receiverPublicRaw, byte[] authSecret)
            throws GeneralSecurityException {
        return encrypt(plaintext, receiverPublicRaw, authSecret, newKeyPair(), randomBytes(16));
    }

    static byte[] encrypt(byte[] plaintext, byte[] receiverPublicRaw, byte[] authSecret, KeyPair sender, byte[] salt)
            throws GeneralSecurityException {
        byte[] senderPublicRaw = rawPublicKey((ECPublicKey) sender.getPublic());
        var agreement = KeyAgreement.getInstance("ECDH");
        agreement.init(sender.getPrivate());
        agreement.doPhase(publicKeyFromRaw(receiverPublicRaw), true);
        byte[] ecdhSecret = agreement.generateSecret();

        byte[][] keyAndNonce = deriveKeyAndNonce(ecdhSecret, authSecret, receiverPublicRaw, senderPublicRaw, salt);

        // One record: the message followed by the 0x02 "last record" delimiter
        byte[] padded = Arrays.copyOf(plaintext, plaintext.length + 1);
        padded[plaintext.length] = 2;
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(keyAndNonce[0], "AES"),
                new GCMParameterSpec(128, keyAndNonce[1]));
        byte[] ciphertext = cipher.doFinal(padded);

        var out = new ByteArrayOutputStream();
        out.writeBytes(salt);
        out.writeBytes(ByteBuffer.allocate(4).putInt(RECORD_SIZE).array());
        out.write(senderPublicRaw.length);
        out.writeBytes(senderPublicRaw);
        out.writeBytes(ciphertext);
        return out.toByteArray();
    }

    /** RFC 8291 section 3.4: returns {content encryption key (16 bytes), nonce (12 bytes)}. */
    static byte[][] deriveKeyAndNonce(byte[] ecdhSecret, byte[] authSecret, byte[] receiverPublicRaw,
                                      byte[] senderPublicRaw, byte[] salt) throws GeneralSecurityException {
        byte[] prkKey = hmac(authSecret, ecdhSecret);
        var keyInfo = new ByteArrayOutputStream();
        keyInfo.writeBytes("WebPush: info\0".getBytes(StandardCharsets.US_ASCII));
        keyInfo.writeBytes(receiverPublicRaw);
        keyInfo.writeBytes(senderPublicRaw);
        keyInfo.write(1);
        byte[] ikm = hmac(prkKey, keyInfo.toByteArray());
        byte[] prk = hmac(salt, ikm);
        byte[] cek = Arrays.copyOf(hmac(prk, "Content-Encoding: aes128gcm\0\1".getBytes(StandardCharsets.US_ASCII)), 16);
        byte[] nonce = Arrays.copyOf(hmac(prk, "Content-Encoding: nonce\0\1".getBytes(StandardCharsets.US_ASCII)), 12);
        return new byte[][] {cek, nonce};
    }

    /**
     * The VAPID {@code Authorization} header value for a push service.
     *
     * @param audience the push service's origin, e.g. "https://fcm.googleapis.com"
     * @param subject  a contact for the push service, "mailto:..." or "https://..."
     */
    public static String vapidAuthorization(String audience, String subject, KeyPair vapid, long expiresEpochSecond)
            throws GeneralSecurityException {
        String header = B64URL.encodeToString("{\"typ\":\"JWT\",\"alg\":\"ES256\"}".getBytes(StandardCharsets.UTF_8));
        String claims = B64URL.encodeToString(("{\"aud\":\"" + audience + "\",\"exp\":" + expiresEpochSecond
                + ",\"sub\":\"" + subject + "\"}").getBytes(StandardCharsets.UTF_8));
        String signingInput = header + "." + claims;
        // JWT ES256 signatures are the raw 64-byte R || S form
        var signer = java.security.Signature.getInstance("SHA256withECDSAinP1363Format");
        signer.initSign(vapid.getPrivate());
        signer.update(signingInput.getBytes(StandardCharsets.US_ASCII));
        String token = signingInput + "." + B64URL.encodeToString(signer.sign());
        return "vapid t=" + token + ", k=" + B64URL.encodeToString(rawPublicKey((ECPublicKey) vapid.getPublic()));
    }

    public static String base64Url(byte[] bytes) {
        return B64URL.encodeToString(bytes);
    }

    public static byte[] fromBase64Url(String s) {
        return B64URL_DECODER.decode(s.replace('+', '-').replace('/', '_').replace("=", ""));
    }

    static byte[] hmac(byte[] key, byte[] data) throws GeneralSecurityException {
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data);
    }

    private static byte[] randomBytes(int n) {
        byte[] b = new byte[n];
        RANDOM.nextBytes(b);
        return b;
    }

    private static void copyUnsigned(BigInteger value, byte[] out, int offset) {
        byte[] bytes = value.toByteArray();
        int start = Math.max(0, bytes.length - 32);
        int length = bytes.length - start;
        System.arraycopy(bytes, start, out, offset + 32 - length, length);
    }
}
