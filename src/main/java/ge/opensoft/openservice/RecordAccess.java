package ge.opensoft.openservice;

import static ge.opensoft.openservice.Values.*;

import java.sql.SQLException;
import java.util.*;

/** Local record visibility, distinct from ServiceNow's programmable ACL engine. */
final class RecordAccess {
    private RecordAccess() {}

    static String filter(Store.Db db, String recordId, List<Object> parameters) throws SQLException {
        return filter(db,recordId,parameters,false);
    }

    // Only the employee receipt endpoint can substitute report ownership for generic request ownership.
    static String filter(Store.Db db,String recordId,List<Object> parameters,boolean reportReceipt) throws SQLException {
        String own=directFilter(db,recordId,parameters,reportReceipt);
        if(db.viewerId==null || "admin".equals(db.viewerRole))return own;
        String parent=directFilter(db,"scope_guard.parent_id",parameters);
        return "("+own+") AND NOT EXISTS (SELECT 1 FROM os_record_scope scope_guard WHERE scope_guard.record_id="+recordId+" AND NOT ("+parent+"))";
    }

    static String directFilter(Store.Db db, String recordId, List<Object> parameters) throws SQLException {
        return directFilter(db,recordId,parameters,false);
    }

    private static String directFilter(Store.Db db,String recordId,List<Object> parameters,boolean reportReceipt) throws SQLException {
        // Unbound connections are internal setup/test transactions; HTTP binds every principal.
        if (db.viewerId == null || "admin".equals(db.viewerRole)) return db.employeePortal?EmployeeCases.filter(db,recordId,parameters):"1=1";
        var readable=new ArrayList<Object>();
        for(var row:db.all("SELECT name,definition FROM os_schema"))if(RecordPolicy.allows(object(row.get("definition")),"read",db.viewerRole))readable.add(row.get("name"));
        parameters.addAll(readable);
        String tableAccess="EXISTS (SELECT 1 FROM os_record readable_record WHERE readable_record.sys_id="+recordId+" AND readable_record.\"table\" IN (''"+String.join("",Collections.nCopies(readable.size(),",?"))+")) AND ";
        String requester = "";
        if ("requester".equals(db.viewerRole)) {
            requester = reportReceipt ? "EXISTS (SELECT 1 FROM os_reported_incident receipt WHERE receipt.incident_id="+recordId+" AND receipt.reporter=?) AND " :
                    "EXISTS (SELECT 1 FROM os_requester_record request WHERE request.record_id="
                            + recordId
                            + " AND request.user_id=?) AND ";
            parameters.add(db.viewerId);
        }
        parameters.add(db.viewerId);
        parameters.add(db.viewerId);
        return tableAccess + requester
                + "NOT EXISTS (SELECT 1 FROM os_record_access access WHERE access.record_id="
                + recordId
                + " AND NOT (access.visibility='workspace' OR (access.visibility='private' AND"
                + " access.owner_id=?) OR (access.visibility='group' AND EXISTS (SELECT 1 FROM"
                + " os_group_member m JOIN os_record g ON g.sys_id=m.group_id AND"
                + " g.\"table\"='sys_user_group' WHERE m.group_id=access.group_id AND"
                + " m.user_id=?)))) AND " + CustomerCases.filter(db,recordId,parameters)+" AND "+EmployeeCases.filter(db,recordId,parameters)+" AND "+EmployeeOnboarding.filter(db,recordId,parameters)+" AND "+SecurityIncidents.filter(db,recordId,parameters)+" AND "+VulnerabilityResponse.filter(db,recordId,parameters)+" AND "+ProjectDelivery.filter(recordId);
    }

    static String journalFilter(Store.Db db, List<Object> parameters) throws SQLException {
        if ("admin".equals(db.viewerRole)) return "1=1";
        var comments = new ArrayList<String>();
        var notes = new ArrayList<String>();
        for (var row : db.all("SELECT name,definition FROM os_schema")) {
            var schema = object(row.get("definition"));
            String table = row.get("name").toString();
            if (FieldAccess.allowed(db,schema,"comments")) comments.add(table);
            if ("agent".equals(db.viewerRole) && FieldAccess.allowed(db,schema,"work_notes")) notes.add(table);
        }
        parameters.addAll(comments);
        parameters.addAll(notes);
        return "(action NOT IN ('comment','note') OR (action='comment' AND " + journalTable(comments.size())
                + ") OR (action='note' AND " + journalTable(notes.size()) + "))";
    }

    private static String journalTable(int count) {
        return "EXISTS (SELECT 1 FROM os_record jr WHERE jr.sys_id=os_event.record_id AND jr.\"table\" IN (''"
                + ",?".repeat(count) + "))";
    }

    static Map<String, Object> status(Store.Db db, String id) throws SQLException {
        var row =
                db.one(
                        "SELECT visibility,owner_id,group_id,COALESCE((SELECT name FROM os_user"
                            + " WHERE user_id=owner_id),'') AS owner FROM os_record_access WHERE"
                            + " record_id=?",
                        id);
        return row == null
                ? map("visibility", "workspace", "owner_id", "", "owner", "", "group_id", "")
                : row;
    }

    static List<Map<String, Object>> groups(Store.Db db) throws SQLException {
        return db.all(
                "SELECT sys_id,data FROM os_record WHERE \"table\"='sys_user_group' ORDER BY seq");
    }

    static String owner(Store.Db db, String name) throws SQLException {
        var user = db.one("SELECT user_id FROM os_user WHERE name=? AND active=1", name);
        if (user == null) throw new Failure(400, "Choose an active account username");
        return user.get("user_id").toString();
    }

    static Map<String, Object> change(
            Store.Db db, Map<String, Object> item, String actor, Object body) throws SQLException {
        Service.requireAccountAdministrator(db, actor);
        var value = object(body);
        if (!(value.get("visibility") instanceof String visibility)
                || !Set.of("workspace", "private", "group").contains(visibility))
            throw new Failure(400, "Choose supported visibility");
        boolean group = visibility.equals("group");
        String field = group ? "group_id" : "owner_id";
        if (!value.keySet().equals(Set.of("visibility", field))
                || !(value.get(field) instanceof String principal))
            throw new Failure(400, "Provide visibility and its principal");
        String owner = group ? "" : principal, groupId = group ? principal : "";
        if (visibility.equals("private")) {
            if (db.one("SELECT user_id FROM os_user WHERE user_id=? AND active=1", owner) == null)
                throw new Failure(400, "Private records require an active account");
        } else if (group) {
            if (db.one(
                            "SELECT sys_id FROM os_record WHERE sys_id=? AND"
                                    + " \"table\"='sys_user_group'",
                            groupId)
                    == null) throw new Failure(400, "Choose an existing group");
        } else if (!principal.isEmpty())
            throw new Failure(400, "Workspace records do not have a private owner");
        String id = item.get("sys_id").toString();
        var before = status(db, id);
        db.update(
                "INSERT INTO os_record_access(record_id,visibility,owner_id,group_id)"
                    + " VALUES(?,?,?,?) ON CONFLICT(record_id) DO UPDATE SET"
                    + " visibility=excluded.visibility,owner_id=excluded.owner_id,group_id=excluded.group_id",
                id,
                value.get("visibility"),
                owner,
                groupId);
        var after = status(db, id);
        Service.audit(
                db,
                item,
                db.one("SELECT name FROM os_user WHERE user_id=?", actor).get("name").toString(),
                "access_changed",
                map("before", before, "after", after));
        return after;
    }
}
