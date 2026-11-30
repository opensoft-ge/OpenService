package ge.opensoft.openservice;

import static ge.opensoft.openservice.Values.*;
import java.sql.SQLException;
import java.util.*;

/** A reporter receipt grants only a public incident view, never generic record access. */
final class EmployeeIncidents {
    private EmployeeIncidents() {}

    static Map<String,Object> create(Store.Db db,String actor,Map<String,Object> input) throws SQLException {
        TypedFields.require(input.keySet().equals(Set.of("short_description","description","key")),
                "Supply a summary, details and submission key");
        String summary=WorkJobs.text(input.get("short_description"),200);
        String details=Objects.toString(input.get("description"),"");
        TypedFields.require(input.get("description") instanceof String && details.length()<=8000,
                "Details must be text of at most 8000 characters");
        String key=JourneyForms.id(input,"key");
        var receipt=db.one("SELECT incident_id,summary,details FROM os_reported_incident WHERE reporter=? AND submission_key=?",db.viewerId,key);
        if(receipt!=null) {
            if(!summary.equals(receipt.get("summary")) || !details.equals(receipt.get("details")))
                throw new Failure(409,"This submission key already belongs to another report");
            return detail(db,receipt.get("incident_id").toString());
        }
        var desk=StarterDesk.settings(db);
        if(desk==null) throw new Failure(409,"An administrator must configure the service desk");
        String group=desk.get("group_id").toString();
        CatalogueRouting.group(db,group);
        var record=Service.create(db,"incident",map("short_description",summary,"description",details),actor,group);
        String id=record.get("sys_id").toString();
        db.update("INSERT INTO os_reported_incident(incident_id,reporter,submission_key,summary,details) VALUES(?,?,?,?,?)",
                id,db.viewerId,key,summary,details);
        return detail(db,id);
    }

    static List<Map<String,Object>> mine(Store.Db db) throws SQLException {
        RecordPolicy.read(db,Service.schema(db,"incident"));
        var parameters=new ArrayList<Object>(List.of(db.viewerId));
        String permitted=RecordAccess.filter(db,"i.sys_id",parameters,true);
        var rows=db.all("SELECT r.incident_id,r.summary FROM os_reported_incident r JOIN os_record i ON i.sys_id=r.incident_id LEFT JOIN os_record_access a ON a.record_id=r.incident_id WHERE r.reporter=? AND COALESCE(a.visibility,'workspace')='workspace' AND "+permitted+" ORDER BY i.seq DESC LIMIT 100",parameters.toArray());
        if (!FieldAccess.allowed(db,Service.schema(db,"incident"),"short_description"))
            rows.forEach(row -> row.put("summary","Reported problem"));
        return rows;
    }

