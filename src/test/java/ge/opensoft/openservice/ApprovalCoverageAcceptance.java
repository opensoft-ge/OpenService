package ge.opensoft.openservice;

import static ge.opensoft.openservice.Values.*;
import static ge.opensoft.openservice.WorkflowSupport.*;
import static org.junit.jupiter.api.Assertions.*;
import java.time.*;
import java.util.*;

final class ApprovalCoverageAcceptance {
    static final String API="/api/openservice/me/approval-coverage", OWNER="LeaveOwner", DEPUTY="LeaveDeputy", THIRD="LeaveThird";
    /** Read on each use, so a run that crosses midnight UTC still schedules a current window. */
    static String today(){return LocalDate.now(ZoneOffset.UTC).toString();}
    static Map<String,Object> window(String deputy,String table,String start,String end){
        return map("operation","schedule","deputy",deputy,"table",table,"starts",start,"ends",end);
    }
    static Map<String,Object> page(WorkflowSupport h,String user,String query)throws Exception{
        return TransferAcceptance.result(h.get(API+query,auth(user)),200);
    }
    static String create(WorkflowSupport h,String owner,String deputy,String table)throws Exception{
        return TransferAcceptance.result(h.json("POST",API,window(deputy,table,today(),today()),auth(owner)),200).get("id").toString();
    }
    static String path(String table,String record){return "/api/openservice/records/"+table+"/"+record+"/approvals";}
    static String review(WorkflowSupport h,String path,String target,String approver,String actor)throws Exception{
        var row=TransferAcceptance.result(h.json("POST",path,map("expected_revision",0,"approver",approver,"target_state",target,"reason","Verify equipment request"),auth(actor)),201);
        return row.get("approval_id").toString();
    }
    static void run(WorkflowSupport h) throws Exception {
        for(String user:List.of(OWNER,DEPUTY,THIRD))h.account(user,"agent");
        h.account("LeaveEmployee","requester");
        var inputs=window(DEPUTY,"sc_request",today(),today());
        assertEquals(403,h.get(API,auth("LeaveEmployee")).statusCode());
        assertEquals(403,h.json("POST",API,inputs,auth("LeaveEmployee")).statusCode());
        assertEquals(400,h.get(API+"?wrong=1",auth(OWNER)).statusCode());
        for(String cursor:List.of("invalid","0"))assertEquals(400,h.get(API+"?before="+cursor,auth(DEPUTY)).statusCode());
        for(var bad:List.of(map("operation","unknown"),map("operation","schedule"),map("operation","revoke"),
                window(OWNER,"incident",today(),today()),window("LeaveEmployee","incident",today(),today()),
                window(DEPUTY,"secret",today(),today()),window(DEPUTY,"incident","2027-99-99",today()),
                window(DEPUTY,"incident","2020-01-01","2020-01-02"),window(DEPUTY,"incident","2099-01-01",today())))
            assertEquals(400,h.json("POST",API,bad,auth(OWNER)).statusCode(),bad.toString());
        String grant=create(h,OWNER,DEPUTY,"sc_request");
        assertEquals(409,h.json("POST",API,inputs,auth(OWNER)).statusCode());
        assertEquals(404,h.json("POST",API,map("operation","revoke","id",grant),auth(DEPUTY)).statusCode());
        create(h,DEPUTY,THIRD,"sc_request");
        String future=LocalDate.now(ZoneOffset.UTC).plusDays(1).toString();
        TransferAcceptance.result(h.json("POST",API,window(DEPUTY,"incident",future,future),auth(OWNER)),200);
        var offering=TransferAcceptance.result(h.json("POST","/api/openservice/catalogue",CatalogueAcceptance.offering("Replacement laptop",0,true),auth("admin")),201);
        String record=TransferAcceptance.result(h.json("POST","/api/openservice/catalogue/"+offering.get("offering_id")+"/order",map("revision",1,"details","Broken hinge","key",id()),auth("LeaveEmployee")),201).get("sys_id").toString();
        Map<String,Object> original;
        try(var db=h.store.open()){original=Service.schema(db,"sc_request");}
        var definition=new LinkedHashMap<>(original);
        definition.put("transition_rules",map("fulfilling",map("min_approvals",1,"reauthenticate",true)));
        ReferencePickerAcceptance.writeSchema(h,"sc_request",definition);
        try{
            String reviews=path("sc_request",record), approval=review(h,reviews,"fulfilling",OWNER,"admin"), decision=reviews+"/"+approval+"/decision";
            String resource="/api/now/table/sc_request/"+record;
            var payload=map("decision","approved","comment","Covered on leave");
            assertEquals(409,h.json("PATCH",resource,map("state","fulfilling"),auth("admin")).statusCode());
            assertTrue(objects(page(h,THIRD,"").get("reviews")).isEmpty());
            assertEquals(403,h.json("POST",decision,payload,auth(THIRD)).statusCode());
            assertEquals(403,h.json("POST",reviews+"/"+approval+"/delegate",map("approver",THIRD),auth(DEPUTY)).statusCode());
            assertEquals(approval,objects(page(h,DEPUTY,"").get("reviews")).getFirst().get("approval_id"));
            assertEquals(400,h.json("POST",decision,payload,auth(DEPUTY)).statusCode());
            String deputyId;
            try(var db=h.store.open()){deputyId=RecordAccess.owner(db,DEPUTY);}
            ProblemInvestigationsAcceptance.access(h,"sc_request",record,"private",deputyId);
            assertTrue(objects(page(h,DEPUTY,"").get("reviews")).isEmpty());
            payload.put("current_password",PASSWORD);
            assertEquals(404,h.json("POST",decision,payload,auth(DEPUTY)).statusCode());
            ProblemInvestigationsAcceptance.access(h,"sc_request",record,"workspace","");
            try(var db=h.store.open()){
                db.update("UPDATE os_approval_cover SET ends='2000-01-01' WHERE id=?",grant);
                db.connection.commit();
            }
            assertTrue(objects(page(h,DEPUTY,"").get("reviews")).isEmpty());
            assertEquals(403,h.json("POST",decision,payload,auth(DEPUTY)).statusCode());
            try(var db=h.store.open()){db.update("UPDATE os_approval_cover SET ends=? WHERE id=?",today(),grant);db.connection.commit();}
            var decided=TransferAcceptance.result(h.json("POST",decision,payload,auth(DEPUTY)),200);
            assertEquals(DEPUTY,decided.get("approver_name"));assertEquals(OWNER,decided.get("covered_for"));assertEquals(grant,decided.get("cover_id"));
            assertEquals(approval,objects(page(h,OWNER,"").get("decisions")).getFirst().get("approval_id"));
            assertEquals(approval,objects(page(h,DEPUTY,"").get("decisions")).getFirst().get("approval_id"));
            assertTrue(objects(page(h,THIRD,"").get("decisions")).isEmpty());
            ProblemInvestigationsAcceptance.access(h,"sc_request",record,"private",deputyId);
            assertTrue(objects(page(h,OWNER,"").get("decisions")).isEmpty());
            ProblemInvestigationsAcceptance.access(h,"sc_request",record,"workspace","");
            try(var db=h.store.open()){
                ApprovalTest.as(db,DEPUTY);
                for(String name:ApprovalCoverage.TABLES){
                    var schema=Service.schema(db,name);
                    if(name.equals("incident")) schema.put("record_roles",map("read",List.of("admin")));
                    else schema.put("field_rules",map("state",map("read_roles",List.of("admin"))));
                    db.update("UPDATE os_schema SET definition="+db.jsonParameter()+" WHERE name=?",JSON.writeValueAsString(schema),name);
                }
                assertTrue(objects(ApprovalCoverage.page(db,Map.of()).get("decisions")).isEmpty());
                db.connection.rollback();
            }
            assertEquals(409,h.json("POST",decision,payload,auth(DEPUTY)).statusCode());
            assertEquals(409,h.json("PATCH",resource,map("state","fulfilling"),auth(DEPUTY)).statusCode());
            assertEquals(200,h.json("PATCH",resource,map("state","fulfilling"),auth("admin")).statusCode());
            assertEquals(200,h.json("PATCH",resource,map("state","complete"),auth("admin")).statusCode());
            assertEquals("complete",TransferAcceptance.result(h.get(resource,auth("LeaveEmployee")),200).get("state"));
        }finally{ReferencePickerAcceptance.writeSchema(h,"sc_request",original);}
        // Insert same-proposal peers and independent pending records to exercise eligibility filtering and paging.
        String reviewRecord=h.add("incident").get("sys_id").toString(), reviews=path("incident",reviewRecord);
        String pending=review(h,reviews,"2",OWNER,"admin"), decision=reviews+"/"+pending+"/decision";
        assertTrue(objects(page(h,DEPUTY,"").get("reviews")).isEmpty());
        String incidentGrant=create(h,OWNER,DEPUTY,"incident");
        String duplicate=review(h,reviews,"2",DEPUTY,"admin");
        assertEquals(409,h.json("POST",decision,map("decision","approved","comment",""),auth(DEPUTY)).statusCode());
        try(var db=h.store.open()){
            db.update("UPDATE os_approval SET status='withdrawn' WHERE approval_id=?",duplicate);
            db.update("UPDATE os_approval SET requested_by=? WHERE approval_id=?",RecordAccess.owner(db,DEPUTY),pending);db.connection.commit();
        }
        assertEquals(403,h.json("POST",decision,map("decision","approved","comment",""),auth(DEPUTY)).statusCode());
        try(var db=h.store.open()){
            String admin=PlatformFoundationTest.bind(db),owner=RecordAccess.owner(db,OWNER),deputy=RecordAccess.owner(db,DEPUTY);
            db.update("UPDATE os_approval SET requested_by=? WHERE approval_id=?",admin,pending);
            db.update("INSERT INTO os_reported_incident(incident_id,reporter,submission_key,summary,details) VALUES(?,?,?,?,?)",reviewRecord,deputy,id(),"Reported outage","By substitute");
            db.connection.commit();
        }
        assertEquals(403,h.json("POST",decision,map("decision","approved","comment",""),auth(DEPUTY)).statusCode());
        try(var db=h.store.open()){
            PlatformFoundationTest.bind(db);
            db.update("DELETE FROM os_reported_incident WHERE incident_id=?",reviewRecord);
            db.update("UPDATE os_approval SET record_revision=99 WHERE approval_id=?",pending);db.connection.commit();
        }
        assertTrue(objects(page(h,DEPUTY,"").get("reviews")).isEmpty());
        try(var db=h.store.open()){
            PlatformFoundationTest.bind(db);
            db.update("UPDATE os_approval SET record_revision=0 WHERE approval_id=?",pending);
            for(int i=0;i<50;i++){
                String r=PlatformFoundationTest.record(db,"incident","Covered "+i);
                db.update("INSERT INTO os_approval(approval_id,record_id,record_revision,schema_version,target_state,requested_by,requester_name,approver_id,approver_name,status,reason,comment,created_at,decided_at,decision_revision) SELECT ?,?,record_revision,schema_version,target_state,requested_by,requester_name,approver_id,approver_name,status,reason,comment,created_at,decided_at,decision_revision FROM os_approval WHERE approval_id=?",id(),r,pending);
            }
            db.connection.commit();
        }
        var first=page(h,DEPUTY,"");assertEquals(50,objects(first.get("reviews")).size());
        var last=page(h,DEPUTY,"?before="+first.get("next_before"));assertEquals(1,objects(last.get("reviews")).size());assertEquals("",last.get("next_before"));
        try(var db=h.store.open()){db.update("UPDATE os_approval_cover SET deputy_revision=deputy_revision+1 WHERE id=?",incidentGrant);db.connection.commit();}
        assertTrue(objects(page(h,DEPUTY,"").get("reviews")).isEmpty());
        TransferAcceptance.result(h.json("POST",API,map("operation","revoke","id",incidentGrant),auth(OWNER)),200);
        assertEquals(403,h.json("POST",decision,map("decision","rejected","comment","Already revoked"),auth(DEPUTY)).statusCode());
        assertEquals(404,h.json("POST",API,map("operation","revoke","id",incidentGrant),auth(OWNER)).statusCode());
        // Catalogue request ownership is independent of the staff member who requested approval.
        try(var db=h.store.open()){db.update("INSERT INTO os_requester_record(record_id,user_id) VALUES(?,?)",reviewRecord,RecordAccess.owner(db,DEPUTY));db.connection.commit();}
        create(h,OWNER,DEPUTY,"incident");
        assertEquals(403,h.json("POST",decision,map("decision","approved","comment",""),auth(DEPUTY)).statusCode());
        verifyGroupAndRace(h);
    }

