package ge.opensoft.openservice;

import static ge.opensoft.openservice.EmployeeCasesAcceptance.result;
import static ge.opensoft.openservice.ServiceStatusAcceptance.at;
import static ge.opensoft.openservice.ServiceStatusAcceptance.settingsPath;
import static ge.opensoft.openservice.Values.*;
import static ge.opensoft.openservice.WorkflowSupport.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import java.util.regex.Pattern;

/** An outage on a published service reaches the employees who follow its offerings, and staff can narrow it. */
final class ServiceOfferingsAcceptance {
    private static final String WEB_FAN = "OfferingWebFan", BOTH = "OfferingBothFan", MOBILE_FAN = "OfferingMobileFan", READER = "OfferingReader",
            OPERATOR = "OfferingOperator", BOARD = "/api/openservice/service-status";
    private final WorkflowSupport h;

    private ServiceOfferingsAcceptance(WorkflowSupport h) {
        this.h = h;
    }

    static void run(WorkflowSupport h) throws Exception {
        new ServiceOfferingsAcceptance(h).journey();
    }

    private Map<String, Object> settings(String ci, Map<String, Object> body) throws Exception {
        return result(h.json("POST", settingsPath(ci), body, auth("admin")));
    }

    private static Map<String, Object> body(int revision, String label, boolean published, Object parent) {
        var body = map("revision", revision, "label", label, "details", true, "published", published);
        if (parent != null) body.put("offering_of", parent);
        return body;
    }

    private int refused(String ci, Map<String, Object> body) throws Exception {
        return h.json("POST", settingsPath(ci), body, auth("admin")).statusCode();
    }

    private Map<String, Object> view(String ci, String user) throws Exception {
        return result(h.get(BOARD + "/" + ci, auth(user)));
    }

    private Map<String, Object> outage(String ci, String kind, long begin, long end, String summary) throws Exception {
        var body = ServiceOutagesAcceptance.body(kind, at(begin), end == 0 ? "" : at(end));
        body.put("summary", summary);
        return result(h.json("POST", ServiceOutagesAcceptance.api(ci), body, auth(OPERATOR)));
    }

    private Map<String, Object> remove(String ci, String outage, String offering, String user) throws Exception {
        var command = ServiceOutagesAcceptance.command(h, ci, outage, "remove_offering");
        command.put("offering", offering);
        command.put("evidence", "Mobile mail kept working");
        var response = h.json("POST", ServiceOutagesAcceptance.api(ci), command, auth(user));
        return map("status", response.statusCode(), "body", html(response));
    }

    private List<String> notices(String user) throws Exception {
        var messages = new ArrayList<String>();
        for (var notice : SlaAlertsAcceptance.notices(h, user))
            if (notice.get("message").toString().startsWith("Mail")) messages.add(notice.get("message").toString());
        // Notices created in one transaction share a timestamp, so compare them in a fixed order.
        Collections.sort(messages);
        return messages;
    }

    private static List<Object> ids(Object rows) {
        return objects(rows).stream().map(row -> row.get("record_id")).toList();
    }

    private static Map<String, Object> entry(Map<String, Object> page, String outage) {
        return objects(page.get("outages")).stream().filter(row -> row.get("outage_id").equals(outage)).findFirst().orElseThrow();
    }

