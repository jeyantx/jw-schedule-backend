package com.zoho.jw.schedule.web;

import com.zoho.jw.schedule.model.Access;
import com.zoho.jw.schedule.model.Congregation;
import com.zoho.jw.schedule.store.Store;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * Permission checks for the schedule endpoints.
 *
 * The caller's identity arrives in the {@code X-User-Email} header, which only
 * {@link com.zoho.jw.schedule.auth.SessionFilter} can fill, after checking the sign-in pass.
 */
@Component
public class AccessGuard
{
    /** Kinds that are shared reference data (not tied to one schedule area). */
    private static final Set<String> SHARED_KINDS = Set.of("publishers", "groups", "meta", "settings");

    private final Store store;

    public AccessGuard(Store store)
    {
        this.store = store;
    }

    public String requireEmail(String email)
    {
        if (email == null || email.isBlank())
        {
            throw ApiException.unauthorized("Missing X-User-Email header.");
        }
        return email.trim();
    }

    public Congregation requireCongregation(long congregationId) throws Exception
    {
        return store.getCongregation(congregationId)
                .orElseThrow(() -> ApiException.notFound("No congregation " + congregationId));
    }

    /** The caller must have some access to the congregation; returns their access row. */
    public Access requireMember(String email, long congregationId) throws Exception
    {
        Access access = store.findAccess(congregationId, email);
        if (access == null)
        {
            throw ApiException.forbidden(email + " has no access to congregation " + congregationId);
        }
        return access;
    }

    /** The owner, or a member with the admin role: may do everything except touch the owner. */
    public boolean isAdmin(String email, long congregationId) throws Exception
    {
        if (isOwner(email, congregationId)) return true;
        Access access = store.findAccess(congregationId, email);
        return access != null && access.permissions().path("admin").asBoolean(false);
    }

    public boolean isOwner(String email, long congregationId) throws Exception
    {
        return email.equalsIgnoreCase(requireCongregation(congregationId).ownerEmail());
    }

    public void requireAdmin(String email, long congregationId) throws Exception
    {
        if (!isAdmin(email, congregationId)) throw ApiException.forbidden("Only the owner or an admin can manage members.");
    }

    /** Only the documents the app knows; anything else would be a free-form file store. */
    private static void requireKnownKind(String kind)
    {
        if (!SHARED_KINDS.contains(kind) && !Store.AREAS.contains(kind)) throw ApiException.notFound("No such document.");
    }

    public void requireView(String email, long congregationId, String kind) throws Exception
    {
        requireKnownKind(kind);
        Access access = requireMember(email, congregationId);
        String area = areaForKind(kind);
        if (area == null || isAdmin(access)) return; // shared kind: membership is enough to read
        if (!bool(access, area, "view"))
        {
            throw ApiException.forbidden("No view permission for '" + area + "'.");
        }
    }

    public void requireEdit(String email, long congregationId, String kind) throws Exception
    {
        requireKnownKind(kind);
        Access access = requireMember(email, congregationId);
        Congregation c = requireCongregation(congregationId);
        if (email.equalsIgnoreCase(c.ownerEmail()) || isAdmin(access)) return; // owner and admins can edit anything

        // settings belong to admins; midweek editors may still write their notes and no-meeting
        // dates, which live in the same document (see DataController)
        if ("meta".equals(kind) || "settings".equals(kind))
        {
            if ("meta".equals(kind) && bool(access, "clm", "edit")) return;
            throw ApiException.forbidden("Only the owner or an admin can change the settings.");
        }

        String area = areaForKind(kind);
        if (area == null)
        {
            // shared kind (publishers/groups/...) — allow if the user can edit any area
            for (String a : Store.AREAS)
            {
                if (bool(access, a, "edit")) return;
            }
            throw ApiException.forbidden("No edit permission (need edit on at least one area).");
        }
        if (!bool(access, area, "edit"))
        {
            throw ApiException.forbidden("No edit permission for '" + area + "'.");
        }
    }

    /** Non-throwing view check (used to filter the "load everything" response by area). */
    public boolean canView(String email, long congregationId, String kind) throws Exception
    {
        Access access = store.findAccess(congregationId, email);
        if (access == null) return false;
        String area = areaForKind(kind);
        return area == null || isAdmin(access) || bool(access, area, "view");
    }

    private static boolean isAdmin(Access access) { return access.permissions().path("admin").asBoolean(false); }

    /** Maps a data kind to its permission area, or null when the kind is shared reference data. */
    private static String areaForKind(String kind)
    {
        if (kind == null || SHARED_KINDS.contains(kind)) return null;
        return Store.AREAS.contains(kind) ? kind : null;
    }

    private static boolean bool(Access access, String area, String action)
    {
        return access.permissions().path(area).path(action).asBoolean(false);
    }
}
