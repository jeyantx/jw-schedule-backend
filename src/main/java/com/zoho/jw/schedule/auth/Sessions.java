package com.zoho.jw.schedule.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;

/**
 * Our own sign-in pass, given out after Google has confirmed who someone is, so they stay signed in
 * for weeks (Google's own token lasts an hour). Format: base64url(json) + "." + base64url(hmac).
 *
 * The signing key is made by the server on first use and kept next to the schedules, so there is
 * nothing to configure. Deleting that object signs everyone out.
 */
public class Sessions
{
    /** Persistence for the signing key. */
    public interface KeyStore { String load() throws Exception; void save(String key) throws Exception; }

    public static final long LIFETIME_SECONDS = 60L * 24 * 3600;
    private static final long RELOAD_MS = 60_000;
    private static final ObjectMapper JSON = new ObjectMapper();

    private final KeyStore store;
    private byte[] key;
    private long loadedAt;

    public Sessions(KeyStore store) { this.store = store; }

    public String issue(String email, long nowSeconds) throws Exception
    {
        String body = encode(JSON.writeValueAsBytes(Map.of("email", email, "exp", nowSeconds + LIFETIME_SECONDS)));
        return body + "." + encode(sign(body, key(true)));
    }

    /** The email this pass belongs to, or null when it is missing, altered or expired. */
    public String emailOf(String pass, long nowSeconds) throws Exception
    {
        int dot = pass == null ? -1 : pass.indexOf('.');
        if (dot < 1 || pass.length() > 2000) return null;
        String body = pass.substring(0, dot);
        byte[] given;
        try { given = Base64.getUrlDecoder().decode(pass.substring(dot + 1)); }
        catch (IllegalArgumentException e) { return null; }

        byte[] k = key(false);
        if (k == null) return null;
        if (!MessageDigest.isEqual(sign(body, k), given))
        {
            // another instance may have created the key that is actually in use
            byte[] fresh = reload();
            if (fresh == null || !MessageDigest.isEqual(sign(body, fresh), given)) return null;
        }
        JsonNode json = JSON.readTree(Base64.getUrlDecoder().decode(body));
        if (json.path("exp").asLong(0) < nowSeconds) return null;
        String email = json.path("email").asText("");
        return email.isEmpty() ? null : email;
    }

    private synchronized byte[] key(boolean create) throws Exception
    {
        if (key != null) return key;
        String saved = store.load();
        if ((saved == null || saved.isBlank()) && create)
        {
            byte[] made = new byte[32];
            new SecureRandom().nextBytes(made);
            store.save(encode(made));
            saved = store.load();      // whatever ended up stored is the one everybody uses
        }
        return remember(saved);
    }

    private synchronized byte[] reload() throws Exception
    {
        if (System.currentTimeMillis() - loadedAt < RELOAD_MS) return key;
        return remember(store.load());
    }

    private byte[] remember(String saved)
    {
        if (saved == null || saved.isBlank()) return key;
        loadedAt = System.currentTimeMillis();
        key = Base64.getUrlDecoder().decode(saved.trim());
        return key;
    }

    private static byte[] sign(String body, byte[] k) throws Exception
    {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(k, "HmacSHA256"));
        return mac.doFinal(body.getBytes(StandardCharsets.US_ASCII));
    }

    private static String encode(byte[] b) { return Base64.getUrlEncoder().withoutPadding().encodeToString(b); }
}
