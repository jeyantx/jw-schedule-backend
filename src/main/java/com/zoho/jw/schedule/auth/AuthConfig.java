package com.zoho.jw.schedule.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zoho.jw.schedule.catalyst.Stratus;
import com.zoho.jw.schedule.store.Store;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Map;

@Configuration
public class AuthConfig
{
    /** Not under any congregation's folder, so no data endpoint can reach it. */
    private static final String KEY_PATH = "auth/session-key.json";

    @Bean
    public GoogleIdTokens googleIdTokens(@Value("${auth.google-client-id}") String clientId)
    {
        return new GoogleIdTokens(clientId, new GoogleIdTokens.GoogleKeys());
    }

    @Bean
    public SessionFilter.Members members(Store store)
    {
        return email -> !store.accessForEmail(email).isEmpty();
    }

    @Bean
    public Sessions sessions()
    {
        ObjectMapper json = new ObjectMapper();
        return new Sessions(new Sessions.KeyStore()
        {
            @Override public String load() throws Exception
            {
                String saved = Stratus.get(KEY_PATH);
                return saved == null ? null : json.readTree(saved).path("key").asText(null);
            }
            @Override public void save(String key) throws Exception
            {
                Stratus.put(KEY_PATH, json.writeValueAsString(Map.of("key", key)));
            }
        });
    }
}
