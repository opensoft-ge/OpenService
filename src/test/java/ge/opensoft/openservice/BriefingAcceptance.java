package ge.opensoft.openservice;

import static ge.opensoft.openservice.Values.*;
import static ge.opensoft.openservice.MajorIncidentsAcceptance.*;
import static ge.opensoft.openservice.WorkflowSupport.*;
import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import java.util.concurrent.*;

final class BriefingAcceptance {
    private static final String COMMANDER="MajorCommander", RECIPIENT="MajorOther";
    static Map<String,Object> schedule(String title,String recipients,int delay,int repeat) {
        return map("title",title,"recipients",recipients,"due_minutes",delay,"repeat_minutes",repeat);
    }
    static Map<String,Object> plan(Map<String,Object> page,String title) {
        return objects(page.get("briefings")).stream().filter(row->title.equals(row.get("title"))).findFirst().orElseThrow();
    }
    static void tick(WorkflowSupport h,long now) throws Exception {
        try (var db=h.store.open()) {
            String admin=PlatformFoundationTest.bind(db);
            MajorBriefings.remind(db,now);
            assertEquals(admin,db.viewerId);
            assertEquals("admin",db.viewerRole);
            db.connection.commit();
        }
    }
    static int notices(WorkflowSupport h,String user,String message) throws Exception {
        return (int)SlaAlertsAcceptance.notices(h,user).stream().filter(n->n.get("message").equals(message)).count();
    }