    static Map<String,Object> detail(Store.Db db,String id) throws SQLException {
        var definition=Service.schema(db,"incident");
        RecordPolicy.read(db,definition);
        var parameters=new ArrayList<Object>(List.of(id));
        String permitted=RecordAccess.filter(db,"i.sys_id",parameters,true);
        var receipt=db.one("SELECT r.reporter,r.summary,r.details,i.data,i.revision FROM os_reported_incident r JOIN os_record i ON i.sys_id=r.incident_id WHERE r.incident_id=? AND "+permitted,parameters.toArray());
        if(receipt==null) throw new Failure(404,"Report not found");
        if("requester".equals(db.viewerRole)) {
            if(!"workspace".equals(RecordAccess.status(db,id).get("visibility")))
                throw new Failure(404,"Report not found");
        }
        var data=object(receipt.get("data"));
        var states=object(definition.get("states"));
        boolean comments=RecordCollaboration.allowed(db,"incident","comments");
        var replies=comments ? db.all("SELECT created,actor,detail FROM (SELECT seq,created,actor,detail FROM os_event WHERE record_id=? AND action='comment' ORDER BY seq DESC LIMIT 100) recent ORDER BY seq",id) : List.<Map<String,Object>>of();
        var publicReplies=new ArrayList<Map<String,Object>>();
        for(var reply:replies)
            publicReplies.add(map("at",reply.get("created"),"author",reply.get("actor"),"body",object(reply.get("detail")).get("body")));
        boolean requester = "requester".equals(db.viewerRole);
        boolean mayUpdate = RecordPolicy.allows(definition,"update",db.viewerRole);
        boolean canReply = FieldAccess.writable(db,definition,"comments") && (requester || mayUpdate);
        boolean review = requester && mayUpdate && canReply && FieldAccess.writable(db,definition,"state")
                && "6".equals(data.get("state")) && !IncidentFamilies.major(db,id);
        var next = (List<?>)object(definition.get("flow")).getOrDefault("6",List.of());
        boolean accept = review && next.contains("7") && TypedFields.roleCanEnter(definition,"7",db.viewerRole);
        boolean reopen = review && next.contains("2") && TypedFields.roleCanEnter(definition,"2",db.viewerRole);
        return map("incident_id",id,"number",data.get("number"),"summary",FieldAccess.allowed(db,definition,"short_description") ? receipt.get("summary") : "Reported problem",
                "details",FieldAccess.allowed(db,definition,"description") ? receipt.get("details") : "","status",FieldAccess.allowed(db,definition,"state")
                        ? states.getOrDefault(data.get("state"),"Unavailable") : "Unavailable",
                "replies",publicReplies,"comments_allowed",comments,"can_reply",canReply,"revision",receipt.get("revision"),
                "can_decide",accept || reopen,"can_accept",accept,"can_reopen",reopen);
    }

    static void decide(Store.Db db, String id, String actor, Map<String,Object> input) throws SQLException {
        var receipt = detail(db,id);
        if (!Boolean.TRUE.equals(receipt.get("can_decide"))) throw new Failure(409,"A current resolved employee report is required");
        requireDecisionFields(input);
        String operation = input.get("operation").toString();
        if (!Boolean.TRUE.equals(receipt.get("can_"+operation))) throw new Failure(409,"A current resolved employee report is required");
        String reason = WorkJobs.text(input.get("message"),4000);
        // The receipt check above includes current ownership, table, field and inherited access.
        // Keep the actual requester's role when validating the native transition and writing its audit.
        var record = db.one("SELECT * FROM os_record WHERE sys_id=?",id);
        String state = operation.equals("accept") ? "7" : "2";
        Service.update(db,"incident",record,map("state",state),actor,db.viewerRole,Objects.toString(input.get("revision")),null,
                Objects.toString(object(record.get("data")).get("assignment_group"),null));
        IncidentFamilies.publicMessage(db,record,actor,reason);
    }

    private static void requireDecisionFields(Map<String,Object> input) {
        TypedFields.require(input.keySet().equals(Set.of("operation","revision","message")), "Supply the decision, revision and message");
        TypedFields.require(Set.of("accept","reopen").contains(Objects.toString(input.get("operation"))), "Choose accept or reopen");
    }

    static void reply(Store.Db db,String id,String actor,Map<String,Object> input) throws SQLException {
        var page=detail(db,id);
        if(!Boolean.TRUE.equals(page.get("can_reply"))) throw new Failure(403,"Public comments are restricted");
        TypedFields.require(input.keySet().equals(Set.of("body","key")),"Supply a public reply and submission key");
        String body=WorkJobs.text(input.get("body"),4000);
        String key=JourneyForms.id(input,"key");
        var previous=db.one("SELECT body FROM os_report_reply WHERE incident_id=? AND author=? AND submission_key=?",id,db.viewerId,key);
        if(previous!=null) {
            if(!body.equals(previous.get("body"))) throw new Failure(409,"This reply key was already used");
            return;
        }
        db.update("INSERT INTO os_report_reply(incident_id,author,submission_key,body) VALUES(?,?,?,?)",id,db.viewerId,key,body);
        Service.audit(db,map("sys_id",id,"table","incident"),actor,"comment",map("body",body));
        if ("requester".equals(db.viewerRole)) CallerInformation.replied(db,id,System.currentTimeMillis());
    }
}
