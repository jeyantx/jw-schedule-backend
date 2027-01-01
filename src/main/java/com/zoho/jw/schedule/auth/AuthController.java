package com.zoho.jw.schedule.auth;

import com.zoho.jw.schedule.web.ApiException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Map;
import java.util.logging.Logger;

/** {@code POST /auth/google {credential}} — swaps Google's proof of identity for our own pass. */
@RestController
public class AuthController
{
    public record Credential(String credential) {}

    private static final Logger LOGGER = Logger.getLogger(AuthController.class.getName());

    private final GoogleIdTokens google;
    private final Sessions sessions;

    public AuthController(GoogleIdTokens google, Sessions sessions)
    {
        this.google = google;
        this.sessions = sessions;
    }

    @PostMapping("/auth/google")
    public Map<String, Object> google(@RequestBody Credential req) throws Exception
    {
        long now = Instant.now().getEpochSecond();
        try
        {
            GoogleIdTokens.Person p = google.verify(req == null ? null : req.credential(), now);
            return Map.of("session", sessions.issue(p.email(), now), "email", p.email(), "name", p.name());
        }
        catch (GoogleIdTokens.InvalidToken bad)
        {
            LOGGER.warning("Google sign-in refused: " + bad.getMessage());
            throw ApiException.unauthorized("Google sign-in was not accepted: " + bad.getMessage());
        }
    }
}