    static void verifyGroupAndRace(WorkflowSupport h) throws Exception {
        Map<String,Object> original;
        String record,group;
        try(var db=h.store.open()){
            PlatformFoundationTest.bind(db);
            original=Service.schema(db,"incident");
            group=PlatformFoundationTest.record(db,"sys_user_group","Escalation reviewers");
            GroupMembers.change(db,group,db.viewerId,map("user_id",RecordAccess.owner(db,OWNER)),true);
            GroupApprovals.configure(db,"incident",map("version",Approvals.version(original),"target_state","2","groups",List.of(group)));
            record=PlatformFoundationTest.record(db,"incident","Stage approval");
            db.connection.commit();
        }
        try {
            var f=map("table","incident","id",record,"a",OWNER);
            GroupApprovalsAcceptance.request(h,f);
            String approval=GroupApprovalsAcceptance.pending(h,f,"a");
            String decision=path("incident",record)+"/"+approval+"/decision";
            var input=map("decision","approved","comment","Covering for leave");
            assertEquals(400,h.json("POST",decision,input,auth(DEPUTY)).statusCode());
            try(var db=h.store.open()){
                PlatformFoundationTest.bind(db);
                GroupMembers.change(db,group,db.viewerId,map("user_id",RecordAccess.owner(db,DEPUTY)),true);
                db.connection.commit();
            }
            var start=new java.util.concurrent.CountDownLatch(1);
            try(var threads=java.util.concurrent.Executors.newFixedThreadPool(2)){
                var principal=threads.submit(()->{start.await();return h.json("POST",decision,input,auth(OWNER)).statusCode();});
                var substitute=threads.submit(()->{start.await();return h.json("POST",decision,input,auth(DEPUTY)).statusCode();});
                start.countDown();
                var results=List.of(principal.get(15,java.util.concurrent.TimeUnit.SECONDS),substitute.get(15,java.util.concurrent.TimeUnit.SECONDS));
                assertEquals(1,Collections.frequency(results,200),results.toString());
                assertTrue(results.stream().allMatch(code->Set.of(200,403,409).contains(code)),results.toString());
            }
            assertEquals(200,h.json("PATCH","/api/now/table/incident/"+record,map("state","2"),auth("admin")).statusCode());
        } finally {ReferencePickerAcceptance.writeSchema(h,"incident",original);}
    }
}
