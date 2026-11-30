package ge.opensoft.openservice;

import static ge.opensoft.openservice.Values.*;
import static ge.opensoft.openservice.TypedFields.require;

import java.sql.SQLException;
import java.time.*;
import java.time.format.DateTimeParseException;
import java.util.*;

/** A dated grant covers existing peer reviews. The original reviewer retains the pending assignment. */
final class ApprovalCoverage {
    private ApprovalCoverage() {}

    static final List<String> TABLES=List.of("sc_request","incident","problem","change_request");
    private static final String PARTICIPANTS =
            " FROM os_approval_cover c LEFT JOIN os_user owner ON owner.user_id=c.principal LEFT JOIN os_user deputy ON deputy.user_id=c.deputy LEFT JOIN os_approval_duty d ON d.duty_id=c.duty_id ";
    private static final String CURRENT =
            "c.revoked='' AND owner.active=1 AND deputy.active=1 AND owner.password_reset_required=0 AND deputy.password_reset_required=0"
            +" AND owner.role IN ('admin','agent') AND deputy.role IN ('admin','agent') AND owner.auth_revision=c.principal_revision AND deputy.auth_revision=c.deputy_revision"
            +" AND c.starts<=? AND c.ends>=? AND (c.duty_id='' OR d.active=1)";

    static Map<String,Object> change(Store.Db db, Map<String,Object> actor, Object payload) throws SQLException {
        staff(db);
        var body=object(payload);
        if ("revoke".equals(body.get("operation"))) {
            require(body.keySet().equals(Set.of("operation","id")),"Provide the coverage ID");
            String id=WorkJobs.text(body.get("id"),32);
            if(db.update("UPDATE os_approval_cover SET revoked=? WHERE id=? AND principal=? AND revoked=''",now(),id,db.viewerId)!=1)
                throw new Failure(404,"Current coverage window unavailable");
            SecurityEvents.record(db,db.viewerId,db.viewerId,"approval.coverage_revoked",map("coverage_id",id));
            return map("id",id,"revoked",true);
        }
        boolean previewing="preview".equals(body.get("operation"));
        require((previewing || "schedule".equals(body.get("operation")))
                && (body.keySet().equals(Set.of("operation","deputy","table","starts","ends")) || body.keySet().equals(Set.of("operation","deputy","duty","starts","ends"))),
                "Provide a substitute, a record type or duty, and a UTC date range");
        Map<String,Object> duty=body.containsKey("duty") ? ApprovalDuties.chosen(db,body.get("duty")) : null;
        String table=duty!=null ? duty.get("table").toString() : WorkJobs.text(body.get("table"),80);
        require(TABLES.contains(table),"Choose a supported record type");
        String dutyId=duty!=null ? duty.get("duty_id").toString() : "";
        RecordPolicy.require(Service.schema(db,table),"update",db.viewerRole);
        LocalDate start=date(body.get("starts")),end=date(body.get("ends"));
        require(!end.isBefore(start) && !end.isBefore(LocalDate.now(ZoneOffset.UTC)),"Choose a current or future coverage period");
        var deputy=db.one("SELECT user_id,name,role,auth_revision FROM os_user WHERE name=? AND role IN ('agent','admin') AND active=1 AND password_reset_required=0",
                WorkJobs.text(body.get("deputy"),80));
        require(deputy!=null && !deputy.get("user_id").equals(db.viewerId),"Choose a different active staff account");
        // A whole-type window overlaps everything on that type; different duties may run side by side with different substitutes.
        if(db.count("SELECT COUNT(*) FROM os_approval_cover WHERE principal=? AND record_table=? AND revoked='' AND starts<=? AND ends>=? AND (duty_id='' OR ?='' OR duty_id=?)",
                db.viewerId,table,end.toString(),start.toString(),dutyId,dutyId)>0)
            throw new Failure(409,"Another coverage window overlaps these dates");
        if(previewing) return preview(db,table,duty,deputy);
        String id=id();
        db.update("INSERT INTO os_approval_cover(id,principal,deputy,principal_name,deputy_name,principal_revision,deputy_revision,record_table,starts,ends,created,duty_id) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
                id,db.viewerId,deputy.get("user_id"),actor.get("name"),deputy.get("name"),actor.get("auth_revision"),deputy.get("auth_revision"),table,start.toString(),end.toString(),now(),dutyId);
        SecurityEvents.record(db,db.viewerId,db.viewerId,"approval.coverage_scheduled",map("coverage_id",id,"deputy",deputy.get("user_id"),"table",table,"duty_id",dutyId,"starts",start.toString(),"ends",end.toString()));
        return map("id",id);
    }

