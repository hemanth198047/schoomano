package com.schoomano.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class ApiKeyScopesTest {

    @Test
    void routesFallIntoGroupsByTheirOwnName() {
        assertEquals("fees", ApiKeyScopes.groupOf("/api/v1/campuses/c1/fee-invoices"));
        assertEquals("students", ApiKeyScopes.groupOf("/api/v1/students/s1/guardians"));
        assertEquals("visitors", ApiKeyScopes.groupOf("/api/v1/campuses/c1/visits"));
        assertEquals("activities", ApiKeyScopes.groupOf("/api/v1/academic-years/y1/activities"));
        assertEquals("academics", ApiKeyScopes.groupOf("/api/v1/campuses/c1/academic-structure"));
        assertNull(ApiKeyScopes.groupOf("/api/v1/campuses/c1/webhooks"));
    }

    @Test
    void aKeyWithoutGroupsIsNotLimitedAndOneWithGroupsIsHeldToThem() {
        assertTrue(ApiKeyScopes.allows(List.of(), "/api/v1/campuses/c1/webhooks"));
        List<String> fees = List.of("fees");
        assertTrue(ApiKeyScopes.allows(fees, "/api/v1/campuses/c1/fee-invoices"));
        assertFalse(ApiKeyScopes.allows(fees, "/api/v1/campuses/c1/visits"));
        assertFalse(ApiKeyScopes.allows(fees, "/api/v1/campuses/c1/webhooks"));
        assertTrue(ApiKeyScopes.allows(fees, "/api/v1/me"));
    }
}
