package com.schoomano.security;

import java.util.List;
import java.util.Set;

/** Which named group of routes a request path belongs to, so a key can be limited to some groups. */
public final class ApiKeyScopes {

    /** The groups a key can be limited to. Kept in step with the check on api_key.scopes. */
    public static final List<String> GROUPS =
        List.of("students", "attendance", "fees", "academics", "staff", "visitors", "activities", "transport", "notices");

    /** Routes every key may call whatever its groups are. */
    private static final Set<String> ALWAYS = Set.of("me", "health", "ping");

    private static final Set<String> CONTAINERS = Set.of("campuses", "academic-years", "sections", "classes", "years");

    private ApiKeyScopes() { }

    /** The route's own name: for /campuses/{id}/fees it is "fees"; for /students/{id} it is "students". */
    static String segment(String path) {
        String p = path.startsWith("/api/v1/") ? path.substring(8) : path;
        String[] parts = p.split("/");
        if (parts.length >= 3 && CONTAINERS.contains(parts[0])) {
            return parts[2];
        }
        return parts.length == 0 ? "" : parts[0];
    }

    /** The group of a path, or null when it belongs to none (which only a key without groups may call). */
    public static String groupOf(String path) {
        String s = segment(path).toLowerCase(java.util.Locale.ROOT);
        if (has(s, "visit", "gate-pass", "standing-pass")) return "visitors";
        if (has(s, "attendance")) return "attendance";
        if (has(s, "fee", "invoice", "payment", "receipt")) return "fees";
        if (has(s, "activit", "house")) return "activities";
        if (has(s, "trip", "route", "vehicle", "transport")) return "transport";
        if (has(s, "staff", "leave")) return "staff";
        if (has(s, "notice", "announcement")) return "notices";
        if (has(s, "academic", "timetable", "assessment", "exam", "curriculum", "homework", "report-card", "subject")) return "academics";
        if (has(s, "student", "guardian", "household", "enrol", "admission")) return "students";
        return null;
    }

    /** Whether a key limited to these groups may call this path. */
    public static boolean allows(List<String> scopes, String path) {
        if (scopes.isEmpty() || ALWAYS.contains(segment(path))) {
            return true;
        }
        String g = groupOf(path);
        return g != null && scopes.contains(g);
    }

    private static boolean has(String s, String... needles) {
        for (String n : needles) {
            if (s.contains(n)) {
                return true;
            }
        }
        return false;
    }
}