    static void run(WorkflowSupport h) throws Exception {
        setup(h);
        for(String user:List.of("BriefObserver","BriefDisabled","BriefInactive")) h.account(user,"agent");
        String id=incident(h), other=incident(h);
        var inputs=schedule("Desk briefing",RECIPIENT+",BriefDisabled, BriefInactive",5,15);
        propose(h,id);
        fail(h,id,"schedule",inputs,"admin",400);
        accept(h,id);
        fail(h,id,"schedule",inputs,RECIPIENT,403);
        fail(h,id,"schedule",schedule("Invalid",RECIPIENT+","+RECIPIENT,0,0),COMMANDER,400);
        fail(h,id,"schedule",schedule("Invalid","MajorRequester",0,0),COMMANDER,400);
        fail(h,id,"schedule",schedule("Invalid",String.join(",",Collections.nCopies(21,RECIPIENT)),0,0),COMMANDER,400);
        fail(h,id,"schedule",schedule("Invalid",RECIPIENT,10081,0),COMMANDER,400);
        var result=send(h,id,"schedule",inputs,COMMANDER);
        var task=plan(result,"Desk briefing");
        assertEquals(false,task.get("due"));
        String bid=task.get("id").toString();
        var key=map("briefing_id",bid);
        long due=((Number)task.get("due_at")).longValue();
        String reminder="A scheduled stakeholder briefing is due.";
        tick(h,due-1);
        assertEquals(0,notices(h,COMMANDER,reminder));
        tick(h,due); tick(h,due);
        assertEquals(1,notices(h,COMMANDER,reminder));
        send(h,id,"assign",map("commander","BriefObserver","reason","Shift change"),"admin");
        tick(h,due);
        assertEquals(1,notices(h,"BriefObserver",reminder));
        fail(h,id,"send",map("briefing_id",bid,"message","Revoked command"),COMMANDER,403);
        assertTrue(objects(get(h,api(id),COMMANDER).get("briefings")).isEmpty());
        send(h,id,"assign",map("commander",COMMANDER,"reason","Return to duty"),"admin");
        send(h,id,"snooze",map("briefing_id",bid,"due_minutes",20),COMMANDER);
        tick(h,due);
        assertEquals(1,notices(h,COMMANDER,reminder));
        fail(h,id,"snooze",map("briefing_id",bid,"due_minutes",0),COMMANDER,400);
        propose(h,other); accept(h,other);
        fail(h,other,"cancel",key,COMMANDER,404);
        var dueNow=plan(send(h,other,"schedule",schedule("Immediate",RECIPIENT,0,0),COMMANDER),"Immediate");
        assertEquals(true,dueNow.get("due"));
        var cancelled=send(h,other,"cancel",map("briefing_id",dueNow.get("id")),COMMANDER);
        assertEquals(false,plan(cancelled,"Immediate").get("due"));
        try(var db=h.store.open()) {
            db.update("UPDATE os_user SET active=0 WHERE name='BriefInactive'");
            db.update("UPDATE os_user SET notifications=0 WHERE name='BriefDisabled'");
            db.connection.commit();
        }
        var sendBody=body(h,id,"send",map("briefing_id",bid,"message","Private briefing for the response desk"));
        var start=new CountDownLatch(1);
        Callable<Integer> submit=()->{start.await();return h.json("POST",api(id),sendBody,auth(COMMANDER)).statusCode();};
        try(var executor=Executors.newFixedThreadPool(2)){
            var first=executor.submit(submit);var second=executor.submit(submit);start.countDown();
            assertEquals(Set.of(200,409),Set.of(first.get(15,TimeUnit.SECONDS),second.get(15,TimeUnit.SECONDS)));
        }
        result=page(h,id);
        var edition=objects(result.get("briefing_history")).getFirst();
        assertEquals(List.of(map("recipient","BriefDisabled","outcome","disabled","email",""),map("recipient","BriefInactive","outcome","unavailable","email",""),map("recipient",RECIPIENT,"outcome","delivered","email","")),
                objects(edition.get("delivery")).stream().map(d->map("recipient",d.get("recipient"),"outcome",d.get("outcome"),"email",d.get("email"))).toList());
        assertEquals(1,objects(result.get("briefing_history")).size());
        assertEquals("active",plan(result,"Desk briefing").get("state"));
        assertEquals(((Number)edition.get("sent_at")).longValue()+900000L,((Number)plan(result,"Desk briefing").get("due_at")).longValue());
        assertFalse(objects(get(h,api(id),RECIPIENT).get("briefing_history")).getFirst().containsKey("delivery"));
        assertTrue(objects(get(h,api(id),"BriefObserver").get("briefing_history")).isEmpty());
        assertTrue(objects(get(h,api(id),"BriefDisabled").get("briefing_history")).isEmpty());
        String delivered="A stakeholder briefing is available.";
        assertEquals(1,notices(h,RECIPIENT,delivered));
        var notice=SlaAlertsAcceptance.notices(h,RECIPIENT).stream().filter(n->delivered.equals(n.get("message"))).findFirst().orElseThrow();
        String context=SlaAlertsAcceptance.context(notice.get("notice_id").toString());
        assertEquals("/record/incident/"+id+"/major#briefings",TransferAcceptance.result(h.get(context,auth(RECIPIENT)),200).get("url"));
        assertEquals(404,h.get(context,auth("BriefObserver")).statusCode());
        send(h,id,"cancel",key,COMMANDER);
        fail(h,id,"cancel",key,COMMANDER,404);
        var once=plan(send(h,id,"schedule",schedule("Once",RECIPIENT,0,0),COMMANDER),"Once");
        assertEquals(true,once.get("due"));
        String admin;
        try(var db=h.store.open()){admin=RecordAccess.owner(db,"admin");}
        ProblemInvestigationsAcceptance.access(h,"incident",id,"private",admin);
        assertEquals(404,h.get(context,auth(RECIPIENT)).statusCode());
        var last=send(h,id,"send",map("briefing_id",once.get("id"),"message","Restricted update"),"admin");
        assertEquals("completed",plan(last,"Once").get("state"));
        assertEquals(false,plan(last,"Once").get("due"));
        assertEquals("unavailable",objects(objects(last.get("briefing_history")).getFirst().get("delivery")).getFirst().get("outcome"));
        ProblemInvestigationsAcceptance.access(h,"incident",id,"workspace","");
        assertEquals(1,objects(get(h,api(id),RECIPIENT).get("briefing_history")).size());
        send(h,id,"schedule",schedule("Ongoing",RECIPIENT,0,60),COMMANDER);
        var restored=send(h,id,"restore",map("outcome","Checkout recovered"),COMMANDER);
        assertEquals("stopped",plan(restored,"Ongoing").get("state"));
        assertEquals(false,plan(restored,"Ongoing").get("due"));
        send(h,id,"reopen",reason(),COMMANDER);
        tick(h,Long.MAX_VALUE);
        assertEquals("stopped",plan(page(h,id),"Ongoing").get("state"));
        assertEquals(1,notices(h,COMMANDER,reminder));
        try(var db=h.store.open()){
            for(int i=0;i<97;i++) db.update("INSERT INTO os_briefing(id,incident_id,title,due_at,repeat_minutes,state) VALUES(?,?,?,0,0,'completed')",Values.id(),id,"Past "+i);
            db.connection.commit();
        }
        fail(h,id,"schedule",inputs,COMMANDER,400);
    }
}
