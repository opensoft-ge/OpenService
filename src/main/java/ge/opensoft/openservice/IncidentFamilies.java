package ge.opensoft.openservice;

import static ge.opensoft.openservice.Values.*;
import static ge.opensoft.openservice.TypedFields.require;

import java.sql.SQLException;
import java.util.*;

/** Standard incident relationships coordinate work without granting access to another report. */
final class IncidentFamilies {
    private IncidentFamilies() {}

    private static final Set<String> HOLD_REASONS = Set.of("caller", "change", "problem", "vendor");

    static boolean major(Store.Db db, String id) throws SQLException {
        return db.count("SELECT COUNT(*) FROM os_major_incident WHERE incident_id=? AND status IN ('candidate','declared','restored','reviewed','closed')", id) != 0;
    }

    static Map<String,Object> page(Store.Db db, String id) throws SQLException {
        var record = WorkTasks.record(db, "incident", id);
        var args = new ArrayList<Object>(List.of(id, id));
        String access = RecordAccess.filter(db, "r.sys_id", args);
        var relatives = db.all("SELECT r.*, f.parent_id FROM os_incident_family f JOIN os_record r ON "
                + "(f.parent_id=? AND r.sys_id=f.child_id) OR (f.child_id=? AND r.sys_id=f.parent_id) "
                + "WHERE " + access + " ORDER BY r.seq", args.toArray());
        var children = new ArrayList<Map<String,Object>>();
        Map<String,Object> parent = null;
        for (var relative : relatives) {
            var visible = FieldAccess.serialize(db, relative);
            if (id.equals(relative.get("parent_id"))) children.add(visible);
            else parent = visible;
        }
        var hold = db.one("SELECT reason FROM os_incident_hold WHERE incident_id=?", id);
        var definition = Service.schema(db,"incident");
        boolean canUpdate = RecordPolicy.allows(definition,"update",db.viewerRole);
        boolean majorIncident = major(db,id);
        boolean coordinate = canUpdate && !majorIncident;
        Object state = object(record.get("data")).get("state");
        var choices = new ArrayList<>((List<?>)object(definition.get("flow")).getOrDefault(state,List.of()));
        choices.removeIf(target -> !TypedFields.roleCanEnter(definition,target,db.viewerRole));
        if (!FieldAccess.writable(db,definition,"state")) choices.clear();
        return map("incident",FieldAccess.serialize(db,record), "parent",parent, "children",children,
                "major",majorIncident, "hold_reason",hold == null ? "" : hold.get("reason"),
                "can_update",canUpdate,
                "can_hold",coordinate && ("3".equals(state) || choices.contains("3")),
                "can_resolve",coordinate && !"6".equals(state) && choices.contains("6") && FieldAccess.writable(db,definition,"comments"));
    }

    static void command(Store.Db db, String id, String actor, Map<String,Object> input) throws SQLException {
        var root = WorkTasks.record(db, "incident", id);
        RecordPolicy.require(Service.schema(db,"incident"), "update", db.viewerRole);
        String op = Objects.toString(input.get("operation"), "");
        String field = switch (op) {
            case "link", "unlink" -> "number";
            case "hold" -> "reason";
            case "resolve" -> "message";
            default -> throw new Failure(400, "Choose link, unlink, hold or resolve");
        };
        require(input.keySet().equals(Set.of("operation","revision",field)), "Unexpected incident action fields");
        String revision = Objects.toString(input.get("revision"));
        if (!root.get("revision").toString().equals(revision)) throw new Failure(409, "Reload this incident before continuing");
        String value = WorkJobs.text(input.get(field), 4000);
        if (op.equals("unlink") || op.equals("link")) {
            associate(db, root, actor, op, value);
            return;
        }
        if (major(db,id)) throw new Failure(409,"Use the major incident workbench");
        boolean hold = op.equals("hold");
        if (hold) require(HOLD_REASONS.contains(value),"Choose a supported hold reason");
        if (!hold && "6".equals(object(root.get("data")).get("state"))) throw new Failure(409,"This incident is already resolved");
        Service.update(db,"incident",root,map("state",hold ? "3" : "6"),actor,db.viewerRole,revision,value);
    }

