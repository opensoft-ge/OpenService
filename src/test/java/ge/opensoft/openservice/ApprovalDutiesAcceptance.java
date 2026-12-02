package ge.opensoft.openservice;

import static ge.opensoft.openservice.Values.*;
import static ge.opensoft.openservice.WorkflowSupport.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.*;

/** A reviewer hands routine requests to one substitute and other work to another, while unmatched reviews stay with them. */
final class ApprovalDutiesAcceptance {
    static final String DUTIES="/api/openservice/approval-duties", COVER=ApprovalCoverageAcceptance.API;
    static final String OWNER="DutyOwner", DEPUTY="DutyDeputy", SECOND="DutySecond";

    static Map<String,Object> duty(String name,String table,String condition) {
        return map("operation","create","name",name,"description","Routine "+name.toLowerCase(Locale.ROOT),"table",table,"condition",condition);
    }

    static Map<String,Object> edit(Map<String,Object> duty,String condition,boolean active) {
        return map("operation","update","id",duty.get("duty_id"),"revision",duty.get("revision"),"name",duty.get("name"),"description",duty.get("description"),"condition",condition,"active",active);
    }

    static Map<String,Object> with(Map<String,Object> body,String key,Object value) {
        var copy=new LinkedHashMap<>(body);
        copy.put(key,value);
        return copy;
    }

    static Map<String,Object> window(String operation,String deputy,Object duty) {
        return map("operation",operation,"deputy",deputy,"duty",duty,"starts",ApprovalCoverageAcceptance.today(),"ends",ApprovalCoverageAcceptance.today());
    }

    static List<Object> reviews(WorkflowSupport h,String user) throws Exception {
        return objects(ApprovalCoverageAcceptance.page(h,user,"").get("reviews")).stream().map(review->review.get("approval_id")).toList();
    }

