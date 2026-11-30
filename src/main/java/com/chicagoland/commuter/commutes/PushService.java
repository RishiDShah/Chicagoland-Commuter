package com.chicagoland.commuter.commutes;

import com.chicagoland.commuter.web.Http;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.interfaces.ECPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** Stores where each device wants notifications, and sends them. */
@Service
public class PushService {

    private static final Logger log = LoggerFactory.getLogger(PushService.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** A browser's push subscription. Keys are base64url, as the browser gives them. */
    public record Subscription(String endpoint, String p256dh, String auth) {
    }

    private final JdbcTemplate jdbc;
    private final String contact;
    private volatile KeyPair vapid;

    public PushService(JdbcTemplate jdbc, @Value("${commuter.push.contact}") String contact) {
        this.jdbc = jdbc;
        this.contact = contact;
    }

    /** The public key browsers need to subscribe (base64url, 65-byte point). */
    public String publicKey() {
        return WebPushCrypto.base64Url(WebPushCrypto.rawPublicKey((ECPublicKey) vapidKeys().getPublic()));
    }

    public void subscribe(UUID deviceId, Subscription s) {
        jdbc.update("INSERT INTO device (device_id) VALUES (?) ON CONFLICT DO NOTHING", deviceId);
        jdbc.update("""
                INSERT INTO push_subscription (device_id, endpoint, p256dh, auth) VALUES (?, ?, ?, ?)
                ON CONFLICT (endpoint) DO UPDATE SET device_id = EXCLUDED.device_id, p256dh = EXCLUDED.p256dh,
                    auth = EXCLUDED.auth
                """, deviceId, s.endpoint(), s.p256dh(), s.auth());
    }

    public boolean hasSubscription(UUID deviceId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM push_subscription WHERE device_id = ?)", Boolean.class, deviceId));
    }

    /** Sends a notification to every browser of a device. Returns how many accepted it. */
    public int send(UUID deviceId, String title, String body, String url) {
        List<Subscription> subs = jdbc.query(
                "SELECT endpoint, p256dh, auth FROM push_subscription WHERE device_id = ?",
                (rs, i) -> new Subscription(rs.getString(1), rs.getString(2), rs.getString(3)), deviceId);
        byte[] payload = JSON.writeValueAsString(Map.of("title", title, "body", body, "url", url))
                .getBytes(StandardCharsets.UTF_8);
        int sent = 0;
        for (Subscription s : subs) {
            try {
                byte[] encrypted = WebPushCrypto.encrypt(payload, WebPushCrypto.fromBase64Url(s.p256dh()),
                        WebPushCrypto.fromBase64Url(s.auth()));
                URI endpoint = URI.create(s.endpoint());
                String audience = endpoint.getScheme() + "://" + endpoint.getAuthority();
                String authorization = WebPushCrypto.vapidAuthorization(audience, contact, vapidKeys(),
                        Instant.now().plus(Duration.ofHours(12)).getEpochSecond());
                var response = Http.post(s.endpoint(), Map.of(
                        "Authorization", authorization,
                        "Content-Encoding", "aes128gcm",
                        "Content-Type", "application/octet-stream",
                        "TTL", "900",
                        "Urgency", "high"), encrypted, Duration.ofSeconds(15));
                int status = response.statusCode();
                if (status == 404 || status == 410) {
                    // The browser unsubscribed or the subscription expired
                    jdbc.update("DELETE FROM push_subscription WHERE endpoint = ?", s.endpoint());
                } else if (status >= 200 && status < 300) {
                    sent++;
                } else {
                    log.warn("Push service answered {}: {}", status, response.body());
                }
            } catch (GeneralSecurityException | IOException | RuntimeException e) {
                log.warn("Could not send notification: {}", e.getMessage());
            }
        }
        return sent;
    }

    /** The server's signing key pair, created on first use and kept in the database. */
    synchronized KeyPair vapidKeys() {
        if (vapid != null) {
            return vapid;
        }
        try {
            List<String> privateKey = jdbc.queryForList(
                    "SELECT value FROM app_setting WHERE name = 'vapid_private'", String.class);
            List<String> publicKey = jdbc.queryForList(
                    "SELECT value FROM app_setting WHERE name = 'vapid_public'", String.class);
            var factory = KeyFactory.getInstance("EC");
            if (!privateKey.isEmpty() && !publicKey.isEmpty()) {
                var decoder = Base64.getDecoder();
                vapid = new KeyPair(factory.generatePublic(new X509EncodedKeySpec(decoder.decode(publicKey.getFirst()))),
                        factory.generatePrivate(new PKCS8EncodedKeySpec(decoder.decode(privateKey.getFirst()))));
            } else {
                KeyPair pair = WebPushCrypto.newKeyPair();
                var encoder = Base64.getEncoder();
                jdbc.update("INSERT INTO app_setting (name, value) VALUES ('vapid_private', ?), ('vapid_public', ?) "
                                + "ON CONFLICT (name) DO UPDATE SET value = EXCLUDED.value",
                        encoder.encodeToString(pair.getPrivate().getEncoded()),
                        encoder.encodeToString(pair.getPublic().getEncoded()));
                vapid = pair;
            }
            return vapid;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
