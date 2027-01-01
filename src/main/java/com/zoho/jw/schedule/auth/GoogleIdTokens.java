package com.zoho.jw.schedule.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.RSAPublicKeySpec;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Checks a Google ID token (the credential the "Continue with Google" button returns): signed by
 * Google, issued for THIS app, not expired, and for a verified email address.
 */
public class GoogleIdTokens
{
    /** Where the signing keys come from: Google in production, a fixed key in tests. */
    public interface Keys { PublicKey find(String keyId) throws Exception; }

    public record Person(String email, String name, long expiresAt) {}

    public static class InvalidToken extends Exception
    {
        public InvalidToken(String reason) { super(reason); }
    }

    private static final Set<String> ISSUERS = Set.of("https://accounts.google.com", "accounts.google.com");
    private static final long CLOCK_SKEW_SECONDS = 60;
    private static final ObjectMapper JSON = new ObjectMapper();

    private final String clientId;
    private final Keys keys;

    public GoogleIdTokens(String clientId, Keys keys)
    {
        this.clientId = clientId;
        this.keys = keys;
    }

    public Person verify(String token, long nowSeconds) throws Exception
    {
        String[] parts = token == null ? new String[0] : token.trim().split("\\.", -1);
        if (parts.length != 3) throw new InvalidToken("not a sign-in token");

        JsonNode head, body;
        byte[] signature;
        try
        {
            head = JSON.readTree(Base64.getUrlDecoder().decode(parts[0]));
            body = JSON.readTree(Base64.getUrlDecoder().decode(parts[1]));
            signature = Base64.getUrlDecoder().decode(parts[2]);
        }
        catch (Exception e) { throw new InvalidToken("unreadable token"); }

        if (!"RS256".equals(head.path("alg").asText())) throw new InvalidToken("unexpected algorithm");
        PublicKey key = keys.find(head.path("kid").asText());
        if (key == null) throw new InvalidToken("unknown signing key");

        boolean genuine;
        try
        {
            Signature check = Signature.getInstance("SHA256withRSA");
            check.initVerify(key);
            check.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
            genuine = check.verify(signature);
        }
        catch (java.security.SignatureException e) { genuine = false; }
        if (!genuine) throw new InvalidToken("bad signature");

        if (!ISSUERS.contains(body.path("iss").asText())) throw new InvalidToken("wrong issuer");
        if (!clientId.equals(body.path("aud").asText())) throw new InvalidToken("issued for another app");
        if (body.path("exp").asLong(0) + CLOCK_SKEW_SECONDS < nowSeconds) throw new InvalidToken("expired");
        if (!"true".equals(body.path("email_verified").asText())) throw new InvalidToken("email not verified");
        String email = body.path("email").asText("").trim().toLowerCase();
        if (email.isEmpty()) throw new InvalidToken("no email");
        return new Person(email, body.path("name").asText(""), body.path("exp").asLong());
    }

    /** Google's published keys, fetched when first needed and again when an unknown key id shows up. */
    public static class GoogleKeys implements Keys
    {
        private static final URI URL = URI.create("https://www.googleapis.com/oauth2/v3/certs");
        private static final long MAX_AGE_MS = Duration.ofHours(6).toMillis();
        private static final long MIN_REFRESH_MS = Duration.ofMinutes(1).toMillis();

        private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
        private Map<String, PublicKey> known = Map.of();
        private long fetchedAt;

        @Override
        public synchronized PublicKey find(String keyId) throws Exception
        {
            long age = System.currentTimeMillis() - fetchedAt;
            if (age > MAX_AGE_MS || (!known.containsKey(keyId) && age > MIN_REFRESH_MS)) refresh();
            return known.get(keyId);
        }

        private void refresh() throws Exception
        {
            HttpResponse<String> res = client.send(HttpRequest.newBuilder(URL).timeout(Duration.ofSeconds(10)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) throw new IllegalStateException("Google keys: HTTP " + res.statusCode());
            Map<String, PublicKey> next = new HashMap<>();
            for (JsonNode k : JSON.readTree(res.body()).path("keys"))
            {
                if (!"RSA".equals(k.path("kty").asText())) continue;
                BigInteger n = new BigInteger(1, Base64.getUrlDecoder().decode(k.path("n").asText()));
                BigInteger e = new BigInteger(1, Base64.getUrlDecoder().decode(k.path("e").asText()));
                next.put(k.path("kid").asText(), KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(n, e)));
            }
            known = next;
            fetchedAt = System.currentTimeMillis();
        }
    }
}
