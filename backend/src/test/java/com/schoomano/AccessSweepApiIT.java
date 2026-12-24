package com.schoomano;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * B214: every endpoint, called blind. Without a sign-in each must answer 401. A signed-in person who holds no role and has no children
 * must never get a success from any endpoint that is not about themselves. A school-group administrator calling every endpoint with
 * ids that do not exist must never cause a server error. This catches a forgotten permission check or an unhandled "not found" on any
 * endpoint, including ones added later.
 */
class AccessSweepApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";

    /** Endpoints that are for the signed-in person themselves or are open by design, so a success is right. */
    private static final Set<String> OPEN_TO_ANY_SIGNED_IN_PERSON = Set.of(
        "GET /api/v1/me", "GET /api/v1/auth/sessions", "POST /api/v1/auth/logout", "POST /api/v1/auth/sessions/revoke-others",
        "GET /api/v1/notices/inbox", "GET /api/v1/notice-preferences", "GET /api/v1/me/notice-preferences",
        "GET /api/v1/notices/preferences", "PUT /api/v1/notices/preferences");

    /**
     * Endpoints that answer only with what belongs to the caller or what the caller may see, so a person with no role gets an empty list. Each
     * was read and does filter by the caller. Anything else that answers a person with no role is a missing permission check.
     */
    private static final Set<String> FILTERED_BY_CALLER = Set.of(
        "GET /api/v1/notices/mine", "GET /api/v1/campuses", "GET /api/v1/analytics/campuses", "GET /api/v1/compliance/overview",
        "GET /api/v1/me/payslips", "GET /api/v1/safeguarding-reports/assigned", "GET /api/v1/campuses/{campusId}/workflow-delegations",
        "GET /api/v1/timetable/me");

    /** Endpoints that are open without a sign-in by design (sign-in itself, invitations, the health probe). */
    private static boolean publicByDesign(String path) {
        return path.startsWith("/api/v1/auth/") || path.startsWith("/api/v1/invitations") || path.startsWith("/api/v1/public/")
            || path.startsWith("/api/v1/support/join") || path.startsWith("/api/v1/webhooks/in");
    }

    @Autowired
    @org.springframework.beans.factory.annotation.Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping mappings;

    private static String sectionId;

    private record Endpoint(HttpMethod method, String pattern) {
        String url() {
            return url(false);
        }

        /** With {@code real} the ids that name a campus, year, child, class or programme are the seeded ones, so a refusal is the permission check and not just "no such id". */
        String url(boolean real) {
            String u = pattern;
            u = u.replace("{month}", "2026-12").replace("{role}", "HEAD").replace("{date}", "2026-12-01");
            if (real) {
                u = u.replace("{campusId}", "12000000-0000-4000-8000-000000000001").replace("{yearId}", "15000000-0000-4000-8000-000000000001")
                    .replace("{studentId}", "13000000-0000-4000-8000-000000000020").replace("{personId}", "13000000-0000-4000-8000-000000000020")
                    .replace("{programmeId}", "14000000-0000-4000-8000-000000000001").replace("{sectionId}", sectionId);
            }
            return u.replaceAll("\\{[^}/]+}", UUID.randomUUID().toString());
        }

        String label() {
            return method + " " + pattern;
        }
    }

    private List<Endpoint> endpoints() {
        List<Endpoint> list = new ArrayList<>();
        for (RequestMappingInfo info : mappings.getHandlerMethods().keySet()) {
            if (info.getPathPatternsCondition() == null) {
                continue;
            }
            for (String p : info.getPathPatternsCondition().getPatternValues()) {
                if (!p.startsWith("/api/v1")) {
                    continue;
                }
                for (var m : info.getMethodsCondition().getMethods()) {
                    list.add(new Endpoint(HttpMethod.valueOf(m.name()), p));
                }
            }
        }
        return list;
    }

    @Test
    void everyEndpointRefusesTheUnknownAndNeverFailsOnMissingIds() throws Exception {
        ownerUpdate("""
            insert into person (id, tenant_id, school_ref, given_name) values ('13000000-0000-4000-8000-0000000a0009', '%1$s', 'SWEEP-9', 'Nobody') on conflict do nothing;
            insert into identity (tenant_id, person_id, issuer, subject, email)
              values ('%1$s', '13000000-0000-4000-8000-0000000a0009', 'dev', 'dev-sweep-nobody', 'dev-sweep-nobody@example.invalid') on conflict do nothing;
            """.formatted(TENANT));
        sectionId = ownerString("select md5('section-CBSE-K12-5-A')::uuid");
        List<Endpoint> all = endpoints();
        Assertions.assertTrue(all.size() > 400, "expected to find the API, found " + all.size());
        List<String> problems = new ArrayList<>();
        for (Endpoint e : all) {
            // 1. Not signed in.
            int anon = status(e, null);
            if (!publicByDesign(e.pattern()) && anon != 401) {
                problems.add("NO SIGN-IN got " + anon + ": " + e.label());
            }
            // 2. Signed in with no role and no children.
            int nobody = status(e, dev("dev-sweep-nobody"), true);
            String nobodyBody = lastBody;
            // Someone with no role must be refused everywhere except the named endpoints that are about themselves.
            boolean filtered = FILTERED_BY_CALLER.contains(e.label());
            if (filtered && !(nobody == 200 && nobodyBody.strip().equals("[]"))) {
                problems.add("NO ROLE should get an empty list (" + nobody + "): " + e.label());
            }
            if (!publicByDesign(e.pattern()) && !filtered && !OPEN_TO_ANY_SIGNED_IN_PERSON.contains(e.label()) && nobody >= 200 && nobody < 300) {
                problems.add("NO ROLE got " + nobody + " " + nobodyBody.substring(0, Math.min(150, nobodyBody.length())) + ": " + e.label());
            }
            if (nobody >= 500) {
                problems.add("NO ROLE got server error " + nobody + ": " + e.label());
            }
            // 3. A group administrator asking about things that do not exist.
            int admin = status(e, dev("dev-asha"));
            if (admin >= 500) {
                problems.add("ADMIN with missing ids got server error " + admin + ": " + e.label());
            }
        }
        Assertions.assertEquals(List.of(), problems, "endpoints that failed the sweep");
    }

    private int status(Endpoint e, String authorization) throws Exception {
        return status(e, authorization, false);
    }

    private int status(Endpoint e, String authorization, boolean real) throws Exception {
        var req = request(e.method(), e.url(real)).contentType(MediaType.APPLICATION_JSON).content("{}");
        if (authorization != null) {
            req = req.header("Authorization", authorization);
        }
        var res = mvc.perform(req).andReturn().getResponse();
        lastBody = res.getContentAsString();
        return res.getStatus();
    }

    private String lastBody = "";
}