    private static void staff(Store.Db db) {
        if (!Set.of("admin","agent").contains(db.viewerRole)) throw new Failure(403,"Staff approval access required");
    }

    private static LocalDate date(Object input) {
        String text=WorkJobs.text(input,10);
        try { return LocalDate.parse(text); }
        catch(DateTimeParseException invalid) { throw new Failure(400,"Use a calendar date in YYYY-MM-DD format"); }
    }

    static Map<String,Object> authorize(Store.Db db,String table,Map<String,Object> row,Map<String,Object> item,Map<String,Object> definition) throws SQLException {
        String day=LocalDate.now(ZoneOffset.UTC).toString();
        var grants=db.all("SELECT c.id,c.duty_id,d.name AS duty_name,d.condition_query,owner.role AS principal_role"+PARTICIPANTS+" WHERE "+CURRENT+
                " AND c.principal=? AND c.deputy=? AND c.record_table=? ORDER BY c.duty_id,c.id",day,day,row.get("approver_id"),db.viewerId,table);
        if(grants.isEmpty()) throw new Failure(403,"No current approval coverage for this assignment");
        grants=qualifying(db,table,row,item,definition,grants.getFirst().get("principal_role").toString(),db.viewerId,db.viewerRole,grants);
        if(grants.isEmpty()) throw new Failure(403,"This review is outside the covered duties");
        return grants.getFirst();
    }

    /**
     * The grants under which the substitute may decide this review. Both people must be able to take part, and a duty's
     * condition must match as each of them sees the record. Throws when either reviewer cannot take part at all.
     */
    private static List<Map<String,Object>> qualifying(Store.Db db,String table,Map<String,Object> row,Map<String,Object> item,Map<String,Object> definition,
            String principalRole,String deputy,String deputyRole,List<Map<String,Object>> grants) throws SQLException {
        String principal=row.get("approver_id").toString(), record=item.get("sys_id").toString(), approval=row.get("approval_id").toString();
        if(row.get("requested_by").equals(deputy) || db.count("SELECT COUNT(*) FROM os_requester_record WHERE record_id=? AND user_id IN (?,?)",record,deputy,principal)>0
                || db.count("SELECT COUNT(*) FROM os_reported_incident WHERE incident_id=? AND reporter IN (?,?)",record,deputy,principal)>0)
            throw new Failure(403,"Independent review required");
        if(db.count("SELECT COUNT(*) FROM os_approval WHERE record_id=? AND record_revision=? AND schema_version=? AND target_state=? AND approver_id=? AND status<>'withdrawn'",
                record,row.get("record_revision"),row.get("schema_version"),row.get("target_state"),deputy)>0)
            throw new Failure(409,"This substitute already reviews the proposal");
        String target=row.get("target_state").toString(), viewer=db.viewerId, role=db.viewerRole;
        var matched=new ArrayList<Map<String,Object>>();
        try {
            db.viewerId=principal;
            db.viewerRole=principalRole;
            Service.readRecord(db,table,record);
            Approvals.eligible(db,table,item,definition,target);
            GroupApprovals.delegate(db,approval,principal);
            for(var grant:grants) if(ApprovalDuties.matches(db,table,grant,record)) matched.add(grant);
            db.viewerId=deputy;
            db.viewerRole=deputyRole;
            Service.readRecord(db,table,record);
            Approvals.eligible(db,table,item,definition,target);
            GroupApprovals.delegate(db,approval,deputy);
            GroupApprovals.review(db,item,definition,row);
            var both=new ArrayList<Map<String,Object>>();
            for(var grant:matched) if(ApprovalDuties.matches(db,table,grant,record)) both.add(grant);
            return both;
        } finally {
            db.viewerId=viewer;
            db.viewerRole=role;
        }
    }

