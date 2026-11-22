package ge.opensoft.openservice;

import static ge.opensoft.openservice.Values.*;
import static ge.opensoft.openservice.WorkflowSupport.*;
import static org.junit.jupiter.api.Assertions.*;

import java.net.http.HttpResponse;
import java.util.*;
import java.util.concurrent.*;

final class IncidentFamilyAcceptance {
    private final WorkflowSupport h;
    private final String admin=auth("admin"), employee=auth("FamilyReporter"), agent=auth("FamilyAgent");
    private static final String REPORTS="/api/openservice/reported-incidents";
    private static final String TABLE="/api/now/table/incident/";

    private IncidentFamilyAcceptance(WorkflowSupport h){this.h=h;}
    static void run(WorkflowSupport h) throws Exception {new IncidentFamilyAcceptance(h).journey();}

    private static Map<String,Object> result(HttpResponse<byte[]> response,int expected){
        assertEquals(expected,response.statusCode(),html(response));return object(parsed(response).get("result"));
    }
    private static String family(String id){return "/api/openservice/incidents/"+id+"/family";}
    private Map<String,Object> record(String id)throws Exception{return result(h.get(TABLE+id,admin),200);}
    private String revision(String id)throws Exception{return record(id).get("sys_mod_count").toString();}
    private String state(String id)throws Exception{return record(id).get("state").toString();}
    private Map<String,Object> view(String id)throws Exception{return result(h.get(family(id),admin),200);}
    private String hold(String id)throws Exception{return view(id).get("hold_reason").toString();}
    private void patch(String id,String target,int status)throws Exception{
        var r=h.json("PATCH",TABLE+id,map("state",target),admin);assertEquals(status,r.statusCode(),html(r));
    }
    private Map<String,Object> input(String id,String op,String key,Object value)throws Exception{
        return map("operation",op,"revision",revision(id),key,value);
    }
    private void act(String id,String op,String key,Object val,int status)throws Exception{
        var r=h.json("POST",family(id),input(id,op,key,val),admin);assertEquals(status,r.statusCode(),html(r));
    }
    private Map<String,Object> report(String summary)throws Exception{
        return result(h.json("POST",REPORTS,map("short_description",summary,"description","Office outage","key",id()),employee),201);
    }
    private void candidate(String id,String op)throws Exception{
        var path="/api/openservice/incidents/"+id+"/major";
        var page=result(h.get(path,admin),200);
        var b=map("operation",op,"revision",object(page.get("major")).get("revision"),"record_revision",Integer.parseInt(revision(id)),"reason","Outage investigation");
        if(op.equals("propose"))b.put("impact","Multiple offices");
        result(h.json("POST",path,b,admin),200);
    }

