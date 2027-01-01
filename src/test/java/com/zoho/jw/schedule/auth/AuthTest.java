package com.zoho.jw.schedule.auth;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import javax.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class AuthTest
{
    static final long NOW = 1_800_000_000L;
    static KeyPair real, other;
    static GoogleIdTokens google;

    @BeforeAll static void keys() throws Exception
    {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA"); g.initialize(2048);
        real = g.generateKeyPair(); other = g.generateKeyPair();
        google = new GoogleIdTokens("me.apps", kid -> "k1".equals(kid) ? real.getPublic() : null);
    }
    static String b64(String s) { return Base64.getUrlEncoder().withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8)); }
    static String token(KeyPair k, String head, String body) throws Exception
    {
        String data = b64(head) + "." + b64(body);
        Signature s = Signature.getInstance("SHA256withRSA"); s.initSign(k.getPrivate()); s.update(data.getBytes(StandardCharsets.US_ASCII));
        return data + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(s.sign());
    }
    static final String HEAD = "{\"alg\":\"RS256\",\"kid\":\"k1\"}";
    static String body(String iss, String aud, long exp, boolean verified)
    {
        return "{\"iss\":\"" + iss + "\",\"aud\":\"" + aud + "\",\"exp\":" + exp + ",\"email\":\"A@Gmail.com\",\"email_verified\":" + verified + ",\"name\":\"A\"}";
    }
    static final String GOOD = body("https://accounts.google.com", "me.apps", NOW + 100, true);
    static void refused(String t) { assertThrows(GoogleIdTokens.InvalidToken.class, () -> google.verify(t, NOW)); }

    @Test void acceptsAGenuineToken() throws Exception
    {
        assertEquals("a@gmail.com", google.verify(token(real, HEAD, GOOD), NOW).email());
    }
    @Test void refusesEverythingElse() throws Exception
    {
        refused(null); refused(""); refused("a.b.c"); refused("someone@gmail.com");
        refused(token(other, HEAD, GOOD));
        refused(token(real, "{\"alg\":\"RS256\",\"kid\":\"zz\"}", GOOD));
        refused(b64("{\"alg\":\"none\"}") + "." + b64(GOOD) + ".");
        refused(token(real, HEAD, body("https://evil.test", "me.apps", NOW + 100, true)));
        refused(token(real, HEAD, body("https://accounts.google.com", "other.apps", NOW + 100, true)));
        refused(token(real, HEAD, body("https://accounts.google.com", "me.apps", NOW - 100, true)));
        refused(token(real, HEAD, body("https://accounts.google.com", "me.apps", NOW + 100, false)));
        String[] p = token(real, HEAD, GOOD).split("\\.");
        refused(p[0] + "." + b64(GOOD.replace("A@Gmail", "boss@Gmail")) + "." + p[2]);
    }

    static class Mem implements Sessions.KeyStore
    {
        String k; int saves;
        public String load() { return k; }
        public void save(String s) { k = s; saves++; }
    }
    @Test void passesWorkAcrossInstancesAndCannotBeForged() throws Exception
    {
        Mem mem = new Mem();
        Sessions a = new Sessions(mem), b = new Sessions(mem);
        assertNull(a.emailOf("x.y", NOW));
        String pass = a.issue("a@gmail.com", NOW);
        assertEquals("a@gmail.com", b.emailOf(pass, NOW + 1000));
        b.issue("b@gmail.com", NOW); assertEquals(1, mem.saves);
        assertNull(b.emailOf(pass, NOW + Sessions.LIFETIME_SECONDS + 1));
        assertNull(a.emailOf(b64("{\"email\":\"boss@gmail.com\",\"exp\":9999999999}") + pass.substring(pass.indexOf('.')), NOW));
        assertNull(new Sessions(new Mem()).emailOf(pass, NOW));
        for (String bad : new String[] { null, "", ".", "abc", "a.%%%", pass + "x" }) assertNull(a.emailOf(bad, NOW), bad);
    }

    static MockHttpServletResponse call(SessionFilter f, String path, String session, String claimed, MockFilterChain chain) throws Exception
    {
        MockHttpServletRequest r = new MockHttpServletRequest("GET", path); r.setServletPath(path);
        if (session != null) r.addHeader("X-Session", session);
        if (claimed != null) r.addHeader("X-User-Email", claimed);
        MockHttpServletResponse res = new MockHttpServletResponse(); f.doFilter(r, res, chain); return res;
    }
    @Test void aTypedEmailIsNeverTrusted() throws Exception
    {
        Sessions s = new Sessions(new Mem()); String pass = s.issue("a@gmail.com", Instant.now().getEpochSecond());
        SessionFilter f = new SessionFilter(s, "a@gmail.com"::equals, true);
        for (String p : new String[] { "/me", "/congregations", "/congregations/1/data", "/wol/fetch", "/pdf", "/pdf/sample", "/image" })
        {
            MockFilterChain c = new MockFilterChain();
            assertEquals(401, call(f, p, null, "boss@gmail.com", c).getStatus(), p); assertNull(c.getRequest(), p);
        }
        MockFilterChain c = new MockFilterChain(); call(f, "/me", pass, "boss@gmail.com", c);
        assertEquals("a@gmail.com", ((HttpServletRequest) c.getRequest()).getHeader("x-user-email"));
        assertEquals("a@gmail.com", ((HttpServletRequest) c.getRequest()).getHeaders("X-User-Email").nextElement());
        String stranger = s.issue("x@gmail.com", Instant.now().getEpochSecond());
        for (String p : new String[] { "/pdf", "/image", "/wol/fetch" })
        {
            c = new MockFilterChain(); assertEquals(403, call(f, p, stranger, null, c).getStatus(), p); assertNull(c.getRequest(), p);
            c = new MockFilterChain(); call(f, p, pass, null, c); assertNotNull(c.getRequest(), p);
        }
        c = new MockFilterChain(); call(f, "/me", stranger, null, c); assertNotNull(c.getRequest());
        for (String p : new String[] { "/ping", "/auth/google", "/", "/js/app.js" })
        {
            c = new MockFilterChain(); call(f, p, null, null, c); assertNotNull(c.getRequest(), p);
        }
    }
}