    private static void associate(Store.Db db, Map<String,Object> root, String actor, String op, String number) throws SQLException {
        String parent = root.get("sys_id").toString();
        String field = db.postgres ? "data->>'number'" : "json_extract(data,'$.number')";
        var row = db.one("SELECT sys_id FROM os_record WHERE \"table\"='incident' AND "+field+"=?", number);
        if (row == null) throw new Failure(404, "Incident not found");
        String child = row.get("sys_id").toString();
        WorkTasks.record(db, "incident", child);
        if (op.equals("unlink")) {
            if (db.update("DELETE FROM os_incident_family WHERE child_id=? AND parent_id=?",child,parent)==0)
                throw new Failure(409,"This incident is not linked here");
        } else {
            if (parent.equals(child) || db.count("SELECT COUNT(*) FROM os_incident_family WHERE child_id IN (?,?) OR parent_id=?",parent,child,child)>0)
                throw new Failure(409,"A child can belong to one parent and cannot have children");
            if (major(db,parent) || major(db,child)) throw new Failure(409,"Use standard incidents for this relationship");
            db.update("INSERT INTO os_incident_family(parent_id,child_id) VALUES(?,?)",parent,child);
        }
        // Advance the revision shown on the form so a decision cannot act on a silently changed group.
        Service.update(db,"incident",root,map(),actor,db.viewerRole,null);
        Service.audit(db,root,actor,"incident."+op,map("child",child));
    }

    static void checkDeletion(Store.Db db, String id) throws SQLException {
        if (db.count("SELECT COUNT(*) FROM os_incident_family WHERE parent_id=? OR child_id=?",id,id)>0)
            throw new Failure(409,"Unlink related incidents before deleting this record");
    }

    static void publicMessage(Store.Db db, Map<String,Object> record, String actor, String message) throws SQLException {
        Service.audit(db,record,actor,"comment",map("body",message));
    }

    static void afterUpdate(Store.Db db, Map<String,Object> item, Map<String,Object> before,
                            String actor, String explanation) throws SQLException {
        if (!"incident".equals(item.get("table"))) return;
        String state = Objects.toString(object(item.get("data")).get("state"));
        if (state.equals(before.get("state")) && explanation == null) return;
        String id = item.get("sys_id").toString();
        db.update("DELETE FROM os_caller_request WHERE incident_id=?",id);
        db.update("DELETE FROM os_incident_hold WHERE incident_id=?",id);
        if (explanation != null) {
            if (state.equals("3")) {
                db.update("INSERT INTO os_incident_hold(incident_id,reason) VALUES(?,?)",id,explanation);
                Service.audit(db,item,actor,"incident.hold",map("reason",explanation));
            } else publicMessage(db,item,actor,explanation);
        }
        // Employee decisions and closing a parent affect that record alone.
        if ("requester".equals(db.viewerRole) || !Set.of("2","3","6").contains(state) || "caller".equals(explanation)) return;
        var links = db.all("SELECT child_id FROM os_incident_family WHERE parent_id=? ORDER BY child_id",id);
        if (links.isEmpty() || major(db,id)) return;
        if (explanation == null && !state.equals("2"))
            throw new Failure(409,"Use Related incidents to supply the hold reason or shared resolution");
        for (var link : links) {
            String childId = link.get("child_id").toString();
            var child = WorkTasks.record(db,"incident",childId);
            if (major(db,childId)) continue;
            String previous = Objects.toString(object(child.get("data")).get("state"));
            if (previous.equals("7") || (previous.equals(state) && !state.equals("3"))) continue;
            if (previous.equals("6") && !state.equals("2")) continue;
            if (previous.equals("1") && !state.equals("2"))
                Service.update(db,"incident",child,map("state","2"),actor,db.viewerRole,null);
            Service.update(db,"incident",child,map("state",state),actor,db.viewerRole,null,explanation);
        }
    }
}