    static void run(WorkflowSupport h) throws Exception {
        for(String user:List.of(OWNER,DEPUTY,SECOND)) h.account(user,"agent");
        h.account("DutyEmployee","requester");
        assertEquals(403,h.get(DUTIES,auth(DEPUTY)).statusCode());
        assertEquals(403,h.json("POST",DUTIES,duty("Laptops","sc_request","short_description=Replacement laptop"),auth(DEPUTY)).statusCode());
        assertEquals(400,h.get(DUTIES+"?x=1",auth("admin")).statusCode());
        for (var bad : List.of(map("operation","create"),duty("Laptops","secret","short_description=Replacement laptop"),duty("Laptops","sc_request",""),
                duty("Laptops","sc_request","ORDERBYnumber"),duty("Laptops","sc_request","short_description=Replacement laptop^ORDERBYDESCnumber"),
                duty("Laptops","sc_request","unknown_field=1"),duty(" ","sc_request","priority=4"),map("operation","update"),
                with(duty("Laptops","sc_request","priority=4"),"description",7),with(duty("Laptops","sc_request","priority=4"),"description","x".repeat(401)),
                with(duty("Laptops","sc_request","priority=4"),"description","nul\0"),map("operation","delete")))
            assertEquals(400,h.json("POST",DUTIES,bad,auth("admin")).statusCode(),bad.toString());
        var laptops=TransferAcceptance.result(h.json("POST",DUTIES,duty("Laptops","sc_request","short_description=Replacement laptop"),auth("admin")),200);
        assertEquals(List.of(1,true,"sc_request",0L),List.of(laptops.get("revision"),laptops.get("active"),laptops.get("table"),((Number)laptops.get("windows")).longValue()));
        assertEquals(409,h.json("POST",DUTIES,duty("Laptops","incident","priority=4"),auth("admin")).statusCode());
        var servers=TransferAcceptance.result(h.json("POST",DUTIES,duty("Servers","sc_request","short_description=Server"),auth("admin")),200);
        assertEquals(409,h.json("POST",DUTIES,map("operation","update","id",servers.get("duty_id"),"revision",7,"name","Servers","description","","condition","short_description=Server","active",true),auth("admin")).statusCode());
        assertEquals(404,h.json("POST",DUTIES,map("operation","update","id","missing","revision",1,"name","Servers","description","","condition","short_description=Server","active",true),auth("admin")).statusCode());
        assertEquals(400,h.json("POST",DUTIES,map("operation","update","id",servers.get("duty_id"),"revision","1","name","Servers","description","","condition","short_description=Server","active",true),auth("admin")).statusCode());
        assertEquals(400,h.json("POST",DUTIES,with(edit(servers,"short_description=Server",true),"active","true"),auth("admin")).statusCode());
        assertEquals(409,h.json("POST",DUTIES,map("operation","update","id",servers.get("duty_id"),"revision",1,"name","Laptops","description","","condition","short_description=Server","active",true),auth("admin")).statusCode());
        // An unused duty can still be corrected.
        servers=TransferAcceptance.result(h.json("POST",DUTIES,edit(servers,"short_description=Server purchase",true),auth("admin")),200);
        assertEquals(List.of(2,"short_description=Server purchase"),List.of(servers.get("revision"),servers.get("condition")));

        String laptop,server,urgent;
        try(var db=h.store.open()){
            PlatformFoundationTest.bind(db);
            laptop=PlatformFoundationTest.record(db,"sc_request","Replacement laptop");
            server=PlatformFoundationTest.record(db,"sc_request","Server purchase");
            urgent=PlatformFoundationTest.record(db,"sc_request","Replacement laptop");
            db.connection.commit();
        }
        String laptopReview=ApprovalCoverageAcceptance.review(h,ApprovalCoverageAcceptance.path("sc_request",laptop),"fulfilling",OWNER,"admin");
        String serverReview=ApprovalCoverageAcceptance.review(h,ApprovalCoverageAcceptance.path("sc_request",server),"fulfilling",OWNER,"admin");
        String urgentReview=ApprovalCoverageAcceptance.review(h,ApprovalCoverageAcceptance.path("sc_request",urgent),"fulfilling",OWNER,"admin");

        // The preview shows what would be handed over and what stays, and creates nothing.
        var preview=TransferAcceptance.result(h.json("POST",COVER,window("preview",DEPUTY,laptops.get("duty_id")),auth(OWNER)),200);
        assertEquals(List.of(true,DEPUTY,"Laptops",2,1,false),List.of(preview.get("preview"),preview.get("deputy"),preview.get("duty"),preview.get("covered_count"),preview.get("retained_count"),preview.get("truncated")));
        assertEquals(Set.of(laptopReview,urgentReview),new HashSet<>(objects(preview.get("covered")).stream().map(item->item.get("approval_id")).toList()));
        assertEquals(List.of(map("approval_id",serverReview,"reason","outside_duty")),objects(preview.get("retained")).stream().map(item->map("approval_id",item.get("approval_id"),"reason",item.get("reason"))).toList());
        var whole=TransferAcceptance.result(h.json("POST",COVER,map("operation","preview","deputy",DEPUTY,"table","sc_request","starts",ApprovalCoverageAcceptance.today(),"ends",ApprovalCoverageAcceptance.today()),auth(OWNER)),200);
        assertEquals(List.of(3,0,""),List.of(whole.get("covered_count"),whole.get("retained_count"),whole.get("duty")));
        assertTrue(objects(ApprovalCoverageAcceptance.page(h,OWNER,"").get("windows")).isEmpty());
        assertEquals(400,h.json("POST",COVER,window("preview",DEPUTY,"missing"),auth(OWNER)).statusCode());
        assertEquals(400,h.json("POST",COVER,map("operation","preview","deputy",DEPUTY,"duty",laptops.get("duty_id"),"table","sc_request","starts",ApprovalCoverageAcceptance.today(),"ends",ApprovalCoverageAcceptance.today()),auth(OWNER)).statusCode());
        assertEquals(403,h.json("POST",COVER,window("preview",DEPUTY,laptops.get("duty_id")),auth("DutyEmployee")).statusCode());

        String grant=TransferAcceptance.result(h.json("POST",COVER,window("schedule",DEPUTY,laptops.get("duty_id")),auth(OWNER)),200).get("id").toString();
        assertEquals(409,h.json("POST",COVER,window("schedule",SECOND,laptops.get("duty_id")),auth(OWNER)).statusCode());
        assertEquals(409,h.json("POST",COVER,map("operation","schedule","deputy",SECOND,"table","sc_request","starts",ApprovalCoverageAcceptance.today(),"ends",ApprovalCoverageAcceptance.today()),auth(OWNER)).statusCode());
        assertEquals(409,h.json("POST",COVER,window("preview",SECOND,laptops.get("duty_id")),auth(OWNER)).statusCode());
        // Different duties on the same record type can go to different substitutes at the same time.
        TransferAcceptance.result(h.json("POST",COVER,window("schedule",SECOND,servers.get("duty_id")),auth(OWNER)),200);
        var windows=objects(ApprovalCoverageAcceptance.page(h,OWNER,"").get("windows"));
        assertEquals(Set.of("Laptops|short_description=Replacement laptop|active","Servers|short_description=Server purchase|active"),
                new HashSet<>(windows.stream().map(w->w.get("duty_name")+"|"+w.get("duty_condition")+"|"+w.get("status")).toList()));

        assertEquals(Set.of(laptopReview,urgentReview),new HashSet<>(reviews(h,DEPUTY)));
        assertEquals(List.of(serverReview),reviews(h,SECOND));
        String serverDecision=ApprovalCoverageAcceptance.path("sc_request",server)+"/"+serverReview+"/decision";
        assertEquals(403,h.json("POST",serverDecision,map("decision","approved","comment",""),auth(DEPUTY)).statusCode());
        String laptopDecision=ApprovalCoverageAcceptance.path("sc_request",laptop)+"/"+laptopReview+"/decision";
        var decided=TransferAcceptance.result(h.json("POST",laptopDecision,map("decision","approved","comment","Routine replacement"),auth(DEPUTY)),200);
        assertEquals(List.of(DEPUTY,OWNER,grant),List.of(decided.get("approver_name"),decided.get("covered_for"),decided.get("cover_id")));
        assertEquals("Laptops",objects(ApprovalCoverageAcceptance.page(h,OWNER,"").get("decisions")).getFirst().get("duty_name"));
        try(var db=h.store.open()){
            PlatformFoundationTest.bind(db);
            var audit=db.one("SELECT detail FROM os_event WHERE record_id=? AND action='approval.covered'",laptop);
            assertTrue(audit.get("detail").toString().contains(laptops.get("duty_id").toString()),audit.toString());
        }

        // A duty never reveals a field either reviewer cannot read: the condition no longer matches for them.
        Map<String,Object> original;
        try(var db=h.store.open()){original=Service.schema(db,"sc_request");}
        var hidden=new LinkedHashMap<>(original);
        hidden.put("field_rules",map("short_description",map("read_roles",List.of("admin"))));
        ReferencePickerAcceptance.writeSchema(h,"sc_request",hidden);
        try{
            assertEquals(List.of(),reviews(h,DEPUTY));
            String urgentDecision=ApprovalCoverageAcceptance.path("sc_request",urgent)+"/"+urgentReview+"/decision";
            assertEquals(403,h.json("POST",urgentDecision,map("decision","approved","comment",""),auth(DEPUTY)).statusCode());
        } finally {ReferencePickerAcceptance.writeSchema(h,"sc_request",original);}
        assertEquals(List.of(urgentReview),reviews(h,DEPUTY));

        // A used duty keeps its condition; deactivating it stops covered decisions until it is active again.
        laptops=objects(TransferAcceptance.result(h.get(DUTIES,auth("admin")),200).get("duties")).stream().filter(d->d.get("name").equals("Laptops")).findFirst().orElseThrow();
        assertEquals(1L,((Number)laptops.get("windows")).longValue());
        assertEquals(409,h.json("POST",DUTIES,edit(laptops,"short_description=Anything",true),auth("admin")).statusCode());
        laptops=TransferAcceptance.result(h.json("POST",DUTIES,edit(laptops,laptops.get("condition").toString(),false),auth("admin")),200);
        assertEquals(false,laptops.get("active"));
        assertEquals("invalidated",objects(ApprovalCoverageAcceptance.page(h,OWNER,"").get("windows")).stream().filter(w->w.get("id").equals(grant)).findFirst().orElseThrow().get("status"));
        assertFalse(objects(ApprovalCoverageAcceptance.page(h,OWNER,"").get("duties")).stream().anyMatch(d->d.get("name").equals("Laptops")));
        assertEquals(List.of(),reviews(h,DEPUTY));
        String urgentDecision=ApprovalCoverageAcceptance.path("sc_request",urgent)+"/"+urgentReview+"/decision";
        assertEquals(403,h.json("POST",urgentDecision,map("decision","approved","comment",""),auth(DEPUTY)).statusCode());
        assertEquals(400,h.json("POST",COVER,window("schedule",SECOND,laptops.get("duty_id")),auth(OWNER)).statusCode());
        laptops=TransferAcceptance.result(h.json("POST",DUTIES,edit(laptops,laptops.get("condition").toString(),true),auth("admin")),200);
        assertEquals(List.of(urgentReview),reviews(h,DEPUTY));
        // The original reviewer keeps every review, including those a duty hands over.
        assertEquals(200,h.json("POST",serverDecision,map("decision","approved","comment","Kept"),auth(OWNER)).statusCode());
        assertEquals(List.of(),reviews(h,SECOND));
    }