    private void journey() throws Exception {
        for (var account : List.of(List.of(WEB_FAN, "requester"), List.of(BOTH, "requester"), List.of(MOBILE_FAN, "requester"), List.of(READER, "reader"), List.of(OPERATOR, "agent")))
            h.account(account.get(0), account.get(1));
        String mail = ServiceOutagesAcceptance.ci(h), web = ServiceOutagesAcceptance.ci(h), mobile = ServiceOutagesAcceptance.ci(h),
                archive = ServiceOutagesAcceptance.ci(h), calendar = ServiceOutagesAcceptance.ci(h), late = ServiceOutagesAcceptance.ci(h),
                hidden = ServiceOutagesAcceptance.ci(h);
        long now = System.currentTimeMillis();

        // The administrator links published offerings one level under a published service.
        settings(mail, body(0, "Mail", true, null));
        settings(calendar, body(0, "Calendar", true, ""));
        settings(hidden, body(0, "Hidden", false, null));
        assertEquals(400, refused(web, body(0, "Mail web", true, web)));
        assertEquals(400, refused(web, body(0, "Mail web", true, hidden)));
        assertEquals(400, refused(web, body(0, "Mail web", true, id())));
        assertEquals(400, refused(web, body(0, "Mail web", true, "MAIL")));
        assertEquals(400, refused(web, body(0, "Mail web", true, 7)));
        assertEquals(403, h.json("POST", settingsPath(web), body(0, "Mail web", true, mail), auth(OPERATOR)).statusCode());
        var linked = settings(web, body(0, "Mail web", true, mail));
        assertEquals(mail, linked.get("offering_of"));
        assertEquals(List.of(calendar, mail), ids(linked.get("parents")).stream().filter(List.of(calendar, mail)::contains).toList());
        assertFalse(ids(linked.get("parents")).contains(web));
        settings(mobile, body(0, "Mail mobile", true, mail));
        // An unpublished offering is affected but never announced.
        settings(archive, body(0, "Mail archive", false, mail));
        assertEquals(List.of(archive, mobile, web), ids(settings(mail, body(1, "Mail", true, null)).get("offerings")));
        assertFalse(ids(settings(calendar, body(1, "Calendar", true, null)).get("parents")).contains(web));
        // No nesting: an offering cannot take offerings, and a service with offerings cannot become one.
        assertEquals(400, refused(calendar, body(2, "Calendar", true, web)));
        var nested = h.json("POST", settingsPath(mail), body(2, "Mail", true, calendar), auth("admin"));
        assertEquals(400, nested.statusCode());
        assertTrue(html(nested).contains("A service with offerings cannot become an offering"), html(nested));
        // Leaving out offering_of keeps the parent, even after the parent is unpublished.
        settings(mail, body(2, "Mail", false, null));
        assertEquals(mail, settings(web, body(1, "Mail web", true, null)).get("offering_of"));
        settings(mail, body(3, "Mail", true, null));

        for (var follow : List.of(List.of(WEB_FAN, web), List.of(BOTH, mail), List.of(BOTH, web), List.of(MOBILE_FAN, mobile)))
            result(h.json("POST", BOARD + "/" + follow.get(1), map("following", true), auth(follow.get(0))));

        // An outage recorded on the service affects every offering it has at that moment.
        var recorded = outage(mail, "outage", now - 600_000, 0, "Mail servers unreachable");
        String outage = recorded.get("outage_id").toString();
        var affected = objects(entry(recorded, outage).get("affected"));
        assertEquals(List.of("Mail archive", "Mail mobile", "Mail web"), affected.stream().map(row -> row.get("label")).toList());
        assertEquals(List.of("Mail web: Outage since " + at(now - 600_000) + "."), notices(WEB_FAN));
        assertEquals(List.of("Mail mobile: Outage since " + at(now - 600_000) + "."), notices(MOBILE_FAN));
        var notice = SlaAlertsAcceptance.notices(h, WEB_FAN).stream().filter(n -> n.get("message").toString().startsWith("Mail web")).findFirst().orElseThrow();
        assertEquals("/service-status/" + web, result(h.get("/api/openservice/notifications/" + notice.get("notice_id") + "/context", auth(WEB_FAN))).get("url"));
        // A person who follows the service and an offering hears once, under the service.
        assertEquals(List.of("Mail: Outage since " + at(now - 600_000) + "."), notices(BOTH));

        // Employees see the offering affected, and the service lists its offerings with their status.
        var webView = view(web, WEB_FAN);
        assertEquals("outage", webView.get("status"));
        assertEquals(map("record_id", mail, "label", "Mail"), webView.get("offering_of"));
        assertEquals("Mail servers unreachable", objects(webView.get("entries")).getFirst().get("message"));
        var mailView = view(mail, READER);
        assertEquals(List.of(mobile, web), ids(mailView.get("offerings")));
        assertEquals(List.of("outage", "outage"), objects(mailView.get("offerings")).stream().map(row -> row.get("status")).toList());
        assertEquals(map(), mailView.get("offering_of"));
        var board = result(h.get(BOARD, auth(READER)));
        assertTrue(objects(board.get("current")).stream().anyMatch(row -> row.get("record_id").equals(web)));

        // Staff see the inherited entry on the offering, act on it at the service, and it counts toward the offering's availability.
        var webStaff = result(h.get(ServiceOutagesAcceptance.api(web), auth(OPERATOR)));
        assertEquals(mail, entry(webStaff, outage).get("record_id"));
        assertEquals("outage", webStaff.get("current_status"));
        assertTrue(((Number) object(webStaff.get("report")).get("unplanned_ms")).longValue() >= 600_000);
        var stray = ServiceOutagesAcceptance.command(h, web, outage, "close");
        stray.put("end", at(now));
        assertEquals(404, h.json("POST", ServiceOutagesAcceptance.api(web), stray, auth(OPERATOR)).statusCode());
        var page = h.get("/record/cmdb_ci/" + web + "/outages", auth(OPERATOR));
        assertTrue(html(page).contains("Recorded on the parent service"), html(page));
        assertFalse(html(page).contains("Record recovery for Mail servers unreachable"));
        var mailPage = html(h.get("/record/cmdb_ci/" + mail + "/outages", auth(OPERATOR)));
        assertTrue(mailPage.contains("Affected offerings: Mail archive, Mail mobile, Mail web."), mailPage);
        assertTrue(mailPage.contains("Remove Mail mobile from Mail servers unreachable"));

        // An offering linked after the outage began is not added to it, as in Brazil.
        settings(late, body(0, "Mail late", true, mail));
        assertEquals("no_issues", view(late, READER).get("status"));

        // Staff remove an offering the outage does not affect; its followers hear the entry is withdrawn.
        assertEquals(403, remove(mail, outage, mobile, MOBILE_FAN).get("status"));
        assertEquals(200, remove(mail, outage, mobile, OPERATOR).get("status"));
        assertEquals(List.of("Mail mobile: Outage entry withdrawn.", "Mail mobile: Outage since " + at(now - 600_000) + "."), notices(MOBILE_FAN));
        assertEquals("no_issues", view(mobile, MOBILE_FAN).get("status"));
        assertEquals(List.of("Mail archive", "Mail web"), objects(entry(result(h.get(ServiceOutagesAcceptance.api(mail), auth(OPERATOR))), outage).get("affected")).stream().map(row -> row.get("label")).toList());
        var repeat = remove(mail, outage, mobile, OPERATOR);
        assertEquals(404, repeat.get("status"));
        assertTrue(repeat.get("body").toString().contains("This offering is not affected by the outage"));
        try (var db = h.store.open()) {
            var detail = object(db.one("SELECT detail FROM os_outage_history WHERE outage_id=? AND revision=2", outage).get("detail"));
            assertEquals(List.of("remove_offering", mobile, "Mobile mail kept working", OPERATOR), List.of(detail.get("operation"), detail.get("offering"), detail.get("evidence"), detail.get("actor")));
        }

        // Recovery on the service ends it for the remaining offerings.
        ServiceOutagesAcceptance.close(h, mail, outage, at(now - 60_000));
        assertEquals(List.of("Mail web: Outage ended at " + at(now - 60_000) + ".", "Mail web: Outage since " + at(now - 600_000) + "."), notices(WEB_FAN));
        assertEquals(List.of("Mail: Outage ended at " + at(now - 60_000) + ".", "Mail: Outage since " + at(now - 600_000) + "."), notices(BOTH));
        assertEquals(2, notices(MOBILE_FAN).size());
        var ended = view(web, WEB_FAN);
        assertEquals("no_issues", ended.get("status"));
        assertEquals("outage", ((Map<?, ?>) objects(ended.get("days")).getLast()).get("status"));
        // Removing an offering from a cancelled entry is refused.
        String planned = outage(mail, "planned", now + 3_600_000, now + 7_200_000, "Mail upgrade").get("outage_id").toString();
        assertTrue(notices(WEB_FAN).contains("Mail web: Planned maintenance scheduled from " + at(now + 3_600_000) + " until " + at(now + 7_200_000) + "."));
        var cancel = ServiceOutagesAcceptance.command(h, mail, planned, "cancel");
        result(h.json("POST", ServiceOutagesAcceptance.api(mail), cancel, auth(OPERATOR)));
        assertTrue(notices(WEB_FAN).contains("Mail web: Planned maintenance entry withdrawn."));
        assertEquals(4, notices(WEB_FAN).size());
        assertEquals(409, remove(mail, planned, web, OPERATOR).get("status"));

        // Unlinking keeps history; later outages on the service no longer affect it.
        assertEquals("", settings(web, body(2, "Mail web", true, "")).get("offering_of"));
        assertEquals(map(), view(web, WEB_FAN).get("offering_of"));
        String later = outage(mail, "degradation", now - 30_000, 0, "Slow delivery").get("outage_id").toString();
        assertEquals("no_issues", view(web, WEB_FAN).get("status"));
        assertTrue(objects(view(web, WEB_FAN).get("entries")).stream().anyMatch(row -> row.get("kind").equals("outage")));
        ServiceOutagesAcceptance.close(h, mail, later, at(now - 10_000));

        // An affected offering is retained like any item with outage evidence; deleting a service clears its offerings' link.
        assertEquals(409, h.json("DELETE", "/api/now/table/cmdb_ci/" + web, map(), auth("admin")).statusCode());
        settings(late, body(1, "Mail late", true, ""));
        String spare = ServiceOutagesAcceptance.ci(h);
        settings(spare, body(0, "Spare", true, null));
        settings(late, body(2, "Mail late", true, spare));
        assertEquals(204, h.json("DELETE", "/api/now/table/cmdb_ci/" + spare, map(), auth("admin")).statusCode());
        assertEquals("", settings(late, body(3, "Mail late", true, null)).get("offering_of"));
    }