    /** Which of the reviewer's current pending reviews this arrangement would hand over now, and which would stay with them. */
    private static Map<String,Object> preview(Store.Db db,String table,Map<String,Object> duty,Map<String,Object> deputy) throws SQLException {
        var grant=duty==null ? map("duty_id","") : map("duty_id",duty.get("duty_id"),"condition_query",duty.get("condition"));
        var covered=new ArrayList<Map<String,Object>>();
        var retained=new ArrayList<Map<String,Object>>();
        var definition=Service.schema(db,table);
        int inspected=0;
        for(var row:db.all("SELECT a.* FROM os_approval a JOIN os_record r ON r.sys_id=a.record_id AND r.\"table\"=? WHERE a.approver_id=? AND a.status='requested' ORDER BY a.sequence DESC LIMIT 201",
                table,db.viewerId)) {
            if(++inspected>200) break;
            Map<String,Object> item;
            try { item=Service.readRecord(db,table,row.get("record_id").toString()); }
            catch(Failure hidden) { continue; }
            if(!Approvals.current(row,item,definition)) continue;
            String reason;
            try {
                reason=qualifying(db,table,row,item,definition,db.viewerRole,deputy.get("user_id").toString(),deputy.get("role").toString(),List.of(grant)).isEmpty() ? "outside_duty" : "";
            } catch(Failure denied) {
                reason="not_eligible";
            }
            var entry=map("approval_id",row.get("approval_id"),"record_id",row.get("record_id"),"table",table,
                    "number",FieldAccess.serialize(db,item).getOrDefault("number",""),"target_state",row.get("target_state"),"reason",reason);
            (reason.isEmpty()?covered:retained).add(entry);
        }
        return map("preview",true,"deputy",deputy.get("name"),"table",table,"duty",duty==null?"":duty.get("name"),
                "covered",covered.size()>50?covered.subList(0,50):covered,"covered_count",covered.size(),
                "retained",retained.size()>50?retained.subList(0,50):retained,"retained_count",retained.size(),"truncated",inspected>200);
    }

