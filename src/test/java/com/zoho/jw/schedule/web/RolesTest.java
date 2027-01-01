package com.zoho.jw.schedule.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zoho.jw.schedule.model.Access;
import com.zoho.jw.schedule.model.Congregation;
import com.zoho.jw.schedule.store.Store;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RolesTest
{
    static final ObjectMapper JSON = new ObjectMapper();
    static final String OWNER = "owner@x.com", ADMIN = "admin@x.com", CLM = "clm@x.com", AV = "av@x.com", NOBODY = "no@x.com";
    Store store; AccessGuard guard; AccessController access; DataController data;

    static JsonNode json(String s) throws Exception { return JSON.readTree(s); }
    void member(String email, String perms) throws Exception { when(store.findAccess(1, email)).thenReturn(new Access(9, 1, email, json(perms), null)); }

    @BeforeEach void setUp() throws Exception
    {
        store = mock(Store.class);
        when(store.getCongregation(1)).thenReturn(Optional.of(new Congregation(1, "C", "X", "Owner@x.com", 0)));
        when(store.allAreasPermissions()).thenReturn(json("{\"clm\":{\"view\":true,\"edit\":true}}").deepCopy());
        member(OWNER, "{}"); member(ADMIN, "{\"admin\":true}");
        member(CLM, "{\"clm\":{\"view\":true,\"edit\":true}}"); member(AV, "{\"av\":{\"view\":true,\"edit\":true}}");
        guard = new AccessGuard(store); access = new AccessController(store, guard); data = new DataController(store, guard);
    }
    static void denied(Executable e) { assertEquals(403, assertThrows(ApiException.class, e).status().value()); }
    AccessController.GrantRequest ask(String email, String perms) throws Exception { return new AccessController.GrantRequest(email, json(perms), "N"); }

    @Test void ownerAndAdminsManageMembersOthersDont() throws Exception
    {
        for (String who : new String[] { OWNER, ADMIN })
        {
            access.list(who, 1); access.grant(who, 1, ask("new@x.com", "{}")); access.revoke(who, 1, "new@x.com");
        }
        verify(store, times(2)).revokeAccess(1, "new@x.com");
        for (String who : new String[] { CLM, AV, NOBODY })
        {
            denied(() -> access.list(who, 1)); denied(() -> access.grant(who, 1, ask(who, "{\"admin\":true}"))); denied(() -> access.revoke(who, 1, AV));
        }
    }
    @Test void nobodyTouchesTheOwner() throws Exception
    {
        denied(() -> access.grant(ADMIN, 1, ask("OWNER@x.com", "{}"))); denied(() -> access.revoke(ADMIN, 1, "OWNER@x.com")); denied(() -> access.revoke(OWNER, 1, OWNER));
        verify(store, never()).revokeAccess(anyLong(), any());
        access.grant(OWNER, 1, ask(OWNER, "{}"));
        verify(store).grantAccess(eq(1L), eq(OWNER), argThat(p -> p.path("clm").path("edit").asBoolean()), eq("N"));
    }
    @Test void onlyKnownPermissionsAreStored() throws Exception
    {
        JsonNode c = AccessController.clean(json("{\"clm\":{\"edit\":true},\"av\":{\"view\":\"yes\"},\"__nameEn\":\"x\",\"owner\":true,\"admin\":true}"));
        assertTrue(c.path("clm").path("view").asBoolean()); assertFalse(c.has("__nameEn")); assertFalse(c.has("owner")); assertTrue(c.path("admin").asBoolean());
        assertFalse(AccessController.clean(json("{}")).has("admin")); assertFalse(AccessController.clean(null).path("clm").path("view").asBoolean());
    }
    @Test void adminsSeeAndEditEverything() throws Exception
    {
        for (String k : new String[] { "clm", "av", "publishers", "meta" }) { guard.requireView(ADMIN, 1, k); guard.requireEdit(ADMIN, 1, k); assertTrue(guard.canView(ADMIN, 1, k)); }
        assertFalse(guard.canView(AV, 1, "clm")); denied(() -> guard.requireEdit(AV, 1, "clm")); denied(() -> guard.requireEdit(AV, 1, "meta"));
    }
    @Test void aMidweekEditorOnlyChangesNotesAndNoMeetingDates() throws Exception
    {
        when(store.getData(1, "meta")).thenReturn("{\"texts\":{\"a\":1},\"sheet\":{\"theme\":\"light-4\",\"clmNotes\":[]}}");
        String sent = "{\"texts\":{},\"congNames\":{\"ta\":\"x\"},\"sheet\":{\"theme\":\"light-1\",\"clmNotes\":[\"n\"],\"clmSkip\":[\"2027-03-24\"]}}";
        data.put(CLM, 1, "meta", sent);
        verify(store).putData(eq(1L), eq("meta"), argThat(s -> { try { return json(s).equals(json("{\"texts\":{\"a\":1},\"sheet\":{\"theme\":\"light-4\",\"clmNotes\":[\"n\"],\"clmSkip\":[\"2027-03-24\"]}}")); } catch (Exception e) { return false; } }));
        data.put(ADMIN, 1, "meta", sent);
        verify(store).putData(1, "meta", sent);
        when(store.getData(1, "meta")).thenReturn(null);
        data.put(CLM, 1, "meta", sent);
    }
}