    private void journey() throws Exception {
        h.account("FamilyReporter","requester");h.account("FamilyAgent","agent");h.account("OtherFamily","requester");
        assertEquals(302,h.protectedForm("/admin/starter-desk",map("operation","install"),admin).statusCode());
        var root=report("Regional VPN");var leaf=report("Branch VPN");
        String parent=root.get("incident_id").toString(),child=leaf.get("incident_id").toString();
        String number=leaf.get("number").toString(),rootNumber=root.get("number").toString();
        var spare=h.add("incident");String spareId=spare.get("sys_id").toString();
        assertEquals(403,h.get(family(parent),employee).statusCode());
        assertEquals(400,h.json("POST",family(parent),map("operation","unexpected"),admin).statusCode());
        assertEquals(400,h.json("POST",family(parent),map("operation","link"),admin).statusCode());
        act(parent,"link","number","INC999999999999",404);
        act(parent,"link","number",rootNumber,409);
        var originalLink=input(parent,"link","number",number);
        result(h.json("POST",family(parent),originalLink,agent),200);
        assertEquals(409,h.json("POST",family(parent),originalLink,agent).statusCode());
        assertEquals(rootNumber,object(view(child).get("parent")).get("number"));
        assertEquals(1,objects(view(parent).get("children")).size());
        for (String linked:List.of(parent,child)) assertEquals(409,h.json("DELETE",TABLE+linked,map(),admin).statusCode());
        act(child,"link","number",spare.get("number"),409);
        act(spareId,"link","number",number,409);
        act(spareId,"link","number",rootNumber,409);
        act(parent,"unlink","number",spare.get("number"),409);
        assertEquals(404,h.get(REPORTS+"/"+parent,auth("OtherFamily")).statusCode());
        patch(parent,"2",200);assertEquals("2",state(child));
        patch(parent,"3",409);assertEquals("2",state(parent));
        act(parent,"hold","reason","invalid",400);
        act(parent,"hold","reason","caller",200);assertEquals("caller",hold(parent));assertEquals("2",state(child));
        act(parent,"hold","reason","vendor",200);assertEquals("3",state(child));assertEquals("vendor",hold(child));
        act(parent,"hold","reason","problem",200);assertEquals("problem",hold(child));
        act(parent,"hold","reason","change",200);assertEquals("change",hold(child));
        patch(parent,"2",200);assertEquals("",hold(child));assertEquals("2",state(child));
        act(parent,"link","number",spare.get("number"),200); // New at the time of resolution.
        patch(parent,"6",409);
        var access="/api/openservice/access/incident/"+child;
        String owner;try(var db=h.store.open()){owner=RecordAccess.owner(db,"admin");}
        result(h.json("PATCH",access,map("visibility","private","owner_id",owner),admin),200);
        assertFalse(html(h.get(family(parent),agent)).contains(number));
        assertEquals(404,h.json("POST",family(parent),input(parent,"resolve","message","VPN restored"),agent).statusCode());
        assertEquals("2",state(parent));assertEquals("1",state(spareId));
        result(h.json("PATCH",access,map("visibility","workspace","owner_id",""),admin),200);
        var close=input(parent,"resolve","message","VPN restored for all offices");
        result(h.json("POST",family(parent),close,agent),200);
        assertEquals(409,h.json("POST",family(parent),close,agent).statusCode());
        act(parent,"resolve","message","Repeated",409);
        for(String id:List.of(parent,child,spareId))assertEquals("6",state(id));
        assertEquals(1,objects(result(h.get(REPORTS+"/"+child,employee),200).get("replies")).size());
        String portal=REPORTS+"/"+parent;
        var decisions=map("operation","reopen","revision",revision(parent),"message","Still failing here");
        assertEquals(404,h.json("POST",portal,decisions,auth("OtherFamily")).statusCode());
        assertEquals(409,h.json("POST",portal,decisions,agent).statusCode());
        assertEquals(400,h.json("POST",portal,map("operation","reopen"),employee).statusCode());
        assertEquals(400,h.json("POST",portal,map("operation","bogus","revision",revision(parent),"message","x"),employee).statusCode());
        assertEquals(409,h.json("POST",portal,map("operation","reopen","revision",-1,"message","x"),employee).statusCode());
        var reopened=result(h.json("POST",portal,decisions,employee),200);
        assertEquals("In progress",reopened.get("status"));assertEquals("6",state(child));
        assertEquals(409,h.json("POST",portal,decisions,employee).statusCode());
        // Resolved children remain resolved during another hold. A staff reopen later affects both.
        act(parent,"hold","reason","vendor",200);assertEquals("6",state(child));
        act(parent,"resolve","message","Second fix",200);patch(spareId,"7",200);
        patch(parent,"2",200);assertEquals("2",state(child));assertEquals("7",state(spareId));
        act(parent,"resolve","message","Checked again",200);
        result(h.json("POST",portal,map("operation","accept","revision",revision(parent),"message","Confirmed"),employee),200);
        assertEquals("7",state(parent));assertEquals("6",state(child));assertEquals("7",state(spareId));
        act(parent,"unlink","number",number,200);assertNull(view(child).get("parent"));

        var p=h.add("incident");String other=p.get("sys_id").toString();
        candidate(other,"propose");
        act(other,"link","number",number,409);act(parent,"link","number",p.get("number"),409);
        act(other,"hold","reason","vendor",409);
        candidate(other,"reject");
        act(other,"link","number",number,200);
        patch(child,"2",200);candidate(child,"propose");patch(child,"6",200);patch(other,"2",200);assertEquals("6",state(child));
        assertFalse((Boolean)result(h.get(REPORTS+"/"+child,employee),200).get("can_decide"));
        candidate(child,"reject");
        candidate(other,"propose");patch(other,"3",200);assertEquals("6",state(child));

        var raceRoot=report("East campus outage");
        var raceChild=report("Library outage");
        String raceId=raceRoot.get("incident_id").toString();
        act(raceId,"link","number",raceChild.get("number"),200);
        patch(raceId,"2",200);
        var simultaneous=input(raceId,"resolve","message","Campus link restored");
        var start=new CountDownLatch(1);
        try (var workers=Executors.newVirtualThreadPerTaskExecutor()) {
            var attempts=new ArrayList<Future<Integer>>();
            for(String operator:List.of(admin,agent)) attempts.add(workers.submit(()->{
                start.await();
                return h.json("POST",family(raceId),simultaneous,operator).statusCode();
            }));
            start.countDown();
            assertEquals(Set.of(200,409),Set.of(attempts.get(0).get(),attempts.get(1).get()));
        }
        for(var receipt:List.of(raceRoot,raceChild)) {
            var page=result(h.get(REPORTS+"/"+receipt.get("incident_id"),employee),200);
            assertEquals("Resolved",page.get("status"));
            assertEquals(1,objects(page.get("replies")).size());
        }

        // A changed field or table policy must take effect on the next command.
        Map<String,Object> schema;try(var db=h.store.open()){schema=Service.schema(db,"incident");}
        var narrow=new LinkedHashMap<>(schema);narrow.put("record_roles",map("update",List.of("admin","agent")));
        try {
            ReferencePickerAcceptance.writeSchema(h,"incident",narrow);
            assertFalse((Boolean)result(h.get(REPORTS+"/"+child,employee),200).get("can_decide"));
            narrow.remove("record_roles");narrow.put("field_rules",map("comments",map("type","string","read_roles",List.of("admin"))));
            ReferencePickerAcceptance.writeSchema(h,"incident",narrow);
            assertFalse((Boolean)result(h.get(REPORTS+"/"+child,employee),200).get("can_decide"));
            var lone=h.add("incident");String single=lone.get("sys_id").toString();patch(single,"2",200);
            assertEquals(403,h.json("POST",family(single),input(single,"resolve","message","Denied"),agent).statusCode());
            assertEquals("2",state(single));
            narrow.put("field_rules",map("comments",map("type","string","write_roles",List.of("admin"))));
            ReferencePickerAcceptance.writeSchema(h,"incident",narrow);
            assertEquals(403,h.json("POST",family(single),input(single,"resolve","message","Denied"),agent).statusCode());
            assertEquals("2",state(single));
            narrow.put("field_rules",map("state",map("type","string","read_roles",List.of("admin"))));
            ReferencePickerAcceptance.writeSchema(h,"incident",narrow);
            assertFalse((Boolean)result(h.get(REPORTS+"/"+child,employee),200).get("can_decide"));
        } finally {ReferencePickerAcceptance.writeSchema(h,"incident",schema);}
    }
}