    static Map<String,Object> page(Store.Db db, Map<String,String> args) throws SQLException {
        staff(db);
        require(Set.of("before").containsAll(args.keySet()),"Only before is supported");
        long before;
        try { before=Long.parseLong(args.getOrDefault("before",Long.toString(Long.MAX_VALUE))); }
        catch(NumberFormatException invalid) {throw new Failure(400,"Invalid review cursor");}
        require(before>0,"Invalid review cursor");
        String day=LocalDate.now(ZoneOffset.UTC).toString();
        var windows=db.all("SELECT c.id,c.principal,c.record_table,c.starts,c.ends,c.principal_name,c.deputy_name,c.duty_id,COALESCE(d.name,'') AS duty_name,COALESCE(d.condition_query,'') AS duty_condition,"
                +" CASE WHEN c.revoked<>'' THEN 'revoked' WHEN c.ends<? THEN 'expired'"
                +" WHEN owner.user_id IS NULL OR deputy.user_id IS NULL OR owner.role NOT IN ('admin','agent') OR deputy.role NOT IN ('admin','agent') OR owner.auth_revision<>c.principal_revision OR deputy.auth_revision<>c.deputy_revision OR owner.active=0 OR deputy.active=0 OR owner.password_reset_required<>0 OR deputy.password_reset_required<>0 OR (c.duty_id<>'' AND d.active<>1) THEN 'invalidated'"
                +" WHEN c.starts>? THEN 'scheduled' ELSE 'active' END AS status"
                +PARTICIPANTS+" WHERE c.principal=? OR c.deputy=? ORDER BY CASE WHEN c.revoked='' AND c.ends>=? THEN 0 ELSE 1 END,c.starts,c.id",
                day,day,db.viewerId,db.viewerId,day);
        var reviews=new ArrayList<Map<String,Object>>();
        String next="";
        String sql="SELECT DISTINCT a.approval_id,a.record_id,a.sequence,c.record_table"+PARTICIPANTS
                +" JOIN os_approval a ON a.approver_id=c.principal JOIN os_record r ON r.sys_id=a.record_id AND r.\"table\"=c.record_table"
                +" WHERE "+CURRENT+" AND c.deputy=? AND a.status='requested' AND a.sequence<? ORDER BY a.sequence DESC";
        try(var query=db.statement(sql,day,day,db.viewerId,before)) {
            query.setFetchSize(50);
            try(var candidates=query.executeQuery()) {
                while(candidates.next()) {
                    String table=candidates.getString("record_table"),record=candidates.getString("record_id");
                    var row=db.one("SELECT * FROM os_approval WHERE approval_id=?",candidates.getString("approval_id"));
                    try {
                        var item=Service.readRecord(db,table,record);
                        var definition=Service.schema(db,table);
                        if(!Approvals.current(row,item,definition)) continue;
                        authorize(db,table,row,item,definition);
                        if(reviews.size()==50) {
                            next=reviews.getLast().get("sequence").toString();
                            break;
                        }
                        var review=Approvals.publicRow(row,item,definition);
                        review.put("sequence",candidates.getLong("sequence"));
                        review.put("table",table);
                        review.put("number",FieldAccess.serialize(db,item).getOrDefault("number",""));
                        reviews.add(review);
                    } catch (Failure denied) {
                        // Coverage never expands either reviewer's record, field or group permissions.
                    }
                }
            }
        }
        return map("windows",windows,"reviews",reviews,"decisions",decisions(db),"next_before",next,"tables",TABLES,"duties",ApprovalDuties.active(db),"today",day,"viewer",db.viewerId);
    }

    /** Handover history survives the end of a grant. Record and field access remain live. */
    private static List<Map<String,Object>> decisions(Store.Db db) throws SQLException {
        var permittedTables=new ArrayList<String>();
        for (String table : TABLES) {
            var definition=Service.schema(db,table);
            if (RecordPolicy.allows(definition,"read",db.viewerRole) && FieldAccess.allowed(db,definition,"state"))
                permittedTables.add(table);
        }
        if(permittedTables.isEmpty()) return List.of();
        var parameters=new ArrayList<Object>(List.of(db.viewerId,db.viewerId));
        parameters.addAll(permittedTables);
        String scope=RecordAccess.filter(db,"r.sys_id",parameters);
        String tables=String.join(",",Collections.nCopies(permittedTables.size(),"?"));
        return db.all("SELECT a.record_id,a.approval_id,a.covered_for,a.approver_name,a.status,a.decided_at,c.record_table,COALESCE(d.name,'') AS duty_name"
                +" FROM os_approval_cover c JOIN os_approval a ON a.cover_id=c.id JOIN os_record r ON r.sys_id=a.record_id LEFT JOIN os_approval_duty d ON d.duty_id=c.duty_id"
                +" WHERE (c.principal=? OR c.deputy=?) AND a.cover_id<>'' AND r.\"table\" IN ("+tables+") AND "+scope
                +" ORDER BY a.decided_at DESC,a.sequence DESC LIMIT 50",parameters.toArray());
    }

}
