package com.schoomano;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import com.jayway.jsonpath.JsonPath;
import org.springframework.mock.web.MockMultipartFile;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B22: rooms booked without clashes by staff, maintenance problems reported and worked through by the campus office. */
class FacilityApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String CAMPUS = "12000000-0000-4000-8000-000000000001";
    static final String ROOM = "1f000000-0000-4000-8000-0000000000a1";
    static final String YEAR = "15000000-0000-4000-8000-000000000001";
    static final String ANAYA = "13000000-0000-4000-8000-000000000020";
    static final String YEAR2_ONLY = "13000000-0000-4000-8000-000000000021";

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String who, String body) {
        return b.header("Authorization", dev(who)).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, String who) {
        return b.header("Authorization", dev(who));
    }

    private static void staff(String id, String subject, String role) throws Exception {
        ownerUpdate("""
            insert into person (id, tenant_id, school_ref, given_name, family_name) values ('13000000-0000-4000-8000-000000000%1$s', '%2$s', 'STF-IT-%1$s', '%3$s', 'Staff')
              on conflict (id) do nothing;
            insert into identity (tenant_id, person_id, issuer, subject, email)
              values ('%2$s', '13000000-0000-4000-8000-000000000%1$s', 'dev', '%3$s', '%3$s@example.invalid') on conflict do nothing;
            insert into role_grant (tenant_id, person_id, role_key, scope_level, scope_id, reason)
              select '%2$s', '13000000-0000-4000-8000-000000000%1$s', '%4$s', 'CAMPUS', '%5$s', 'it'
               where not exists (select 1 from role_grant where person_id = '13000000-0000-4000-8000-000000000%1$s');
            """.formatted(id, TENANT, subject, role, CAMPUS));
    }

    private String create(String url, String who, String body) throws Exception {
        return mvc.perform(json(post(url), who, body)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    }

    private static String slot(java.time.OffsetDateTime from, long hours, long length) {
        return "\"startsAt\":\"" + from.plusHours(hours) + "\",\"endsAt\":\"" + from.plusHours(hours + length) + "\"";
    }

    @Test
    void staffBookRoomsWithoutClashesAndCampusWorksThroughProblems() throws Exception {
        staff("a01", "dev-fc-a01", "campus_admin");
        staff("a02", "dev-fc-a02", "teacher");
        staff("a03", "dev-fc-a03", "teacher");
        ownerUpdate("""
            insert into room (id, tenant_id, campus_id, code, name, capacity) values ('%s', '%s', '%s', 'ZZ-IT1', 'IT Hall', 40) on conflict do nothing
            """.formatted(ROOM, TENANT, CAMPUS));
        java.time.OffsetDateTime base = java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC).plusDays(3).withMinute(0).withSecond(0).withNano(0);
        String book = "/api/v1/rooms/" + ROOM + "/bookings";

        // Staff book; parents cannot; clashes, the past and day-long bookings are refused.
        mvc.perform(json(post(book), "dev-meera", "{\"purpose\":\"Party\"," + slot(base, 0, 2) + "}")).andExpect(status().isNotFound());
        String first = JsonPath.read(create(book, "dev-fc-a02", "{\"purpose\":\"Assembly rehearsal\"," + slot(base, 0, 2) + "}"), "$.id");
        mvc.perform(json(post(book), "dev-fc-a03", "{\"purpose\":\"Clash\"," + slot(base, 1, 2) + "}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("room_booked"));
        mvc.perform(json(post(book), "dev-fc-a03", "{\"purpose\":\"Past\"," + slot(base, -100, 2) + "}")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("invalid_time"));
        mvc.perform(json(post(book), "dev-fc-a03", "{\"purpose\":\"Too long\"," + slot(base, 5, 20) + "}")).andExpect(status().isBadRequest());
        String second = JsonPath.read(create(book, "dev-fc-a03", "{\"purpose\":\"Right after\"," + slot(base, 2, 1) + "}"), "$.id");

        // Everyone on the campus sees the bookings and which are theirs.
        String list = "/api/v1/campuses/" + CAMPUS + "/bookings?from=" + base.toLocalDate().minusDays(1) + "&to=" + base.toLocalDate().plusDays(2);
        mvc.perform(as(get(list), "dev-fc-a03")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.id=='" + first + "')].mine").value(false)).andExpect(jsonPath("$[?(@.id=='" + second + "')].mine").value(true));
        mvc.perform(as(get(list), "dev-meera")).andExpect(status().isNotFound());

        // Teachers cancel their own bookings only; the office can cancel any; a cancelled slot can be booked again.
        mvc.perform(post("/api/v1/bookings/" + first + "/cancel").header("Authorization", dev("dev-fc-a03"))).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/bookings/" + first + "/cancel").header("Authorization", dev("dev-fc-a02"))).andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("CANCELLED"));
        mvc.perform(post("/api/v1/bookings/" + first + "/cancel").header("Authorization", dev("dev-fc-a02"))).andExpect(status().isConflict());
        mvc.perform(post("/api/v1/bookings/" + second + "/cancel").header("Authorization", dev("dev-fc-a01"))).andExpect(status().isOk());
        create(book, "dev-fc-a03", "{\"purpose\":\"Reuse\"," + slot(base, 0, 3) + "}");

        // Problems: anyone on staff reports; only the office moves them forward, one step at a time, with a note at the end.
        String issues = "/api/v1/campuses/" + CAMPUS + "/maintenance";
        mvc.perform(json(post(issues), "dev-meera", "{\"title\":\"Broken fan\",\"priority\":\"NORMAL\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post(issues), "dev-fc-a02", "{\"title\":\"Broken fan\",\"priority\":\"HIGH\"}")).andExpect(status().isBadRequest());
        mvc.perform(json(post(issues), "dev-fc-a02", "{\"title\":\"Broken fan\",\"priority\":\"NORMAL\",\"roomId\":\"1f000000-0000-4000-8000-0000000000ff\"}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("unknown_room"));
        String issue = JsonPath.read(create(issues, "dev-fc-a02", "{\"title\":\"Broken fan\",\"priority\":\"URGENT\",\"roomId\":\"" + ROOM + "\"}"), "$.id");
        mvc.perform(as(get(issues + "?status=OPEN"), "dev-fc-a03")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.id=='" + issue + "')].roomName").value("IT Hall"));
        mvc.perform(post("/api/v1/maintenance/" + issue + "/start").header("Authorization", dev("dev-fc-a02"))).andExpect(status().isNotFound());
        mvc.perform(json(post("/api/v1/maintenance/" + issue + "/resolve"), "dev-fc-a01", "{\"resolution\":\"Replaced\"}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("not_in_progress"));
        mvc.perform(post("/api/v1/maintenance/" + issue + "/start").header("Authorization", dev("dev-fc-a01"))).andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("IN_PROGRESS"));
        mvc.perform(post("/api/v1/maintenance/" + issue + "/start").header("Authorization", dev("dev-fc-a01"))).andExpect(status().isConflict());
        mvc.perform(json(post("/api/v1/maintenance/" + issue + "/resolve"), "dev-fc-a01", "{\"resolution\":\"\"}")).andExpect(status().isBadRequest());
        mvc.perform(json(post("/api/v1/maintenance/" + issue + "/resolve"), "dev-fc-a01", "{\"resolution\":\"Replaced the capacitor\"}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("RESOLVED")).andExpect(jsonPath("$.resolution").value("Replaced the capacitor"));
        mvc.perform(as(get(issues + "?status=RESOLVED"), "dev-fc-a02")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.id=='" + issue + "')].status").value("RESOLVED"));
        mvc.perform(as(get(issues + "?status=BROKEN"), "dev-fc-a02")).andExpect(status().isBadRequest());
        mvc.perform(as(get(issues), "dev-other")).andExpect(status().isNotFound());
    }

    @Test
    void aWeeklyBookingTakesEveryWeekOrNoneAndTheWholeSeriesCanBeCancelled() throws Exception {
        staff("a01", "dev-fc-a01", "campus_admin");
        staff("a02", "dev-fc-a02", "teacher");
        staff("a03", "dev-fc-a03", "teacher");
        ownerUpdate("""
            insert into room (id, tenant_id, campus_id, code, name, capacity) values ('%s', '%s', '%s', 'ZZ-IT1', 'IT Hall', 40) on conflict do nothing
            """.formatted(ROOM, TENANT, CAMPUS));
        java.time.OffsetDateTime base = java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC).plusDays(30).withMinute(0).withSecond(0).withNano(0);
        String weekly = "/api/v1/rooms/" + ROOM + "/bookings/recurring";

        // Teachers book three weeks at once; parents cannot; two to twelve weeks only.
        mvc.perform(json(post(weekly), "dev-meera", "{\"purpose\":\"Club\",\"weeks\":3," + slot(base, 0, 2) + "}")).andExpect(status().isNotFound());
        mvc.perform(json(post(weekly), "dev-fc-a02", "{\"purpose\":\"Club\",\"weeks\":1," + slot(base, 0, 2) + "}")).andExpect(status().isBadRequest());
        mvc.perform(json(post(weekly), "dev-fc-a02", "{\"purpose\":\"Club\",\"weeks\":13," + slot(base, 0, 2) + "}")).andExpect(status().isBadRequest());
        String made = create(weekly, "dev-fc-a02", "{\"purpose\":\"Club\",\"weeks\":3," + slot(base, 0, 2) + "}");
        String series = JsonPath.read(made, "$.seriesId");
        assertEquals(3, (Integer) JsonPath.read(made, "$.bookings.length()"));
        assertEquals(series, JsonPath.read(made, "$.bookings[2].seriesId"));
        assertEquals(base.plusWeeks(2).toInstant().toString(), java.time.OffsetDateTime.parse(JsonPath.read(made, "$.bookings[2].startsAt")).toInstant().toString());

        // A clash in the second week stops the whole series: nothing from it is booked, and the answer names the date.
        mvc.perform(json(post(weekly), "dev-fc-a03", "{\"purpose\":\"Clash weekly\",\"weeks\":3," + slot(base.minusDays(7), 1, 2) + "}"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("room_booked"))
            .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("Nothing was booked")));
        String list = "/api/v1/campuses/" + CAMPUS + "/bookings?from=" + base.toLocalDate().minusDays(9) + "&to=" + base.toLocalDate().plusDays(16);
        mvc.perform(as(get(list), "dev-fc-a02")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.purpose=='Clash weekly')]").isEmpty())
            .andExpect(jsonPath("$[?(@.seriesId=='" + series + "')].status").value(org.hamcrest.Matchers.hasSize(3)));

        // Only the person who booked, or the office, cancels the series; the second cancel finds nothing left.
        String cancel = "/api/v1/booking-series/" + series + "/cancel";
        mvc.perform(post(cancel).header("Authorization", dev("dev-fc-a03"))).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/booking-series/1f000000-0000-4000-8000-0000000000ff/cancel").header("Authorization", dev("dev-fc-a01"))).andExpect(status().isNotFound());
        mvc.perform(post(cancel).header("Authorization", dev("dev-fc-a01"))).andExpect(status().isOk()).andExpect(jsonPath("$.cancelled").value(3));
        mvc.perform(post(cancel).header("Authorization", dev("dev-fc-a02"))).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("already_cancelled"));
        mvc.perform(as(get(list), "dev-fc-a02")).andExpect(jsonPath("$[?(@.seriesId=='" + series + "')]").isEmpty());
    }

    @Test
    void bookingsOfAnApprovalRoomWaitForTheOfficeWhichApprovesOrRejects() throws Exception {
        staff("a01", "dev-fc-a01", "campus_admin");
        staff("a02", "dev-fc-a02", "teacher");
        staff("a03", "dev-fc-a03", "teacher");
        String room = "1f000000-0000-4000-8000-0000000000a2";
        ownerUpdate("""
            insert into room (id, tenant_id, campus_id, code, name, capacity) values ('%s', '%s', '%s', 'ZZ-IT2', 'IT Approval Hall', 40) on conflict do nothing
            """.formatted(room, TENANT, CAMPUS));
        java.time.OffsetDateTime base = java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC).plusDays(70).withMinute(0).withSecond(0).withNano(0);
        String setting = "/api/v1/rooms/" + room + "/approval";
        String book = "/api/v1/rooms/" + room + "/bookings";
        String list = "/api/v1/campuses/" + CAMPUS + "/bookings?from=" + base.toLocalDate().minusDays(1) + "&to=" + base.toLocalDate().plusDays(20);

        // Only the office switches the rule on; teachers then wait, the office does not.
        mvc.perform(json(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(setting), "dev-fc-a02", "{\"required\":true}")).andExpect(status().isNotFound());
        mvc.perform(json(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(setting), "dev-fc-a01", "{\"required\":true}")).andExpect(status().isOk());
        mvc.perform(as(get("/api/v1/campuses/" + CAMPUS + "/room-approval"), "dev-fc-a02")).andExpect(jsonPath("$[0]").value(room));
        String first = create(book, "dev-fc-a02", "{\"purpose\":\"Talk\"," + slot(base, 0, 2) + "}");
        assertEquals("PENDING", JsonPath.read(first, "$.status"));
        String id = JsonPath.read(first, "$.id");
        String own = create(book, "dev-fc-a01", "{\"purpose\":\"Office\"," + slot(base, 10, 2) + "}");
        assertEquals("BOOKED", JsonPath.read(own, "$.status"));

        // A waiting booking does not hold the slot, so a second teacher may ask for it too.
        String second = create(book, "dev-fc-a03", "{\"purpose\":\"Rival\"," + slot(base, 0, 2) + "}");
        String rival = JsonPath.read(second, "$.id");

        // Teachers cannot decide; the office approves one, and the other can then no longer be approved.
        mvc.perform(json(post("/api/v1/bookings/" + id + "/approve"), "dev-fc-a03", "{}")).andExpect(status().isNotFound());
        mvc.perform(json(post("/api/v1/bookings/" + id + "/approve"), "dev-fc-a01", "{}")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("BOOKED"));
        mvc.perform(json(post("/api/v1/bookings/" + rival + "/approve"), "dev-fc-a01", "{}")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("room_booked"));
        mvc.perform(json(post("/api/v1/bookings/" + rival + "/reject"), "dev-fc-a01", "{\"note\":\"Taken\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REJECTED")).andExpect(jsonPath("$.decisionNote").value("Taken"));
        mvc.perform(json(post("/api/v1/bookings/" + rival + "/reject"), "dev-fc-a01", "{}")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("not_pending"));
        mvc.perform(as(get(list), "dev-fc-a02")).andExpect(jsonPath("$[?(@.purpose=='Rival')]").isEmpty());
        String told = "select count(*) from notice n join notice_delivery d on d.notice_id = n.id where n.kind = 'OPERATIONS' and d.channel = 'IN_APP' and d.recipient_person_id = '13000000-0000-4000-8000-000000000%s' and n.title = '%s'";
        org.junit.jupiter.api.Assertions.assertEquals(1, ownerCount(told.formatted("a02", "Booking approved: Talk")));
        org.junit.jupiter.api.Assertions.assertEquals(1, ownerCount(told.formatted("a03", "Booking not approved: Rival")));

        // A weekly request waits as a whole and is decided as a whole.
        String made = create("/api/v1/rooms/" + room + "/bookings/recurring", "dev-fc-a02", "{\"purpose\":\"Weekly\",\"weeks\":2," + slot(base, 48, 2) + "}");
        String series = JsonPath.read(made, "$.seriesId");
        assertEquals("PENDING", JsonPath.read(made, "$.bookings[1].status"));
        mvc.perform(post("/api/v1/booking-series/" + series + "/approve").header("Authorization", dev("dev-fc-a02")).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isNotFound());
        mvc.perform(json(post("/api/v1/booking-series/" + series + "/approve"), "dev-fc-a01", "{}")).andExpect(status().isOk()).andExpect(jsonPath("$.decided").value(2));
        org.junit.jupiter.api.Assertions.assertEquals(1, ownerCount(told.formatted("a02", "Booking approved: Weekly")));
        mvc.perform(as(get(list), "dev-fc-a02")).andExpect(jsonPath("$[?(@.seriesId=='" + series + "')].status").value(org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is("BOOKED"))));

        // A weekly request can also be turned down as a whole, and the booker is told.
        String turned = JsonPath.read(create("/api/v1/rooms/" + room + "/bookings/recurring", "dev-fc-a02", "{\"purpose\":\"Turned down\",\"weeks\":2," + slot(base, 300, 2) + "}"), "$.seriesId");
        mvc.perform(post("/api/v1/booking-series/" + turned + "/reject").header("Authorization", dev("dev-fc-a02")).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isNotFound());
        mvc.perform(json(post("/api/v1/booking-series/" + turned + "/reject"), "dev-fc-a01", "{\"note\":\"Room is closed\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.decided").value(2));
        mvc.perform(json(post("/api/v1/booking-series/" + turned + "/reject"), "dev-fc-a01", "{}")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("not_pending"));
        mvc.perform(as(get(list), "dev-fc-a02")).andExpect(jsonPath("$[?(@.seriesId=='" + turned + "')]").isEmpty());

        // A waiting booking can be withdrawn by whoever asked; then the rule is switched off again.
        String waiting = create(book, "dev-fc-a03", "{\"purpose\":\"Withdrawn\"," + slot(base, 100, 1) + "}");
        mvc.perform(post("/api/v1/bookings/" + JsonPath.read(waiting, "$.id") + "/cancel").header("Authorization", dev("dev-fc-a03"))).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        mvc.perform(json(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(setting), "dev-fc-a01", "{\"required\":false}")).andExpect(status().isOk());
        mvc.perform(as(get("/api/v1/campuses/" + CAMPUS + "/room-approval"), "dev-fc-a02")).andExpect(jsonPath("$").isEmpty());
    }

    @Test
    void theOfficeKeepsAListOfWhatEachRoomHas() throws Exception {
        staff("a01", "dev-fc-a01", "campus_admin");
        staff("a02", "dev-fc-a02", "teacher");
        ownerUpdate("""
            insert into room (id, tenant_id, campus_id, code, name, capacity) values ('%s', '%s', '%s', 'ZZ-IT1', 'IT Hall', 40) on conflict do nothing
            """.formatted(ROOM, TENANT, CAMPUS));
        String put = "/api/v1/rooms/" + ROOM + "/equipment";
        mvc.perform(json(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(put), "dev-fc-a02", "{\"item\":\"Projector\",\"quantity\":1}"))
            .andExpect(status().isNotFound());
        mvc.perform(json(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(put), "dev-fc-a01", "{\"item\":\"Projector\",\"quantity\":0}"))
            .andExpect(status().isBadRequest());
        mvc.perform(json(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(put), "dev-fc-a01", "{\"item\":\" \",\"quantity\":2}"))
            .andExpect(status().isBadRequest());
        String first = JsonPath.read(mvc.perform(json(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(put), "dev-fc-a01", "{\"item\":\"Projector\",\"quantity\":1}"))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.id");
        // The same item in another letter case changes the count rather than adding a second line.
        mvc.perform(json(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(put), "dev-fc-a01", "{\"item\":\"projector\",\"quantity\":3}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(first)).andExpect(jsonPath("$.quantity").value(3))
            .andExpect(jsonPath("$.item").value("Projector"));
        String list = "/api/v1/campuses/" + CAMPUS + "/room-equipment";
        mvc.perform(as(get(list), "dev-fc-a02")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.roomId=='" + ROOM + "')]").value(org.hamcrest.Matchers.hasSize(1)))
            .andExpect(jsonPath("$[?(@.roomId=='" + ROOM + "')].quantity").value(org.hamcrest.Matchers.hasItem(3)));
        mvc.perform(as(get(list), "dev-other")).andExpect(status().isNotFound());
        mvc.perform(as(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/v1/room-equipment/" + first), "dev-fc-a02")).andExpect(status().isNotFound());
        mvc.perform(as(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/v1/room-equipment/" + first), "dev-fc-a01")).andExpect(status().isNoContent());
        mvc.perform(as(get(list), "dev-fc-a02")).andExpect(jsonPath("$[?(@.roomId=='" + ROOM + "')]").isEmpty());
    }

    @Test
    void aProblemCanHavePhotosThatAreKeptAndCapped() throws Exception {
        staff("a01", "dev-fc-a01", "campus_admin");
        staff("a02", "dev-fc-a02", "teacher");
        staff("a03", "dev-fc-a03", "teacher");
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a, 1, 2, 3};
        String issue = JsonPath.read(create("/api/v1/campuses/" + CAMPUS + "/maintenance", "dev-fc-a02", "{\"title\":\"Leaking tap\",\"priority\":\"NORMAL\"}"), "$.id");
        String photos = "/api/v1/maintenance/" + issue + "/photos";

        // Only the reporter or the office adds; it must be a real picture.
        mvc.perform(multipart(photos).file(new MockMultipartFile("file", "tap.png", "image/png", png)).header("Authorization", dev("dev-fc-a03"))).andExpect(status().isNotFound());
        mvc.perform(multipart(photos).file(new MockMultipartFile("file", "tap.png", "image/png", "<html>x</html>".getBytes())).header("Authorization", dev("dev-fc-a02")))
            .andExpect(status().isBadRequest());
        mvc.perform(multipart(photos).file(new MockMultipartFile("file", "tap.pdf", "application/pdf", "%PDF-1.4 x".getBytes())).header("Authorization", dev("dev-fc-a02")))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("photos_only"));
        String photo = JsonPath.read(mvc.perform(multipart(photos).file(new MockMultipartFile("file", "../tap.png", "image/png", png)).header("Authorization", dev("dev-fc-a02")))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.photos.length()").value(1)).andExpect(jsonPath("$.photos[0].fileName").value("tap.png"))
            .andReturn().getResponse().getContentAsString(), "$.photos[0].id");
        mvc.perform(multipart(photos).file(new MockMultipartFile("file", "office.png", "image/png", png)).header("Authorization", dev("dev-fc-a01"))).andExpect(status().isCreated());

        // Everyone with facilities access sees and downloads it as an attachment; others see nothing.
        byte[] got = mvc.perform(as(get(photos + "/" + photo), "dev-fc-a03")).andExpect(status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("X-Content-Type-Options", "nosniff"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Content-Disposition", org.hamcrest.Matchers.startsWith("attachment")))
            .andReturn().getResponse().getContentAsByteArray();
        org.junit.jupiter.api.Assertions.assertArrayEquals(png, got);
        mvc.perform(as(get(photos + "/" + photo), "dev-other")).andExpect(status().isNotFound());
        mvc.perform(as(get(photos + "/" + photo), "dev-meera")).andExpect(status().isNotFound());
        mvc.perform(as(get("/api/v1/campuses/" + CAMPUS + "/maintenance"), "dev-fc-a03"))
            .andExpect(jsonPath("$[?(@.id=='" + issue + "')].photos.length()").value(org.hamcrest.Matchers.hasItem(2)));

        // Five at most, and none once it is resolved.
        for (int i = 0; i < 3; i++) {
            mvc.perform(multipart(photos).file(new MockMultipartFile("file", "p" + i + ".png", "image/png", png)).header("Authorization", dev("dev-fc-a02"))).andExpect(status().isCreated());
        }
        mvc.perform(multipart(photos).file(new MockMultipartFile("file", "p6.png", "image/png", png)).header("Authorization", dev("dev-fc-a02")))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("too_many_photos"));
        String other = JsonPath.read(create("/api/v1/campuses/" + CAMPUS + "/maintenance", "dev-fc-a02", "{\"title\":\"Cracked glass\",\"priority\":\"LOW\"}"), "$.id");
        mvc.perform(post("/api/v1/maintenance/" + other + "/start").header("Authorization", dev("dev-fc-a01"))).andExpect(status().isOk());
        mvc.perform(json(post("/api/v1/maintenance/" + other + "/resolve"), "dev-fc-a01", "{\"resolution\":\"Replaced the pane\"}")).andExpect(status().isOk());
        mvc.perform(multipart("/api/v1/maintenance/" + other + "/photos").file(new MockMultipartFile("file", "late.png", "image/png", png)).header("Authorization", dev("dev-fc-a02")))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("already_resolved"));
    }

    @org.springframework.beans.factory.annotation.Autowired
    com.schoomano.api.PlannedMaintenanceRaiser raiser;

    @Test
    void plannedJobsRaiseARequestWhenDueAndCanBeStopped() throws Exception {
        staff("a01", "dev-fc-a01", "campus_admin");
        staff("a02", "dev-fc-a02", "teacher");
        String plans = "/api/v1/campuses/" + CAMPUS + "/maintenance-plans";
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
        String ok = "{\"title\":\"Service fire extinguishers\",\"priority\":\"URGENT\",\"everyDays\":180,\"firstDue\":\"" + today + "\"}";

        // The office plans; teachers can look but not plan; sensible intervals and dates only.
        mvc.perform(json(post(plans), "dev-fc-a02", ok)).andExpect(status().isNotFound());
        mvc.perform(json(post(plans), "dev-fc-a01", ok.replace("180", "3"))).andExpect(status().isBadRequest());
        mvc.perform(json(post(plans), "dev-fc-a01", ok.replace(today.toString(), today.minusDays(2).toString()))).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("invalid_date"));
        String plan = JsonPath.read(create(plans, "dev-fc-a01", ok), "$.id");
        mvc.perform(as(get(plans), "dev-fc-a02")).andExpect(status().isOk()).andExpect(jsonPath("$[0].title").value("Service fire extinguishers"))
            .andExpect(jsonPath("$[0].nextDue").value(today.toString()));

        // When the day comes a request is raised once, and the plan moves on.
        assertEquals(1, raiser.runOnce());
        mvc.perform(as(get("/api/v1/campuses/" + CAMPUS + "/maintenance"), "dev-fc-a02"))
            .andExpect(jsonPath("$[?(@.title=='Service fire extinguishers')].priority").value(org.hamcrest.Matchers.hasItem("URGENT")));
        assertEquals(0, raiser.runOnce());
        mvc.perform(as(get(plans), "dev-fc-a02")).andExpect(jsonPath("$[0].nextDue").value(today.plusDays(180).toString()));

        // Stopping is permanent.
        mvc.perform(post("/api/v1/maintenance-plans/" + plan + "/stop").header("Authorization", dev("dev-fc-a02"))).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/maintenance-plans/" + plan + "/stop").header("Authorization", dev("dev-fc-a01"))).andExpect(status().isOk())
            .andExpect(jsonPath("$.active").value(false));
        mvc.perform(post("/api/v1/maintenance-plans/" + plan + "/stop").header("Authorization", dev("dev-fc-a01"))).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("already_stopped"));
    }

    @Test
    void requestsAreGivenToNamedStaffAndTheReporterIsToldWhenItIsResolved() throws Exception {
        staff("a01", "dev-fc-a01", "campus_admin");
        staff("a02", "dev-fc-a02", "teacher");
        staff("a03", "dev-fc-a03", "teacher");
        String a03 = "13000000-0000-4000-8000-000000000a03";
        String a02 = "13000000-0000-4000-8000-000000000a02";
        ownerUpdate("""
            insert into staff_profile (tenant_id, person_id, campus_id, employee_no, designation, employment_type, joined_on)
              values ('%s', '%s', '%s', 'ZZ-FC-A03', 'Caretaker', 'FULL_TIME', '2020-01-01') on conflict do nothing
            """.formatted(TENANT, a03, CAMPUS));
        String issues = "/api/v1/campuses/" + CAMPUS + "/maintenance";
        String issue = JsonPath.read(create(issues, "dev-fc-a02", "{\"title\":\"Dripping tap IT\",\"priority\":\"NORMAL\"}"), "$.id");
        String assign = "/api/v1/maintenance/" + issue + "/assign";
        mvc.perform(as(get(issues + "/assignees"), "dev-fc-a02")).andExpect(status().isNotFound());
        mvc.perform(as(get(issues + "/assignees"), "dev-fc-a01")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.personId=='" + a03 + "')].designation").value("Caretaker"))
            .andExpect(jsonPath("$[?(@.personId=='" + a02 + "')]").isEmpty());

        // Only the office assigns; the person must be active staff of the campus.
        mvc.perform(json(post(assign), "dev-fc-a02", "{\"personId\":\"" + a03 + "\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post(assign), "dev-meera", "{\"personId\":\"" + a03 + "\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post(assign), "dev-fc-a01", "{\"personId\":\"" + a02 + "\"}")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("invalid_assignee"));
        mvc.perform(json(post(assign), "dev-fc-a01", "{\"personId\":\"" + a03 + "\"}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.assignedToId").value(a03));
        org.junit.jupiter.api.Assertions.assertEquals(1, ownerCount("select count(*) from notice n join notice_delivery d on d.notice_id = n.id"
            + " where n.kind = 'OPERATIONS' and d.channel = 'IN_APP' and d.recipient_person_id = '" + a03 + "' and n.title = 'A request was given to you: Dripping tap IT'"));
        mvc.perform(as(get(issues), "dev-fc-a02")).andExpect(jsonPath("$[?(@.id=='" + issue + "')].assignedToId").value(a03));

        // It can be taken back, then given again.
        mvc.perform(json(post(assign), "dev-fc-a01", "{}")).andExpect(status().isOk()).andExpect(jsonPath("$.assignedToId").doesNotExist());
        mvc.perform(json(post(assign), "dev-fc-a01", "{\"personId\":\"" + a03 + "\"}")).andExpect(status().isOk());

        // Resolving tells whoever reported it; a resolved request keeps its assignee.
        mvc.perform(post("/api/v1/maintenance/" + issue + "/start").header("Authorization", dev("dev-fc-a01"))).andExpect(status().isOk());
        mvc.perform(json(post("/api/v1/maintenance/" + issue + "/resolve"), "dev-fc-a01", "{\"resolution\":\"New washer\"}")).andExpect(status().isOk());
        org.junit.jupiter.api.Assertions.assertEquals(1, ownerCount("select count(*) from notice n join notice_delivery d on d.notice_id = n.id"
            + " where n.kind = 'OPERATIONS' and d.channel = 'IN_APP' and d.recipient_person_id = '" + a02 + "' and n.title = 'Your request is resolved: Dripping tap IT'"));
        mvc.perform(json(post(assign), "dev-fc-a01", "{}")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("already_resolved"));
        org.junit.jupiter.api.Assertions.assertEquals(3, ownerCount("select count(*) from audit_event where action = 'facility.issue_assigned' and resource_id = '" + issue + "'"));
    }
}
