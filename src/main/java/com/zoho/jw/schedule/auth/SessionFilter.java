package com.zoho.jw.schedule.auth;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletRequestWrapper;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Decides who the caller is. The controllers read the {@code X-User-Email} header; this filter is the
 * only thing allowed to fill it, from a valid sign-in pass ({@code X-Session}). Whatever a client puts
 * in that header itself is thrown away.
 */
@Component
public class SessionFilter extends OncePerRequestFilter
{
    static final String EMAIL = "X-User-Email";
    static final String SESSION = "X-Session";
    private static final List<String> PROTECTED = List.of("/me", "/congregations", "/workbook", "/pdf", "/image");

    /** These cost money or fetch other sites, so a Google account alone is not enough: the caller must
     *  belong to at least one congregation. */
    private static final List<String> MEMBERS_ONLY = List.of("/workbook", "/pdf", "/image");
    private static final long MEMBER_CACHE_MS = 5 * 60_000;

    /** Does this email belong to any congregation? */
    public interface Members { boolean contains(String email) throws Exception; }

    private final Sessions sessions;
    private final Members members;
    private final boolean enforce;
    private final Map<String, Long> confirmed = new ConcurrentHashMap<>();

    public SessionFilter(Sessions sessions, Members members, @Value("${auth.enforce:true}") boolean enforce)
    {
        this.sessions = sessions;
        this.members = members;
        this.enforce = enforce;
    }

    private boolean isMember(String email) throws Exception
    {
        long now = System.currentTimeMillis();
        Long until = confirmed.get(email);
        if (until != null && until > now) return true;
        if (!members.contains(email)) { confirmed.remove(email); return false; }
        confirmed.put(email, now + MEMBER_CACHE_MS);
        return true;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException
    {
        if ("OPTIONS".equals(req.getMethod()) || !under(PROTECTED, req.getServletPath())) { chain.doFilter(req, res); return; }

        String email;
        try { email = sessions.emailOf(req.getHeader(SESSION), Instant.now().getEpochSecond()); }
        catch (Exception e)
        {
            // the key could not be read: a server problem, not a reason to sign the person out
            logger.error("Could not check the sign-in", e);
            reply(res, 503, "Could not check the sign-in. Please try again.");
            return;
        }
        if (email == null && !enforce) { chain.doFilter(req, res); return; }
        if (email == null) { reply(res, 401, "Please sign in with Google."); return; }
        if (under(MEMBERS_ONLY, req.getServletPath()))
        {
            boolean member;
            try { member = isMember(email); }
            catch (Exception e)
            {
                logger.error("Could not check membership", e);
                reply(res, 503, "Could not check the sign-in. Please try again.");
                return;
            }
            if (!member) { reply(res, 403, "Your account has not been added to a congregation."); return; }
        }
        chain.doFilter(new As(req, email), res);
    }

    private static boolean under(List<String> roots, String path)
    {
        return roots.stream().anyMatch(p -> path.equals(p) || path.startsWith(p + "/"));
    }

    private static void reply(HttpServletResponse res, int status, String message) throws IOException
    {
        res.setStatus(status);
        res.setContentType("application/json;charset=UTF-8");
        res.getWriter().write("{\"error\":\"" + message + "\",\"status\":" + status + "}");
    }

    /** The same request, with the verified email in place of anything the client sent. */
    private static final class As extends HttpServletRequestWrapper
    {
        private final String email;

        As(HttpServletRequest req, String email) { super(req); this.email = email; }

        @Override public String getHeader(String name) { return EMAIL.equalsIgnoreCase(name) ? email : super.getHeader(name); }
        @Override public Enumeration<String> getHeaders(String name)
        {
            return EMAIL.equalsIgnoreCase(name) ? Collections.enumeration(List.of(email)) : super.getHeaders(name);
        }
    }
}
