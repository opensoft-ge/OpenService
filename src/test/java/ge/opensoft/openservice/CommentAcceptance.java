package ge.opensoft.openservice;

import static ge.opensoft.openservice.Values.*;
import static ge.opensoft.openservice.WorkflowSupport.*;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;

final class CommentAcceptance {
    static void noteNeedsRecordUpdate(WorkflowSupport h) throws Exception {
        String admin=auth("admin"), agent=auth("NoteAgent");
        h.account("NoteAgent","agent");
        String record=h.add("incident").get("sys_id").toString(), form="/record/incident/"+record;
        Map<String,Object> schema;
        try(var db=h.store.open()){schema=Service.schema(db,"incident");}
        var narrow=new LinkedHashMap<>(schema);
        narrow.put("record_roles",map("update",List.of("admin")));
        try {
            ReferencePickerAcceptance.writeSchema(h,"incident",narrow);
            var collab=map("operation","post","kind","note","body","Collaboration note","mentions",List.of(),"key",id());
            assertEquals(403,h.json("POST","/api/openservice/collaboration/incident/"+record,collab,agent).statusCode());
            String page=html(h.get(form,agent));
            assertTrue(page.contains("Add a comment"));
            assertFalse(page.contains("Add an internal note"),"An agent outside the update policy must not see the note form");
            long notes;
            try(var db=h.store.open()){notes=db.count("SELECT COUNT(*) FROM os_event WHERE record_id=? AND action='note'",record);}
            var posted=h.protectedForm(form+"/note",map("body","Desk note without update rights"),agent);
            assertEquals(403,posted.statusCode(),"A note POST outside the update policy must be refused");
            try(var db=h.store.open()){
                assertEquals(notes,db.count("SELECT COUNT(*) FROM os_event WHERE record_id=? AND action='note'",record));
            }
            assertEquals(302,h.protectedForm(form+"/comment",map("body","Public comment still allowed"),agent).statusCode());
            assertTrue(html(h.get("/api/openservice/comments/incident/"+record,admin)).contains("Public comment still allowed"));
        } finally {ReferencePickerAcceptance.writeSchema(h,"incident",schema);}
    }
    static void journalPermissions(WorkflowSupport h) throws Exception {
        String admin=auth("admin"), agent=auth("JournalAgent");
        h.account("JournalAgent","agent");
        String record=h.add("incident").get("sys_id").toString();
        String api="/api/openservice/comments/incident/"+record, form="/record/incident/"+record;
        String comment="Public entry for this record", note="Internal entry for this record";
        assertEquals(201,h.json("POST",api,map("body",comment),admin).statusCode());
        assertEquals(302,h.protectedForm(form+"/note",map("body",note),admin).statusCode());
        Map<String,Object> schema;
        try(var db=h.store.open()){schema=Service.schema(db,"incident");}
        var narrow=new LinkedHashMap<>(schema);
        try {
            var restricted=map("type","string","read_roles",List.of("admin"));
            narrow.put("field_rules",map("comments",restricted,"work_notes",restricted));
            ReferencePickerAcceptance.writeSchema(h,"incident",narrow);
            assertEquals(403,h.get(api,agent).statusCode());
            for(String path:List.of(form,"/audit")){
                var page=h.get(path,agent);
                assertEquals(200,page.statusCode());
                assertFalse(html(page).contains(comment));assertFalse(html(page).contains(note));
                assertTrue(html(h.get(path,admin)).contains(note));
            }
            var readOnly=map("type","string","write_roles",List.of("admin"));
            narrow.put("field_rules",map("comments",readOnly,"work_notes",readOnly));
            ReferencePickerAcceptance.writeSchema(h,"incident",narrow);
            assertTrue(html(h.get(api,agent)).contains(comment));
            assertFalse(html(h.get(form,agent)).contains("Add an internal note"));
            assertFalse(html(h.get(form,agent)).contains("Add a comment"));
            assertEquals(403,h.json("POST",api,map("body","New comment"),agent).statusCode());
            assertEquals(403,h.protectedForm(form+"/note",map("body","New note"),agent).statusCode());
            var collab="/api/openservice/collaboration/incident/"+record;
            var page=object(parsed(h.get(collab,agent)).get("result"));
            assertEquals(false,page.get("can_comment"));assertEquals(false,page.get("can_note"));
            assertEquals(true,page.get("can_read_comments"));assertEquals(true,page.get("can_read_notes"));
            String follow=html(h.get(form+"/collaboration",agent));
            assertTrue(follow.contains("name=\"comments\""));assertTrue(follow.contains("name=\"notes\""));
            assertFalse(follow.contains("Post a journal entry"));
            for(String kind:List.of("comment","note")) {
                var post=map("operation","post","kind",kind,"body","New entry","mentions",List.of(),"key",id());
                assertEquals(403,h.json("POST",collab,post,agent).statusCode());
            }
            assertEquals(1,objects(parsed(h.get(api,admin)).get("result")).size());
        } finally {ReferencePickerAcceptance.writeSchema(h,"incident",schema);}
    }
    static void run(WorkflowSupport h) throws Exception {
        h.account("reader", "reader");
        h.account("agent", "agent");
        String id = h.add("incident").get("sys_id").toString();
        String path = "/api/openservice/comments/incident/" + id;
        assertEquals(List.of(), parsed(h.get(path, auth("reader"))).get("result"));
        for (String role : List.of("reader", "agent", "admin")) {
            var response = h.json("POST", path, map("body", "  From " + role + "  "), auth(role));
            assertEquals(201, response.statusCode(), html(response));
            var row = object(parsed(response).get("result"));
            assertEquals(role, row.get("actor"));
            assertEquals("From " + role, object(row.get("detail")).get("body"));
            assertNotNull(row.get("created"));
            assertNotNull(row.get("entry_id"));
        }
        for (Object invalid :
                List.of(
                        map(),
                        map("body", 1),
                        map("body", "ok", "actor", "admin"),
                        map("body", " "),
                        map("body", "x".repeat(65537))))
            assertEquals(400, h.json("POST", path, invalid, auth("reader")).statusCode());
        assertEquals(
                201,
                h.json("POST", path, map("body", "😀".repeat(65536)), auth("reader")).statusCode());
        assertEquals(400, h.get(path + "?unknown=1", auth("reader")).statusCode());
        assertEquals(400, h.get(path + "?q=1&q=2", auth("reader")).statusCode());
        assertEquals(405, h.json("PATCH", path, map("body", "edit"), auth("reader")).statusCode());
        assertEquals(404, h.get(path.replace("incident", "problem"), auth("reader")).statusCode());
        assertEquals(
                404,
                h.json(
                                "POST",
                                "/api/openservice/comments/incident/" + id(),
                                map("body", "missing"),
                                auth("reader"))
                        .statusCode());
        assertEquals(
                403,
                h.json(
                                "PATCH",
                                "/api/now/table/incident/" + id,
                                map("short_description", "denied"),
                                auth("reader"))
                        .statusCode());
        String token = h.login("reader");
        assertEquals(403, h.json("POST", path, map("body", "no csrf"), null).statusCode());
        assertEquals(
                302,
                h.form(
                                "/record/incident/" + id + "/comment",
                                map("csrf", token, "body", "Browser form"),
                                null)
                        .statusCode());
        assertTrue(html(h.get("/record/incident/" + id, null)).contains("Browser form"));
        assertTrue(html(h.get("/audit", null)).contains("Browser form"));
        try (var db = h.store.open()) {
            var item = Service.record(db, "incident", id);
            Service.audit(db, item, "admin", "note", map("body", "INTERNAL_SECRET"));
            for (int i = 0; i < 101; i++)
                Service.audit(db, item, "admin", "comment", map("body", "page-" + i));
            db.connection.commit();
        }
        var rows = objects(parsed(h.get(path, auth("reader"))).get("result"));
        assertEquals(100, rows.size());
        assertEquals("page-100", object(rows.getFirst().get("detail")).get("body"));
        assertEquals("page-1", object(rows.getLast().get("detail")).get("body"));
        assertFalse(html(h.get(path, auth("admin"))).contains("INTERNAL_SECRET"));
        try (var db = h.store.open()) {
            RecordAccess.change(
                    db,
                    Service.record(db, "incident", id),
                    RecordAccess.owner(db, "admin"),
                    map("visibility", "private", "owner_id", RecordAccess.owner(db, "agent")));
            db.connection.commit();
        }
        assertEquals(404, h.get(path, auth("reader")).statusCode());
        assertEquals(404, h.json("POST", path, map("body", "hidden"), auth("reader")).statusCode());
        assertEquals(
                404,
                h.form(
                                "/record/incident/" + id + "/comment",
                                map("csrf", token, "body", "hidden"),
                                null)
                        .statusCode());
        assertEquals(200, h.get(path, auth("agent")).statusCode());
    }
}