    /** The preview checks at most 200 pending reviews and lists at most 50 of each kind, skipping reviews the reviewer cannot use. */
    static void previewLimits(WorkflowSupport h) throws Exception {
        String owner="DutyBulkOwner", deputy="DutyBulkDeputy";
        for(String user:List.of(owner,deputy)) h.account(user,"agent");
        var bulk=TransferAcceptance.result(h.json("POST",DUTIES,duty("Bulk laptops","sc_request","short_description=Bulk laptop"),auth("admin")),200);
        String seedRecord,hidden;
        var matching=new HashSet<String>();
        try(var db=h.store.open()){
            PlatformFoundationTest.bind(db);
            seedRecord=PlatformFoundationTest.record(db,"sc_request","Bulk server");
            db.connection.commit();
        }
        String seed=ApprovalCoverageAcceptance.review(h,ApprovalCoverageAcceptance.path("sc_request",seedRecord),"fulfilling",owner,"admin");
        try(var db=h.store.open()){
            PlatformFoundationTest.bind(db);
            String copy="INSERT INTO os_approval(approval_id,record_id,record_revision,schema_version,target_state,requested_by,requester_name,approver_id,approver_name,status,reason,comment,created_at,decided_at,decision_revision)"
                    +" SELECT ?,?,?,schema_version,target_state,requested_by,requester_name,approver_id,approver_name,status,reason,comment,created_at,decided_at,decision_revision FROM os_approval WHERE approval_id=?";
            // Oldest first: the seed and 138 more outside the duty (three fall beyond the 200 checked), 60 inside it, then three special cases.
            for(int i=0;i<138;i++) db.update(copy,id(),PlatformFoundationTest.record(db,"sc_request","Bulk server"),0,seed);
            for(int i=0;i<60;i++) {
                String record=PlatformFoundationTest.record(db,"sc_request","Bulk laptop");
                matching.add(record);
                db.update(copy,id(),record,0,seed);
            }
            hidden=PlatformFoundationTest.record(db,"sc_request","Bulk laptop");
            db.update(copy,id(),hidden,0,seed);
            db.update(copy,id(),PlatformFoundationTest.record(db,"sc_request","Bulk laptop"),99,seed);
            String requested=id();
            db.update(copy,requested,PlatformFoundationTest.record(db,"sc_request","Bulk laptop"),0,seed);
            db.update("UPDATE os_approval SET requested_by=? WHERE approval_id=?",RecordAccess.owner(db,deputy),requested);
            db.connection.commit();
        }
        String admin;
        try(var db=h.store.open()){admin=RecordAccess.owner(db,"admin");}
        ProblemInvestigationsAcceptance.access(h,"sc_request",hidden,"private",admin);
        var preview=TransferAcceptance.result(h.json("POST",COVER,window("preview",deputy,bulk.get("duty_id")),auth(owner)),200);
        assertEquals(List.of(60,138,true,50,50),List.of(preview.get("covered_count"),preview.get("retained_count"),preview.get("truncated"),
                objects(preview.get("covered")).size(),objects(preview.get("retained")).size()));
        assertEquals("not_eligible",objects(preview.get("retained")).getFirst().get("reason"));
        assertTrue(objects(preview.get("covered")).stream().allMatch(item->matching.contains(item.get("record_id"))));

        // A condition field the reviewer can read but the substitute cannot keeps the review with the reviewer.
        h.account("DutyAdminOwner","admin");
        String adminRecord;
        try(var db=h.store.open()){
            PlatformFoundationTest.bind(db);
            adminRecord=PlatformFoundationTest.record(db,"sc_request","Bulk laptop");
            db.connection.commit();
            ApprovalTest.as(db,deputy);
            assertThrows(Failure.class,()->ApprovalDuties.list(db));
        }
        ApprovalCoverageAcceptance.review(h,ApprovalCoverageAcceptance.path("sc_request",adminRecord),"fulfilling","DutyAdminOwner","admin");
        Map<String,Object> original;
        try(var db=h.store.open()){original=Service.schema(db,"sc_request");}
        var restricted=new LinkedHashMap<>(original);
        restricted.put("field_rules",map("short_description",map("read_roles",List.of("admin"))));
        ReferencePickerAcceptance.writeSchema(h,"sc_request",restricted);
        try{
            var partial=TransferAcceptance.result(h.json("POST",COVER,window("preview",deputy,bulk.get("duty_id")),auth("DutyAdminOwner")),200);
            assertEquals(List.of(0,1,"outside_duty"),List.of(partial.get("covered_count"),partial.get("retained_count"),objects(partial.get("retained")).getFirst().get("reason")));
        } finally {ReferencePickerAcceptance.writeSchema(h,"sc_request",original);}

        // At most 200 duties can exist.
        var fillers=new ArrayList<String>();
        try(var db=h.store.open()){
            PlatformFoundationTest.bind(db);
            for(long i=db.count("SELECT COUNT(*) FROM os_approval_duty");i<200;i++){
                String filler=id();
                fillers.add(filler);
                db.update("INSERT INTO os_approval_duty(duty_id,name,description,record_table,condition_query,active,revision,created_by,updated_at) VALUES(?,?,'','incident','priority=4',0,1,'','')",filler,"Filler "+filler);
            }
            db.connection.commit();
        }
        try{
            assertEquals(400,h.json("POST",DUTIES,duty("One too many","incident","priority=4"),auth("admin")).statusCode());
        } finally {
            try(var db=h.store.open()){
                for(String filler:fillers) db.update("DELETE FROM os_approval_duty WHERE duty_id=?",filler);
                db.connection.commit();
            }
        }
    }
}
