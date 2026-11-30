package ge.opensoft.openservice;

import static ge.opensoft.openservice.Values.*;
import static ge.opensoft.openservice.TypedFields.require;

import java.sql.SQLException;
import java.util.*;

/** Administrator-defined duties narrow a coverage window to the reviews whose records match a condition. */
final class ApprovalDuties {
    private ApprovalDuties() {}

    private static final String COLUMNS="d.duty_id,d.name,d.description,d.record_table,d.condition_query,d.active,d.revision,d.updated_at";

    static List<Map<String,Object>> list(Store.Db db) throws SQLException {
        admin(db);
        var duties=new ArrayList<Map<String,Object>>();
        for (var row : db.all("SELECT "+COLUMNS+",(SELECT COUNT(*) FROM os_approval_cover c WHERE c.duty_id=d.duty_id) AS windows FROM os_approval_duty d ORDER BY d.name"))
            duties.add(shape(row));
        return duties;
    }

    /** Active duties a reviewer can choose; the condition stays visible so both people can see what is covered. */
    static List<Map<String,Object>> active(Store.Db db) throws SQLException {
        var duties=new ArrayList<Map<String,Object>>();
        for (var row : db.all("SELECT "+COLUMNS+" FROM os_approval_duty d WHERE d.active=1 ORDER BY d.name")) duties.add(shape(row));
        return duties;
    }

    static Map<String,Object> chosen(Store.Db db,Object input) throws SQLException {
        var row=db.one("SELECT "+COLUMNS+" FROM os_approval_duty d WHERE d.duty_id=? AND d.active=1",WorkJobs.text(input,32));
        if(row==null) throw new Failure(400,"Choose an active duty");
        return shape(row);
    }

    static Map<String,Object> change(Store.Db db,Map<String,Object> actor,Object payload) throws SQLException {
        admin(db);
        var body=object(payload);
        if ("create".equals(body.get("operation"))) {
            require(body.keySet().equals(Set.of("operation","name","description","table","condition")),"Provide name, description, table and condition");
            String table=WorkJobs.text(body.get("table"),80);
            require(ApprovalCoverage.TABLES.contains(table),"Choose a supported record type");
            String name=name(body), description=description(body), condition=condition(db,table,body.get("condition"));
            require(db.count("SELECT COUNT(*) FROM os_approval_duty")<200,"At most 200 duties can exist");
            unique(db,name,"");
            String id=id();
            db.update("INSERT INTO os_approval_duty(duty_id,name,description,record_table,condition_query,active,revision,created_by,updated_at) VALUES(?,?,?,?,?,1,1,?,?)",
                    id,name,description,table,condition,actor.get("user_id"),now());
            SecurityEvents.record(db,db.viewerId,db.viewerId,"approval.duty_created",map("duty_id",id,"table",table,"condition",condition));
            return one(db,id);
        }
        require("update".equals(body.get("operation")) && body.keySet().equals(Set.of("operation","id","revision","name","description","condition","active")),
                "Provide the duty, revision, name, description, condition and active flag");
        String id=WorkJobs.text(body.get("id"),32);
        var current=db.one("SELECT * FROM os_approval_duty WHERE duty_id=?",id);
        if(current==null) throw new Failure(404,"Duty not found");
        require(body.get("revision") instanceof Integer && body.get("active") instanceof Boolean,"Use an integer revision and a boolean active flag");
        if(((Number)body.get("revision")).intValue()!=((Number)current.get("revision")).intValue()) throw new Failure(409,"Duty changed; reload it");
        String table=current.get("record_table").toString(), name=name(body), description=description(body), condition=condition(db,table,body.get("condition"));
        // As with vendor delegation rules, a duty in use keeps its meaning: earlier decisions were made under that condition.
        if(!condition.equals(current.get("condition_query")) && db.count("SELECT COUNT(*) FROM os_approval_cover WHERE duty_id=?",id)>0)
            throw new Failure(409,"This duty is used by coverage windows; only its name, description and active flag can change");
        unique(db,name,id);
        db.update("UPDATE os_approval_duty SET name=?,description=?,condition_query=?,active=?,revision=revision+1,updated_at=? WHERE duty_id=?",
                name,description,condition,Boolean.TRUE.equals(body.get("active"))?1:0,now(),id);
        SecurityEvents.record(db,db.viewerId,db.viewerId,"approval.duty_updated",map("duty_id",id,"condition",condition,"active",body.get("active")));
        return one(db,id);
    }

    /** Evaluated as the current viewer, so record access and field read rules both apply; any hidden field means no match. */
    static boolean matches(Store.Db db,String table,Map<String,Object> grant,String record) throws SQLException {
        if(grant.get("duty_id").toString().isEmpty()) return true;
        try {
            var query=Service.selection(db,table,grant.get("condition_query").toString(),"");
            var values=new ArrayList<>(query.values());
            values.add(record);
            return db.count("SELECT COUNT(*) FROM os_record WHERE "+query.where()+" AND sys_id=?",values.toArray())>0;
        } catch (Failure hidden) {
            return false;
        }
    }

    private static String condition(Store.Db db,String table,Object input) throws SQLException {
        String condition=WorkJobs.text(input,1000);
        for (String term : condition.split("\\^")) require(!term.startsWith("ORDERBY"),"Conditions cannot order records");
        Service.selection(db,table,condition,"");
        return condition;
    }

    private static String name(Map<String,Object> body) {
        return WorkJobs.text(body.get("name"),80).strip();
    }

    private static String description(Map<String,Object> body) {
        require(body.get("description") instanceof String text && text.length()<=400 && text.indexOf('\0')<0,"Use a description of at most 400 characters");
        return body.get("description").toString().strip();
    }

    private static void unique(Store.Db db,String name,String id) throws SQLException {
        if(db.count("SELECT COUNT(*) FROM os_approval_duty WHERE name=? AND duty_id<>?",name,id)>0) throw new Failure(409,"Another duty has this name");
    }

    private static Map<String,Object> one(Store.Db db,String id) throws SQLException {
        return shape(db.one("SELECT "+COLUMNS+",(SELECT COUNT(*) FROM os_approval_cover c WHERE c.duty_id=d.duty_id) AS windows FROM os_approval_duty d WHERE d.duty_id=?",id));
    }

    private static Map<String,Object> shape(Map<String,Object> row) {
        var duty=map("duty_id",row.get("duty_id"),"name",row.get("name"),"description",row.get("description"),"table",row.get("record_table"),
                "condition",row.get("condition_query"),"active",((Number)row.get("active")).intValue()==1,"revision",((Number)row.get("revision")).intValue(),"updated_at",row.get("updated_at"));
        if(row.containsKey("windows")) duty.put("windows",((Number)row.get("windows")).longValue());
        return duty;
    }

    private static void admin(Store.Db db) {
        if(!"admin".equals(db.viewerRole)) throw new Failure(403,"Administrator access required");
    }
}