    /** A service takes at most 100 offerings. */
    static void capacity(WorkflowSupport h) throws Exception {
        String parent = ServiceOutagesAcceptance.ci(h), extra = ServiceOutagesAcceptance.ci(h);
        result(h.json("POST", settingsPath(parent), map("revision", 0, "label", "Crowded", "details", false, "published", true), auth("admin")));
        try (var db = h.store.open()) {
            PlatformFoundationTest.bind(db);
            for (int n = 0; n < 100; n++) {
                String offering = Service.create(db, "cmdb_ci", map("short_description", "Offering " + n), "admin").get("sys_id").toString();
                db.update("INSERT INTO os_status_service(record_id,label,details,published,revision,parent_id) VALUES(?,?,0,0,1,?)", offering, "Offering " + n, parent);
            }
            db.connection.commit();
        }
        var full = h.json("POST", settingsPath(extra), map("revision", 0, "label", "One more", "details", false, "published", false, "offering_of", parent), auth("admin"));
        assertEquals(400, full.statusCode(), html(full));
        assertTrue(html(full).contains("A service can have at most 100 offerings"));
        try (var db = h.store.open()) {
            db.update("DELETE FROM os_status_service WHERE parent_id=? AND record_id IN (SELECT record_id FROM os_status_service WHERE parent_id=? ORDER BY record_id LIMIT 1)", parent, parent);
            db.connection.commit();
        }
        assertEquals(parent, result(h.json("POST", settingsPath(extra), map("revision", 0, "label", "One more", "details", false, "published", false, "offering_of", parent), auth("admin"))).get("offering_of"));
        // A recorded outage lists all of them.
        String outage = ServiceOutagesAcceptance.create(h, parent, "outage", at(1), at(2)).get("outage_id").toString();
        try (var db = h.store.open()) {
            assertEquals(100, db.count("SELECT COUNT(*) FROM os_outage_affected WHERE outage_id=?", outage));
        }
    }

    /** The staff form keeps an offering's link when its parent service is no longer published. */
    static void unpublishedParent(WorkflowSupport h) throws Exception {
        var t = new ServiceOfferingsAcceptance(h);
        String parent = ServiceOutagesAcceptance.ci(h), offering = ServiceOutagesAcceptance.ci(h);
        t.settings(parent, body(0, "Parent", true, null));
        t.settings(offering, body(0, "Child", true, parent));
        t.settings(parent, body(1, "Parent", false, null));
        String page = html(h.get("/record/cmdb_ci/" + offering + "/outages", auth("admin")));
        int start = page.indexOf("id=\"status-offering-of\"");
        assertTrue(start >= 0, page);
        String select = page.substring(start, page.indexOf("</select>", start));
        // A browser submits the selected option, or the first one when none is selected.
        var options = Pattern.compile("<option value=\"([^\"]*)\"([^>]*)>").matcher(select);
        String first = null, chosen = null;
        while (options.find()) {
            if (first == null) first = options.group(1);
            if (options.group(2).contains("selected")) chosen = options.group(1);
        }
        String submitted = chosen == null ? first : chosen;
        var saved = h.protectedForm("/record/cmdb_ci/" + offering + "/status-page",
                map("revision", 1, "label", "Child", "published", "true", "details", "true", "offering_of", submitted), auth("admin"));
        assertEquals(302, saved.statusCode(), html(saved));
        var status = object(result(h.get(ServiceOutagesAcceptance.api(offering), auth("admin"))).get("status_page"));
        assertEquals(parent, status.get("offering_of"), "re-saving the form unchanged must not unlink the offering");
        assertEquals(parent, chosen, select);
    }

    /** An inherited entry shows its summary only where the service that recorded it publishes summaries. */
    static void hiddenParentSummaries(WorkflowSupport h) throws Exception {
        var t = new ServiceOfferingsAcceptance(h);
        h.account(READER, "reader");
        h.account(OPERATOR, "agent");
        String parent = ServiceOutagesAcceptance.ci(h), offering = ServiceOutagesAcceptance.ci(h);
        var hidden = body(0, "Quiet parent", true, null);
        hidden.put("details", false);
        t.settings(parent, hidden);
        t.settings(offering, body(0, "Open child", true, parent));
        long now = System.currentTimeMillis();
        t.outage(parent, "outage", now - 600_000, 0, "Internal parent summary");
        t.outage(offering, "degradation", now - 300_000, 0, "Child summary");
        var entries = objects(t.view(offering, READER).get("entries"));
        assertEquals(Map.of("outage", "", "degradation", "Child summary"),
                Map.of(entries.get(0).get("kind"), entries.get(0).get("message"), entries.get(1).get("kind"), entries.get(1).get("message")),
                "the service page hides the parent's summary");
        var current = objects(result(h.get(BOARD, auth(READER))).get("current")).stream().filter(row -> row.get("record_id").equals(offering)).toList();
        assertEquals(2, current.size(), current.toString());
        for (var row : current)
            assertEquals(row.get("kind").equals("outage") ? "" : "Child summary", row.get("message"), "the board hides the parent's summary");
    }
}
