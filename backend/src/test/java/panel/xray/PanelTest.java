package panel.xray;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="PANEL_TEST_POSTGRES",matches="1")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
    "spring.datasource.url=jdbc:postgresql://127.0.0.1:55948/xray_panel_test",
    "spring.datasource.username=paneltest","spring.datasource.password=test-only"})
@AutoConfigureMockMvc
class PanelTest {
    // Never clean existing public tables, even in a developer's test database.
    static final String url="jdbc:postgresql://127.0.0.1:55948/xray_panel_test";
    static final String schema="run_"+UUID.randomUUID().toString().replace("-","");
    @org.springframework.test.context.DynamicPropertySource
    static void isolated(org.springframework.test.context.DynamicPropertyRegistry props) throws Exception {
        try(var c=java.sql.DriverManager.getConnection(url,"paneltest","test-only");var st=c.createStatement()){
            st.execute("create schema "+schema);
        }
        props.add("spring.datasource.url",()->url+"?currentSchema="+schema);
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate db;
    @Autowired BoardState state;
    @Autowired PanelService panel;
    @Autowired GapService gaps;
    private String session;

    @BeforeEach void fixture() throws Exception {
        assertEquals("xray_panel_test",db.queryForObject("select current_database()",String.class));
        assertEquals(schema,db.queryForObject("select current_schema()",String.class));
        db.update("delete from panel_execution");
        db.update("delete from panel_overview_jobs");
        db.update("delete from panel_overview_projects");
        db.update("delete from panel_job_activity");
        db.update("delete from panel_progress");
        db.update("update panel_projects set gap_weights=default");
        db.update("delete from panel_governance where scope<>0");
        db.update("update panel_governance set rules='{}', revision=0");
        db.update("delete from panel_requests");
        db.update("delete from panel_events");
        db.update("delete from panel_history");
        db.update("delete from jobs");
        db.update("delete from panel_ideas");
        db.update("update panel_state set active_project=1");
        db.update("delete from panel_project_folders");
        db.update("delete from panel_projects where id<>1");
        db.update("update panel_projects set ai_actions='[]',auto_mode=false,deleted_at=null,name='Default Project'");
        var resp=mvc.perform(post("/mcp").contentType("application/json").content("""
           {"id":1,"method":"initialize","params":{"clientInfo":{"name":"Codex-test"}}}
           """)).andReturn().getResponse();
        session=resp.getHeader("Mcp-Session-Id");
        assertNotNull(session);
    }

    JsonNode call(String tool,Object args) throws Exception {
        var scoped=(com.fasterxml.jackson.databind.node.ObjectNode)mapper.valueToTree(args);
        if(!scoped.has("projectId") && !List.of("list_projects","get_request").contains(tool))
            scoped.put("projectId",state.active());
        return rawCall(tool,scoped,false);
    }
    JsonNode rawCall(String tool,Object args,boolean error) throws Exception {
        var response=mvc.perform(post("/mcp").header("Mcp-Session-Id",session).contentType("application/json")
            .content(mapper.writeValueAsBytes(Map.of("method","tools/call","id",1,"params",Map.of("name",tool,"arguments",args)))))
            .andReturn().getResponse();
        var result=mapper.readTree(response.getContentAsByteArray()).path("result");
        var body=result.at("/content/0/text").asText();
        assertEquals(error,result.path("isError").asBoolean(),body);
        if(error)return mapper.getNodeFactory().textNode(body);
        return mapper.readTree(body);
    }

    @Test void compactJobsPageByIdWithoutChangingFullPlansOrBoard()throws Exception{
        long first=create(),second=activeFixture(),third=create();
        var original=call("list_jobs",Map.of());
        var board=mapper.valueToTree(panel.board(null));
        var shortList=call("list_jobs",Map.of("compact",true));
        assertEquals(3,shortList.size());
        for(int i=0;i<3;i++){
            var row=shortList.get(i);
            assertEquals(6,row.size(),row.toString());
            for(String key:List.of("id","title","status","updatedAt"))assertEquals(original.get(i).get(key),row.get(key));
            assertTrue(row.at("/progress/estimate").isNull());
            assertTrue(row.at("/progress/percent").isNull());
            assertEquals(0,row.path("openBlockers").asInt(-1));
        }
        assertEquals("inprogress",shortList.at("/1/status").asText());
        assertEquals(original,call("list_jobs",Map.of("compact",false)));
        assertEquals(original.at("/1/plan"),activity(second).get("plan"));
        assertEquals(board,mapper.valueToTree(panel.board(null)));
        var page=call("list_jobs",Map.of("compact",true,"limit",2));
        assertEquals(2,page.size());
        assertEquals(third,page.at("/0/id").asLong());
        assertEquals(second,page.at("/1/id").asLong());
        create(); // A newer card does not move the second page.
        var next=call("list_jobs",Map.of("compact",true,"limit",2,"before",second));
        assertEquals(1,next.size());
        assertEquals(first,next.at("/0/id").asLong());
        assertTrue(call("list_jobs",Map.of("compact",true,"before",first)).isEmpty());
        assertEquals(second,call("list_jobs",Map.of("compact",true,"status","inprogress","limit",1)).at("/0/id").asLong());
        assertEquals(original.get(1),call("list_jobs",Map.of("limit",1,"before",third)).get(0));
        for(var bad:List.of(Map.of("compact","yes"),Map.of("limit",0),Map.of("limit",501),Map.of("limit",1.1),Map.of("before",-1),Map.of("before","2"))){
            var args=mapper.createObjectNode().put("projectId",1);
            args.setAll((ObjectNode)mapper.valueToTree(bad));
            rawCall("list_jobs",args,true);
        }
        panel.switchTo(1L,null,"Other");
        assertTrue(call("list_jobs",Map.of("compact",true)).isEmpty());
        assertEquals(4,call("list_jobs",Map.of("projectId",1,"compact",true)).size());
    }

    @Test void compactJobsShowAdjustedProgressAndAllOpenBlockers()throws Exception{
        long job=create();
        apply("set_job_progress",Map.of("id",job,"percent",95,"counted","19 of 20","reason","fixture"));
        openGap(job);
        apply("add_blocker",Map.of("id",job,"text","Covered but still open"));
        String blocker=call("list_jobs",Map.of()).at("/0/notes/0/id").asText();
        apply("add_workaround",Map.of("id",job,"blockerId",blocker,"text","Checked alternate file","outcome","successful"));
        apply("add_blocker",Map.of("id",job,"text","Uncovered"));
        var row=call("list_jobs",Map.of("compact",true)).get(0);
        assertEquals(2,row.path("openBlockers").asInt());
        assertEquals(95,row.at("/progress/percent").asInt());
        assertEquals(85,row.at("/progress/estimate").asInt());
        assertEquals(2,row.path("progress").size());
        apply("resolve_blocker",Map.of("id",job,"blockerId",blocker,"resolution","Checked"));
        assertEquals(1,call("list_jobs",Map.of("compact",true)).at("/0/openBlockers").asInt());
        try{
            gaps.enabled=false;
            assertTrue(call("list_jobs",Map.of("compact",true)).at("/0/progress").isNull());
        }finally{gaps.enabled=true;}
    }

    @Test void compactJobsKeepLargePlansOutOfMcpText()throws Exception{
        db.update("insert into jobs(title,plan,status,created_at,updated_at) select 'Card '||n,repeat('long plan ',400),'planned',now(),now() from generate_series(1,70) n");
        var response=mvc.perform(post("/mcp").contentType("application/json").content("""
            {"id":1,"method":"tools/call","params":{"name":"list_jobs","arguments":{"projectId":1,"compact":true}}}
            """)).andReturn().getResponse();
        String text=mapper.readTree(response.getContentAsByteArray()).at("/result/content/0/text").asText();
        assertTrue(text.length()<20_000,"MCP text length: "+text.length());
        var rows=mapper.readTree(text);
        assertEquals(70,rows.size());
        assertFalse(text.contains("long plan"));
        assertEquals("long plan ".repeat(400),activity(rows.at("/0/id").asLong()).path("plan").asText());
    }

    @Test void taskIdeasStayWithTheirCard() throws Exception {
        long job=activeFixture();
        apply("set_job_progress",Map.of("id",job,"percent",40,"counted","2 of 5","reason","fixture"));
        var before=call("list_jobs",Map.of("compact",true)).get(0);
        for(String text:List.of("First idea","Second idea"))
            apply("add_job_note",Map.of("id",job,"kind","task_idea","text",text));
        var after=call("list_jobs",Map.of("compact",true)).get(0);
        assertEquals(before.path("progress"),after.path("progress"));
        assertEquals("inprogress",after.path("status").asText());
        assertEquals("Original scope",activity(job).path("plan").asText());
        apply("update_job_status",Map.of("id",job,"status","paused"));
        long second=panel.switchTo(1L,null,"Second"),peer=create();
        apply("add_job_note",Map.of("id",peer,"kind","task_idea","text","Separate"));
        rawCall("add_job_note",Map.of("projectId",second,"id",job,"kind","task_idea","text","Wrong"),true);
        var first=call("list_jobs",Map.of("projectId",1)).at("/0/notes");
        assertEquals(2,first.size());
        assertEquals("task_idea",first.at("/0/kind").asText());
        assertEquals("First idea",first.at("/0/text").asText());
        assertEquals("Second idea",first.at("/1/text").asText());
        var other=call("list_jobs",Map.of("projectId",second)).at("/0/notes");
        assertEquals(1,other.size());
        assertEquals("Separate",other.at("/0/text").asText());
        for(long project:List.of(1L,second))assertTrue(call("list_ideas",Map.of("projectId",project)).isEmpty());
    }

    @Test void backgroundProjectsUseOwnPermissionsAndReports() throws Exception {
        assertTrue(rawCall("list_jobs",Map.of(),true).asText().contains("projectId"));
        assertTrue(rawCall("create_job",Map.of("title","Oops","plan","Test"),true).asText().contains("projectId"));
        panel.permissions(1,panel.permissionRevision(1),List.of("add_job_note"),true);
        panel.switchTo(1L,null,"Second");
        long other=state.active();
        long cursor=(Long)panel.board(null).get("alertCursor");
        long job=call("create_job",Map.of("projectId",1,"title","Background","plan","Test","status","inprogress")).get("jobId").asLong();
        assertTrue(allowed(1,job));
        assertFalse(allowed(other,job));
        var note=Map.of("projectId",1,"id",job,"kind","discovery","text","Scoped");
        assertEquals("approved",call("add_job_note",note).path("status").asText());
        rawCall("add_job_note",Map.of("projectId",other,"id",job,"kind","discovery","text","Wrong"),true);
        assertTrue(call("list_jobs",Map.of("projectId",other)).isEmpty());
        assertEquals("Scoped",call("list_jobs",Map.of("projectId",1)).at("/0/notes/0/text").asText());
        assertEquals(other,state.active());
        var alerts=panel.alerts(cursor);
        assertEquals(List.of("create_job","add_job_note"),alerts.stream().map(r->r.get("operation")).toList());
        assertTrue(alerts.stream().allMatch(r->Long.valueOf(1).equals(r.get("projectId")) && "Default Project".equals(r.get("projectName"))));
        assertEquals("discovery",alerts.get(1).get("detail"));
        assertFalse(mapper.writeValueAsString(alerts).contains("Scoped"));
        panel.switchTo(other,1L,null);
        assertTrue(panel.alerts((Long)alerts.getLast().get("id")).isEmpty());
        panel.addIdea(1L,"One idea");
        panel.addIdea(1L,"One idea");
        assertEquals(1,panel.alerts((Long)alerts.getLast().get("id")).size());
    }
    long propose(String op,Object args)throws Exception {
        var res=call(op,args);
        assertEquals("pending",res.path("status").asText());
        return res.get("requestId").asLong();
    }
    int browser(String path)throws Exception {
        return mvc.perform(post("/api/"+path).header("Origin","http://localhost:5173")
            .header("X-Panel-Action","panel")).andReturn().getResponse().getStatus();
    }
    int owner(String path,Object body)throws Exception {
        return mvc.perform(post("/api/"+path).header("Origin","http://localhost:5173")
            .header("X-Panel-Action","panel").contentType("application/json").content(mapper.writeValueAsBytes(body)))
            .andReturn().getResponse().getStatus();
    }
    com.fasterxml.jackson.databind.node.ObjectNode projectAction(String action,long target,String name) {
        return mapper.createObjectNode().put("projectId",state.active()).put("revision",state.revision())
            .put("targetProjectId",target).put("action",action).put("confirmName",name);
    }
    long apply(String op,Object args)throws Exception {
        long id=propose(op,args);
        assertEquals(200,browser("requests/"+id+"/approve"));
        var r=call("get_request",Map.of("id",id));
        assertEquals("approved",r.get("state").asText());
        return r.path("jobId").asLong();
    }
    long create()throws Exception{return apply("create_job",Map.of("title","Fixture","plan","Review fixture"));}

    private JsonNode activity(long job)throws Exception{return call("get_job_activity",Map.of("id",job));}
    private long activeFixture()throws Exception{
        return apply("create_job",Map.of("title","Work","plan","Original scope","status","inprogress"));
    }
    private JsonNode overview()throws Exception{
        var response=mvc.perform(get("/api/overview")).andReturn().getResponse();
        assertEquals(200,response.getStatus());
        var view=mapper.readTree(response.getContentAsByteArray());
        assertEquals(state.revision(),view.path("revision").asLong(-1));
        return view;
    }
    private Map<Long,JsonNode> overviewCards()throws Exception{
        var result=new HashMap<Long,JsonNode>();
        for(var row:overview().path("jobs")){
            assertNull(result.put(row.path("id").asLong(),row),"duplicate card");
            assertTrue(row.path("plan").isTextual() && row.path("notes").isArray());
            assertTrue(row.path("activity").has("planRevision"));
        }
        return result;
    }
    private ObjectNode overviewAction(long viewer,String action){
        return mapper.createObjectNode().put("projectId",viewer).put("revision",state.revision()).put("action",action);
    }
    private void selectOverview(long project,boolean selected)throws Exception{
        assertEquals(200,owner("overview",overviewAction(1,"project").put("targetProjectId",project).put("selected",selected)));
    }
    private long detailedOverviewJob()throws Exception{
        long job=activeFixture();
        apply("set_job_progress",Map.of("id",job,"percent",80,"reason","Checked four rows","counted","4 of 5 rows"));
        long gap=openGap(job);
        panel.gapAction(mapper.valueToTree(Map.of("projectId",state.active(),"revision",state.revision(),"id",job,"action","decide_gap",
            "gapId",gap,"decision","resolved","reason","Found the rows","evidence","archive.csv")));
        apply("add_gap",Map.of("id",job,"reason","other","text","Later review","importance","low","evidence","Demo","measured","1 row"));
        apply("add_blocker",Map.of("id",job,"text","Source unavailable"));
        String blocker=activity(job).at("/blockers/0/id").asText();
        apply("add_workaround",Map.of("id",job,"blockerId",blocker,"text","Read cached rows","outcome","partial"));
        apply("add_job_note",Map.of("id",job,"kind","discovery","text","Source project evidence"));
        panel.permissions(state.active(),panel.permissionRevision(state.active()),List.of(),true);
        panel.ownerAction(state.active(),job,state.revision(),"edit_job",mapper.createObjectNode()
            .put("plan","Detailed source plan\n"+"LongWord".repeat(80)+"\nEnd of plan")
            .set("planRevision",activity(job).get("planRevision")));
        return job;
    }
    private void assertSameCard(long project,long id)throws Exception{
        var response=mvc.perform(get("/api/board?projectId="+project)).andReturn().getResponse();
        assertEquals(200,response.getStatus());
        var board=mapper.readTree(response.getContentAsByteArray());
        var card=overviewCards().get(id);
        assertNotNull(card);
        var expected=board.path(card.path("archived").asBoolean()?"archived":"jobs").get(0);
        assertEquals(id,expected.path("id").asLong());
        expected.fields().forEachRemaining(field->assertEquals(field.getValue(),card.get(field.getKey()),field.getKey()));
        assertEquals(board.at("/activity/"+id),card.path("activity"));
        assertEquals(board.path("autoMode"),card.path("autoMode"));
        if(!board.has("progress"))assertFalse(card.has("progress"));
        else assertEquals(board.path("progress").path(String.valueOf(id)).isMissingNode()?mapper.createObjectNode():board.at("/progress/"+id),card.path("progress"));
    }
    @Test void overviewMatchesEveryBoardFieldIncludingClosedGapsAndProjectPermissions()throws Exception{
        long first=activeFixture();
        long second=panel.switchTo(1L,null,"Source"),job=detailedOverviewJob();
        long third=panel.switchTo(second,null,"Other"),outside=activeFixture();
        selectOverview(1,true);
        selectOverview(second,true);
        assertSameCard(1,first);
        assertSameCard(second,job);
        var cards=overviewCards();
        assertFalse(cards.get(first).path("autoMode").asBoolean());
        assertTrue(cards.get(job).path("autoMode").asBoolean());
        assertEquals(2,cards.get(job).at("/progress/gaps").size());
        assertEquals(1,cards.get(job).at("/progress/open").asInt());
        assertFalse(cards.containsKey(outside));
        assertEquals(200,owner("overview",overviewAction(second,"send").put("id",job)));
        panel.ownerAction(second,job,state.revision(),"archive_job",mapper.createObjectNode());
        assertSameCard(second,job);
        try{gaps.enabled=false;assertSameCard(second,job);}finally{gaps.enabled=true;}
        assertEquals(third,state.active());
    }
    @Test void overviewProjectsTrackOriginalJobsAndOnlyExplicitDoneChangesHistory()throws Exception{
        long a=activeFixture(),later=create();
        long second=panel.switchTo(1L,null,"Second");
        long b=activeFixture();
        long third=panel.switchTo(second,null,"Outside");
        long outside=activeFixture(),manual=create();
        var previous=mapper.valueToTree(List.of(panel.history(null,1L),panel.history(null,second),panel.history(null,third)));
        var original=call("list_jobs",Map.of("projectId",third));
        assertTrue(overviewCards().isEmpty());
        selectOverview(1,true);
        selectOverview(second,true);
        assertEquals(Set.of(a,b),overviewCards().keySet());
        assertEquals("Second",overviewCards().get(b).path("projectName").asText());
        assertEquals(second,overviewCards().get(b).path("projectId").asLong());
        assertEquals("inprogress",overviewCards().get(b).path("status").asText());
        for(int i=0;i<2;i++)assertEquals(200,owner("overview",overviewAction(third,"send").put("id",manual)));
        assertEquals(Set.of(a,b,manual),overviewCards().keySet());
        assertEquals("planned",overviewCards().get(manual).path("status").asText());
        assertEquals(200,owner("overview",overviewAction(1,"remove").put("sourceProjectId",third).put("id",manual)));
        assertEquals(Set.of(a,b),overviewCards().keySet());
        assertEquals(200,owner("overview",overviewAction(third,"send").put("id",manual)));
        assertFalse(overviewCards().containsKey(outside));
        assertEquals(original,call("list_jobs",Map.of("projectId",third)));
        assertEquals(previous,mapper.valueToTree(List.of(panel.history(null,1L),panel.history(null,second),panel.history(null,third))));
        assertEquals(third,state.active());
        assertTrue(allowed(second,b));
        assertFalse(allowed(third,manual));
        panel.ownerAction(1,later,state.revision(),"update_job_status",mapper.createObjectNode().put("status","inprogress"));
        assertEquals(Set.of(a,b,manual,later),overviewCards().keySet());
        assertEquals(200,owner("jobs/"+b+"/action",Map.of("projectId",second,"revision",state.revision(),"action","update_job_status","status","done")));
        assertEquals("done",overviewCards().get(b).path("status").asText());
        assertFalse(allowed(second,b));
        assertEquals(b,((Number)panel.history(null,second).getFirst().get("jobId")).longValue());
        assertEquals(2,panel.history(null,second).size());
        assertEquals(2,panel.history(null,third).size());
        assertEquals(200,owner("overview",overviewAction(1,"remove").put("sourceProjectId",second).put("id",b)));
        selectOverview(second,false);
        selectOverview(second,true);
        assertFalse(overviewCards().containsKey(b));
        assertEquals(200,owner("overview",overviewAction(second,"send").put("id",b)));
        assertEquals(Set.of(a,b,manual,later),overviewCards().keySet());
    }
    @Test void overviewRejectsStaleAndMismatchedChangesAndKeepsCompletionChecks()throws Exception{
        long job=activeFixture();
        apply("add_blocker",Map.of("id",job,"text","Needs review"));
        long second=panel.switchTo(1L,null,"Observer");
        var stale=overviewAction(1,"send").put("id",job);
        selectOverview(1,true);
        assertEquals(409,owner("overview",stale));
        assertEquals(409,owner("overview",overviewAction(second,"send").put("id",job)));
        assertEquals(409,owner("overview",overviewAction(1,"remove").put("sourceProjectId",second).put("id",job)));
        assertEquals(400,owner("overview",overviewAction(1,"project").put("targetProjectId",1).put("selected","false")));
        assertEquals(400,owner("overview",overviewAction(1,"done").put("id",job)));
        assertEquals(400,mvc.perform(post("/api/overview").contentType("application/json").content("{}")).andReturn().getResponse().getStatus());
        assertEquals(1,overviewCards().get(job).path("uncoveredBlockerIds").size());
        assertEquals(400,owner("jobs/"+job+"/action",Map.of("projectId",1,"revision",state.revision(),"action","update_job_status","status","done")));
        assertEquals("inprogress",overviewCards().get(job).path("status").asText());
        assertEquals(200,owner("overview",overviewAction(1,"send").put("id",job)));
        assertEquals(200,owner("jobs/"+job+"/action",Map.of("projectId",1,"revision",state.revision(),"action","archive_job")));
        assertTrue(overviewCards().get(job).path("archived").asBoolean());
        assertEquals(400,owner("jobs/"+job+"/action",Map.of("projectId",1,"revision",state.revision(),"action","update_job_status","status","done")));
        assertEquals(200,owner("jobs/"+job+"/action",Map.of("projectId",1,"revision",state.revision(),"action","purge_job","confirmTitle","Work")));
        assertTrue(overviewCards().isEmpty());
    }
    private ObjectNode report(long job)throws Exception{
        return mapper.createObjectNode().put("projectId",state.active()).put("id",job).put("kind","step")
            .put("revision",activity(job).path("revision").asLong()).put("eventId",UUID.randomUUID().toString())
            .put("step","Reviewing rows").put("next","Check totals");
    }
    private void allowReports(){panel.permissions(1,panel.permissionRevision(1),List.of(JobActivity.REPORT));}
    private String connect()throws Exception{
        return mvc.perform(post("/mcp").contentType("application/json").content("""
            {"id":1,"method":"initialize","params":{"clientInfo":{"name":"Different connection"}}}
            """)).andReturn().getResponse().getHeader("Mcp-Session-Id");
    }
    private void expectEvent(long id,String kind)throws Exception{
        var view=activity(id);
        assertEquals(kind,view.at("/current/kind").asText(),view.toString());
        assertEquals(view.path("revision"),view.at("/events/0/revision"));
        assertEquals(view.at("/current/step"),view.at("/events/0/step"));
        assertTrue(view.at("/current/updatedAt").isTextual());
        assertTrue(view.at("/current/next").isTextual());
        var response=mvc.perform(get("/api/board")).andReturn().getResponse();
        assertEquals(200,response.getStatus());
        assertEquals(view.get("current"),mapper.readTree(response.getContentAsByteArray()).at("/activity/"+id));
    }

    private void assertReportsWithoutReview(long job)throws Exception{
        var board=panel.board(null);
        long cursor=(Long)board.get("alertCursor");
        var check=Map.of("jobId",job,"action","command");
        assertTrue(allowed(1,job));
        assertFalse(call("check_execution",check).at("/activity/automatic").asBoolean());
        int events=activity(job).path("events").size();
        for(String kind:List.of("step","milestone","failure")){
            var update=report(job).put("kind",kind);
            if(kind.equals("milestone"))update.put("completed","Checked totals").put("evidence","12 rows");
            var receipt=call(JobActivity.REPORT,update);
            assertEquals("approved",receipt.path("status").asText(),kind);
            assertEquals(receipt.path("activityRevision"),activity(job).get("revision"));
            assertEquals(receipt,call(JobActivity.REPORT,update));
            assertEquals(++events,activity(job).path("events").size());
            expectEvent(job,kind);
            assertTrue(panel.alerts(cursor).isEmpty());
            var after=panel.board(null);
            for(String key:List.of("pending","aiActions","autoMode","permissionRevision","approvedJobs","alertCursor"))
                assertEquals(board.get(key),after.get(key),key);
        }
        for(String kind:List.of("tool","toolFailure")){
            var tool=report(job).put("kind",kind).put("action","command");
            tool.remove(List.of("step","next"));
            assertTrue(rawCall(JobActivity.REPORT,tool,true).asText().contains("disabled"));
        }
        assertEquals(events,activity(job).path("events").size());
        assertTrue(panel.alerts(cursor).isEmpty());
        assertTrue(allowed(1,job));
    }

    @Test void activityManualStartCoversReportsOnly()throws Exception{
        long job=activeFixture();
        assertReportsWithoutReview(job);
        long note=propose("add_job_note",Map.of("id",job,"kind","discovery","text","Separate change"));
        propose("set_job_progress",Map.of("id",job,"percent",25,"reason","Estimated","counted","1/4"));
        assertEquals("pending",call("get_request",Map.of("id",note)).path("state").asText());
        assertEquals(2,((List<?>)panel.board(null).get("pending")).size());
    }

    @Test void activityAutoStartCoversReportsOnly()throws Exception{
        long planned=create();
        panel.permissions(1,panel.permissionRevision(1),List.of("create_job","edit_job","update_job_status","set_job_progress"),true);
        var start=call("create_job",Map.of("title","Auto","plan","Original scope","status","inprogress"));
        assertEquals("approved",start.path("status").asText());
        long job=start.path("jobId").asLong();
        var keep=activity(planned);
        assertReportsWithoutReview(job);
        assertEquals(keep,activity(planned));
        assertEquals("approved",call("update_job_status",Map.of("id",planned,"status","inprogress")).path("status").asText());
        assertReportsWithoutReview(planned);
        propose("delete_job",Map.of("id",job));
        assertTrue(allowed(1,job));
    }

    // Simulate a report already awaiting review when an older installation is upgraded.
    private long legacyPendingReport(ObjectNode report){
        var args=report.deepCopy().put("currentTitle","Work");
        args.remove("projectId");
        return db.queryForObject("""
            insert into panel_requests(actor,operation,args,base,job_id,project_id,activity_key)
            values ('MCP · 12345678',?,?,?,?,?,?::uuid) returning id
            """,Long.class,JobActivity.REPORT,args.toString(),latest(),args.get("id").asLong(),
            report.get("projectId").asLong(),args.get("eventId").asText());
    }

    @Test void activityPlanConflictsPreserveOwnerChangesAndUndo()throws Exception{
        long job=activeFixture();
        var original=activity(job);
        assertEquals("original",original.at("/plans/0/kind").asText());
        var before=original.get("planRevision");
        var pending=propose("edit_job",Map.of("id",job,"plan","Earlier proposal","planRevision",before));
        var pendingStep=legacyPendingReport(report(job));
        var staleDone=propose("update_job_status",Map.of("id",job,"status","done","gaps",List.of(),"verify","Original tests","discoveries","None"));
        var correction=Map.of("projectId",1,"action","edit_job","planRevision",before,"revision",state.revision(),"plan","Narrowed by owner");
        assertEquals(200,owner("jobs/"+job+"/action",correction));
        assertEquals(409,owner("jobs/"+job+"/action",correction));
        assertFalse(allowed(1,job));
        assertEquals(409,browser("requests/"+pending+"/approve"));
        assertEquals(409,browser("requests/"+pendingStep+"/approve"));
        assertEquals(409,browser("requests/"+staleDone+"/approve"));
        expectEvent(job,"plan");
        var edited=activity(job);
        assertEquals("inprogress",edited.get("status").asText());
        assertEquals("Narrowed by owner",edited.path("plan").asText());
        assertEquals("Owner",edited.at("/plans/1/source").asText());
        assertEquals("Original scope",edited.at("/plans/0/plan").asText());
        panel.permissions(1,panel.permissionRevision(1),List.of("edit_job"));
        rawCall("edit_job",Map.of("projectId",1,"id",job,"plan","Lost update","planRevision",before),true);
        assertEquals("pending",call("edit_job",Map.of("id",job,"plan","Legacy client")).path("status").asText());
        assertEquals(edited,activity(job));
        undo();
        var restored=activity(job);
        assertEquals("Original scope",restored.get("plan").asText());
        assertEquals(3,restored.get("plans").size());
        assertEquals("undo",restored.at("/plans/2/kind").asText());
        assertFalse(allowed(1,job));
        assertEquals(409,browser("requests/"+pending+"/approve"));
        assertEquals("approved",call("edit_job",Map.of("id",job,"plan","Corrected","planRevision",restored.get("planRevision"))).get("status").asText());
        assertEquals("Corrected",activity(job).get("plan").asText());
        assertFalse(allowed(1,job));
    }

    @Test void autoPlanEditsKeepTheSameGrantForMcpAndOwner()throws Exception{
        long job=activeFixture();
        panel.permissions(1,panel.permissionRevision(1),allBoardActions(),true);
        var initial=activity(job).get("planRevision");
        String grant="select xmin::text from panel_execution where project_id=1 and job_id=?";
        String original=db.queryForObject(grant,String.class,job);
        var edit=Map.of("projectId",1,"id",job,"planRevision",initial,"plan","New steps","title","Revised");
        assertEquals("approved",call("edit_job",edit).path("status").asText());
        assertTrue(allowed(1,job));
        var latest=activity(job);
        assertEquals("New steps",latest.get("plan").asText());
        assertTrue(latest.at("/current/authorized").asBoolean());
        assertNotEquals(initial,latest.get("planRevision"));
        rawCall("edit_job",edit,true);
        assertTrue(allowed(1,job));
        assertEquals(200,owner("jobs/"+job+"/action",Map.of("projectId",1,"action","edit_job",
            "revision",state.revision(),"planRevision",latest.get("planRevision"),"plan","Owner correction")));
        assertTrue(allowed(1,job));
        assertEquals(original,db.queryForObject(grant,String.class,job));
        assertEquals("Owner correction",activity(job).get("plan").asText());
        assertEquals(3,activity(job).get("plans").size());
        assertTrue(mapper.valueToTree(panel.board(null)).path("pending").isEmpty());
        undo();
        assertEquals("New steps",activity(job).get("plan").asText());
        assertTrue(allowed(1,job));
        assertEquals(original,db.queryForObject(grant,String.class,job));
        assertEquals("approved",call(JobActivity.REPORT,report(job)).path("status").asText());
    }

    @Test void autoPlanEditsUseTheRequestProjectAtDecisionTime()throws Exception{
        long job=activeFixture();
        long edit=propose("edit_job",Map.of("id",job,"plan","Reviewed update","planRevision",activity(job).get("planRevision")));
        long other=panel.switchTo(1L,null,"Other board");
        panel.permissions(1,panel.permissionRevision(1),List.of(),true);
        var preview=mapper.valueToTree(panel.board(null,other)).at("/pending/0");
        assertEquals(edit,preview.path("id").asLong());
        assertTrue(preview.path("keepsExecution").asBoolean());
        assertEquals(409,browser("requests/"+edit+"/approve?projectId="+other));
        assertEquals(200,browser("requests/"+edit+"/approve?projectId=1"));
        assertTrue(allowed(1,job));
        assertFalse(allowed(other,job));
        long legacy=propose("edit_job",Map.of("projectId",1,"id",job,"plan","Legacy update"));
        panel.permissions(other,panel.permissionRevision(other),List.of(),true);
        panel.permissions(1,panel.permissionRevision(1),List.of("edit_job"),false);
        assertFalse(mapper.valueToTree(panel.board(null,other)).at("/pending/0/keepsExecution").asBoolean(true));
        assertEquals(200,browser("requests/"+legacy+"/approve?projectId=1"));
        assertFalse(allowed(1,job));
    }

    private long autoStartedJob()throws Exception{
        var start=call("create_job",Map.of("title","Work","plan","Original scope","status","inprogress"));
        assertEquals("approved",start.path("status").asText());
        return start.get("jobId").asLong();
    }

    @Test void autoPlanEditsNeverStartOrRestartWork()throws Exception{
        panel.permissions(1,panel.permissionRevision(1),List.of("edit_job"),true);
        for(String status:List.of("planned","paused","backlog","done","blocked","revoked","archived")){
            long job=autoStartedJob();
            if(status.equals("revoked")){
                assertEquals(200,owner("governance",Map.of("projectId",1,"revokeJob",job,"version",state.revision())));
            }else if(status.equals("archived")){
                panel.ownerAction(1,job,state.revision(),"archive_job",mapper.createObjectNode());
                rawCall("edit_job",Map.of("projectId",1,"id",job,"plan","Ignore archive"),true);
                assertFalse(allowed(1,job));
                continue;
            }else{
                if(status.equals("blocked"))apply("add_blocker",Map.of("id",job,"text","Waiting"));
                panel.ownerAction(1,job,state.revision(),"update_job_status",mapper.createObjectNode().put("status",status));
            }
            assertFalse(allowed(1,job),status);
            var before=activity(job);
            assertEquals(status.equals("revoked")?"inprogress":status,before.path("status").asText());
            assertEquals("approved",call("edit_job",Map.of("id",job,"plan","Changed while "+status,
                "planRevision",before.get("planRevision"))).path("status").asText());
            assertEquals(before.get("status"),activity(job).get("status"));
            assertFalse(allowed(1,job),status);
        }
    }

    @Test void autoPlanEditsRespectRevocationPendingReviewAndTitleOnlyEdits()throws Exception{
        long job=activeFixture();
        panel.permissions(1,panel.permissionRevision(1),List.of("edit_job"),true);
        long legacy=propose("edit_job",Map.of("id",job,"plan","Needs review"));
        assertEquals(200,owner("governance",Map.of("projectId",1,"revokeJob",job,"version",state.revision())));
        assertFalse(mapper.valueToTree(panel.board(null)).at("/pending/0/keepsExecution").asBoolean(true));
        assertEquals(200,browser("requests/"+legacy+"/approve"));
        assertFalse(allowed(1,job));
        undo();
        assertFalse(allowed(1,job));
        for(boolean repeatPlan:List.of(false,true)){
            long rename=autoStartedJob();
            var edit=mapper.createObjectNode().put("id",rename).put("title","Renamed")
                .put("planRevision",activity(rename).path("planRevision").asLong());
            if(repeatPlan)edit.put("plan","Original scope");
            assertEquals("approved",call("edit_job",edit).path("status").asText());
            assertFalse(allowed(1,rename));
        }
    }

    @Test void activityDecisionsAndRetriesAreSeparateFromPermission()throws Exception{
        long planned=create();
        allowReports();
        rawCall(JobActivity.REPORT,report(planned),true);
        assertFalse(allowed(1,planned));
        panel.permissions(1,panel.permissionRevision(1),List.of("set_job_progress"));
        assertEquals("approved",call("set_job_progress",Map.of("id",planned,"percent",20,"reason","Outline","counted","1/5")).path("status").asText());
        assertFalse(allowed(1,planned));
        long job=activeFixture();
        var held=report(job);
        long id=legacyPendingReport(held);
        long revision=state.revision();
        assertEquals(id,propose(JobActivity.REPORT,held));
        assertEquals(revision,state.revision());
        expectEvent(job,"start");
        assertEquals(200,browser("requests/"+id+"/reject"));
        assertEquals("rejected",call(JobActivity.REPORT,held).get("status").asText());
        assertTrue(allowed(1,job));
        var later=report(job);
        long pending=legacyPendingReport(later);
        var staleProgress=legacyPendingReport(report(job));
        long previousUndo=latest();
        assertEquals(200,browser("requests/"+pending+"/approve"));
        assertEquals(409,browser("requests/"+staleProgress+"/approve"));
        assertEquals(previousUndo,latest());
        assertTrue(allowed(1,job));
        assertEquals("approved",call(JobActivity.REPORT,later).get("status").asText());
        assertEquals(2,activity(job).get("events").size());
        assertEquals("Original scope",activity(job).get("plan").asText());
        expectEvent(job,"step");
        var after=report(job);
        var paused=legacyPendingReport(after);
        panel.ownerAction(1,job,state.revision(),"update_job_status",mapper.valueToTree(Map.of("status","paused")));
        assertEquals(409,browser("requests/"+paused+"/approve"));
        rawCall(JobActivity.REPORT,report(job),true);
        assertFalse(allowed(1,job));
        expectEvent(job,"pause");
    }

    @Test void activityMilestonesRecoveryAndDelayedDelivery()throws Exception{
        long job=activeFixture();
        var first=report(job).put("kind","milestone").put("completed","Verified row counts").put("evidence","rows.csv · 12/12")
            .put("reportedAt",java.time.Instant.now().minusSeconds(300).toString());
        var old=report(job);
        var request=call(JobActivity.REPORT,first);
        assertEquals("approved",request.path("status").asText());
        var saved=activity(job);
        assertTrue(saved.at("/current/delayed").asBoolean());
        assertEquals(request.get("activityRevision"),saved.get("revision"));
        assertEquals("Verified row counts",saved.at("/events/0/completed").asText());
        assertEquals("rows.csv · 12/12",saved.at("/events/0/evidence").asText());
        String originalSource=saved.at("/events/0/source").asText();
        assertTrue(originalSource.matches("MCP · [a-f0-9]{16}"));
        assertFalse(saved.toString().contains(session));
        long version=state.revision();
        mvc.perform(delete("/mcp").header("Mcp-Session-Id",session));
        var body=mapper.writeValueAsBytes(Map.of("method","tools/call","id",1,"params",Map.of("name",JobActivity.REPORT,"arguments",old)));
        assertEquals(404,mvc.perform(post("/mcp").header("Mcp-Session-Id",session).contentType("application/json")
            .content(body)).andReturn().getResponse().getStatus());
        var stateless=mvc.perform(post("/mcp").contentType("application/json").content(body)).andReturn().getResponse();
        assertTrue(mapper.readTree(stateless.getContentAsByteArray()).at("/result/content/0/text").asText().contains("Initialize"));
        session=connect();
        assertEquals(saved,activity(job));
        assertEquals(request.get("requestId"),call(JobActivity.REPORT,first).get("requestId"));
        assertEquals(version,state.revision());
        rawCall(JobActivity.REPORT,first.deepCopy().put("next","Different"),true);
        assertTrue(rawCall(JobActivity.REPORT,old,true).asText().contains("Outdated"));
        rawCall("set_job_progress",Map.of("projectId",1,"id",job,"percent",19,"reason","Stale","counted","19/100","revision",old.path("revision")),true);
        call(JobActivity.REPORT,report(job).put("kind","failure").put("step","Comparison failed").put("next","Inspect mismatched rows"));
        expectEvent(job,"failure");
        var now=activity(job);
        assertNotEquals(originalSource,now.at("/current/source").asText());
        assertEquals(originalSource,now.at("/events/1/source").asText());
        assertEquals(3,now.path("events").size());
        assertTrue(allowed(1,job));
        // Compare both clients' JSON, including the full activity history in the large view.
        var details=mvc.perform(get("/api/jobs/"+job+"/activity?projectId=1")).andReturn().getResponse();
        assertEquals(200,details.getStatus());
        assertEquals(now,mapper.readTree(details.getContentAsByteArray()));
        assertEquals(now.get("current"),call("list_jobs",Map.of()).at("/0/activity"));
    }

    @Test void activityConcurrentSessionsHaveOneCommittedHead()throws Exception{
        long id=activeFixture();
        var a=report(id);
        var b=report(id).put("step","Inspecting headers");
        String first=session,second=connect();
        CyclicBarrier gate=new CyclicBarrier(2);
        try(var pool=Executors.newFixedThreadPool(2)){
            var futures=new ArrayList<Future<JsonNode>>();
            for(String connection:List.of(first,second))futures.add(pool.submit(()->{
                var body=mapper.writeValueAsBytes(Map.of("method","tools/call","id",1,"params",Map.of("name",JobActivity.REPORT,"arguments",connection.equals(first)?a:b)));
                gate.await(5,TimeUnit.SECONDS);
                var response=mvc.perform(post("/mcp").header("Mcp-Session-Id",connection).contentType("application/json").content(body)).andReturn().getResponse();
                return mapper.readTree(response.getContentAsByteArray()).get("result");
            }));
            var x=futures.getFirst().get(10,TimeUnit.SECONDS);var y=futures.getLast().get(10,TimeUnit.SECONDS);
            assertNotEquals(x.get("isError"),y.get("isError"));
            boolean lost=x.get("isError").asBoolean();
            assertTrue((lost?x:y).at("/content/0/text").asText().contains("Outdated"));
            var state=activity(id);
            assertEquals(2,state.get("events").size());
            assertEquals((lost?b:a).get("step"),state.at("/current/step"));
            assertEquals(!lost,state.at("/current/source").equals(state.at("/events/1/source")));
        }
    }

    @Test void activityLifecycleAndScopeSeparation()throws Exception{
        long other=create();
        long id=activeFixture();
        var keep=activity(other);
        expectEvent(id,"start");
        var late=report(id);
        apply("set_job_progress",Map.of("id",id,"percent",40,"counted","2/5 rows","reason","Checked two rows"));
        expectEvent(id,"progress");
        assertEquals("2/5 rows",activity(id).at("/current/evidence").asText());
        apply("add_gap",Map.of("id",id,"text","One skipped row","reason","other","importance","low","evidence","rows.csv"));
        var gap=activity(id).at("/gaps/0/id");
        assertTrue(gap.isNumber());
        apply("add_blocker",Map.of("id",id,"text","Missing input"));
        expectEvent(id,"blocker");
        var blocker=activity(id).at("/blockers/0/id").asText();
        apply("add_workaround",Map.of("id",id,"blockerId",blocker,"text","Tried export","outcome","failed"));
        expectEvent(id,"failure");
        apply("update_job_status",Map.of("id",id,"status","blocked"));
        expectEvent(id,"blocked");
        rawCall(JobActivity.REPORT,report(id),true);
        apply("resolve_blocker",Map.of("id",id,"blockerId",blocker,"resolution","Input restored"));
        assertTrue(activity(id).path("blockers").isEmpty());
        assertFalse(allowed(1,id));
        apply("update_job_status",Map.of("id",id,"status","inprogress"));
        expectEvent(id,"resume");
        rawCall(JobActivity.REPORT,late,true);
        var delayed=report(id);
        assertEquals(200,owner("governance",Map.of("projectId",1,"revokeJob",id,"version",state.revision())));
        expectEvent(id,"revoke");
        rawCall(JobActivity.REPORT,delayed,true);
        apply("update_job_status",Map.of("id",id,"status","inprogress"));
        rawCall(JobActivity.REPORT,delayed,true);
        apply("update_job_status",Map.of("id",id,"status","done","verify","4 checks passed","discoveries","None","gaps",List.of(gap)));
        expectEvent(id,"done");
        assertTrue(activity(id).at("/current/evidence").asText().contains("4 checks passed"));
        assertEquals(gap,activity(id).at("/gaps/0/id"));
        assertFalse(allowed(1,id));
        rawCall(JobActivity.REPORT,report(id),true);
        var finished=activity(id);
        apply("set_job_progress",Map.of("id",id,"percent",80,"counted","4/5 rows","reason","New estimate"));
        assertEquals(finished,activity(id));
        assertEquals(keep,activity(other));
    }

    @Test void activityConnectorChecksTheRealPanel(@org.springframework.boot.test.web.server.LocalServerPort int port)throws Exception{
        long first=activeFixture(),second=activeFixture();
        long paused=apply("create_job",Map.of("title","Paused","plan","Wait","status","paused"));
        allowReports();
        var kept=activity(paused);
        var process=new ProcessBuilder("node","../tests/activity-connector.mjs",String.valueOf(port),String.valueOf(first),String.valueOf(second),String.valueOf(paused))
            .redirectErrorStream(true).start();
        if(!process.waitFor(35,TimeUnit.SECONDS)){
            process.destroyForcibly();
            fail("Connector fixture timed out");
        }
        String result=new String(process.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0,process.exitValue(),result);
        System.out.println(result);
        var a=activity(first);var b=activity(second);
        assertEquals(kept,activity(paused));
        assertEquals("milestone",a.at("/current/kind").asText());
        assertEquals("3/3 rows",a.at("/current/evidence").asText());
        assertEquals(5,a.get("events").size());
        assertEquals("tool",a.at("/events/1/kind").asText());
        assertEquals("toolFailure",a.at("/events/2/kind").asText());
        assertEquals("tool",b.at("/current/kind").asText());
        assertEquals(a.at("/events/2/source"),a.at("/events/3/source"));
        assertEquals(a.at("/current/source"),a.at("/events/1/source"));
        assertNotEquals(a.at("/current/source"),a.at("/events/2/source"));
        assertNotEquals(a.at("/current/source"),b.at("/current/source"));
        assertFalse((a.toString()+b).contains("sensitive"));
    }

    @Test void activityToolReportsAreExplicitScopedAndRecoverable()throws Exception{
        long job=activeFixture();
        var check=Map.of("projectId",1,"jobId",job,"action","command");
        var hint=call("check_execution",check).path("activity");
        assertFalse(hint.path("automatic").asBoolean());
        assertEquals(activity(job).path("revision"),hint.path("revision"));
        assertTrue(hint.has("planRevision"));
        assertFalse(hint.has("step")||hint.has("plan"));
        var tool=mapper.createObjectNode().put("projectId",1).put("id",job).put("revision",hint.get("revision").asLong())
            .put("kind","tool").put("action","command").put("eventId",UUID.randomUUID().toString());
        rawCall(JobActivity.REPORT,tool,true);
        long held=legacyPendingReport(report(job));
        db.update("update panel_requests set created_at=now()-interval '11 minutes' where id=?",held);
        allowReports();
        assertTrue(call("check_execution",check).at("/activity/automatic").asBoolean());
        rawCall(JobActivity.REPORT,tool,true);
        assertEquals(200,browser("requests/"+held+"/approve"));
        assertTrue(activity(job).at("/current/delayed").asBoolean());
        rawCall(JobActivity.REPORT,tool,true);
        tool.set("revision",activity(job).get("revision"));
        rawCall(JobActivity.REPORT,tool.deepCopy().put("step","Command details"),true);
        rawCall(JobActivity.REPORT,tool.deepCopy().put("action","run something"),true);
        var first=call(JobActivity.REPORT,tool);
        assertEquals("approved",first.get("status").asText());
        assertEquals("Command requested",activity(job).at("/current/step").asText());
        var failure=tool.deepCopy().put("eventId",UUID.randomUUID().toString()).put("kind","toolFailure");
        failure.set("revision",first.get("activityRevision"));
        call(JobActivity.REPORT,failure);
        expectEvent(job,"toolFailure");
        assertEquals("Command failed",activity(job).at("/current/step").asText());
        assertEquals(4,activity(job).get("events").size());
        assertTrue(allowed(1,job));
        panel.permissions(1,panel.permissionRevision(1),List.of());
        tool.put("eventId",UUID.randomUUID().toString()).set("revision",activity(job).get("revision"));
        rawCall(JobActivity.REPORT,tool,true);
        assertEquals(4,activity(job).get("events").size());
    }

    @Test void activityHistoryPagesKeepTheirCursorAndOriginalPlan()throws Exception{
        long job=activeFixture();
        allowReports();
        var ids=new LinkedHashSet<Long>();
        ids.add(activity(job).get("revision").asLong());
        for(int i=0;i<33;i++){
            var args=report(job).put("step","Check "+i);
            ids.add(call(JobActivity.REPORT,args).get("activityRevision").asLong());
        }
        var first=activity(job);
        assertEquals(30,first.get("events").size());
        for(var entry:first.path("events"))assertTrue(ids.remove(entry.get("revision").asLong()));
        call(JobActivity.REPORT,report(job));
        var older=call("get_job_activity",Map.of("id",job,"before",first.get("before")));
        assertNotEquals(first.get("revision"),older.get("revision"));
        assertFalse(older.has("before"));
        assertEquals(4,older.get("events").size());
        for(var entry:older.path("events"))assertTrue(ids.remove(entry.get("revision").asLong()));
        assertTrue(ids.isEmpty());
        rawCall("get_job_activity",Map.of("projectId",1,"id",job,"before",-1),true);
        var previous=activity(job);
        apply("delete_job",Map.of("id",job));
        rawCall("get_job_activity",Map.of("projectId",1,"id",job),true);
        undo();
        expectEvent(job,"restore");
        assertFalse(allowed(1,job));
        assertEquals(previous.path("plans"),activity(job).path("plans"));
        assertEquals(previous.get("revision"),activity(job).at("/events/1/revision"));
    }

    @Test void activityPlansFollowOnlyIncomingVersionsAcrossTransfers()throws Exception{
        long job=activeFixture();
        var initial=activity(job).get("plan");
        panel.switchTo(1L,null,"Peer");
        long peer=state.active();
        panel.switchTo(peer,1L,null);
        panel.ownerAction(1,job,state.revision(),"move_job",transferTo(peer));
        panel.switchTo(1L,peer,null);
        apply("edit_job",Map.of("id",job,"plan","Intermediate peer plan"));
        apply("edit_job",Map.of("id",job,"plan","Approved on return"));
        assertEquals(3,activity(job).get("plans").size());
        panel.ownerAction(peer,job,state.revision(),"move_job",transferTo(1));
        panel.switchTo(peer,1L,null);
        apply("edit_job",Map.of("id",job,"plan","Local revision"));
        var visible=activity(job);
        assertEquals(3,visible.get("plans").size());
        assertEquals(initial,visible.at("/plans/0/plan"));
        assertEquals("Approved on return",visible.at("/plans/1/plan").asText());
        assertEquals("Local revision",visible.at("/plans/2/plan").asText());
        assertFalse(visible.toString().contains("Intermediate peer plan"));
        assertFalse(allowed(1,job));
    }

    @Test void activityRejectsSecretsUnexpectedFieldsAndWrongScopes()throws Exception{
        long job=activeFixture();
        var base=activity(job);
        for(String field:List.of("plan","title","status","session","actor","notes","reasoning","prompt","approved"))
            rawCall(JobActivity.REPORT,report(job).put(field,"unexpected"),true);
        for(String value:List.of("token=example-secret","Authorization: synthetic","Bearer sample","private reasoning: details","x".repeat(181),"foo\nbar",""))
            rawCall(JobActivity.REPORT,report(job).put("step",value),true);
        rawCall(JobActivity.REPORT,report(job).put("kind","milestone").put("completed","Missing evidence"),true);
        rawCall(JobActivity.REPORT,report(job).put("eventId","oops"),true);
        rawCall(JobActivity.REPORT,report(job).put("revision",-1),true);
        rawCall(JobActivity.REPORT,report(job).put("reportedAt","2999-01-01T00:00:00Z"),true);
        assertEquals(0,db.queryForObject("select count(*) from panel_requests where operation='report_job_activity'",Integer.class));
        var report=report(job);
        panel.switchTo(1L,null,"Elsewhere");
        var other=state.active();
        rawCall("get_job_activity",Map.of("projectId",other,"id",job),true);
        rawCall(JobActivity.REPORT,report.deepCopy().put("projectId",other),true);
        assertEquals(200,mvc.perform(get("/api/jobs/"+job+"/activity?projectId=1")).andReturn().getResponse().getStatus());
        assertEquals(400,mvc.perform(get("/api/jobs/"+job+"/activity?projectId="+other)).andReturn().getResponse().getStatus());
        assertEquals(base,call("get_job_activity",Map.of("projectId",1,"id",job)));
        assertEquals("approved",call(JobActivity.REPORT,report).path("status").asText());
        assertTrue(mapper.valueToTree(panel.board(null)).path("activity").isEmpty());
        panel.switchTo(other,1L,null);
        panel.ownerAction(1,job,state.revision(),"move_job",mapper.valueToTree(Map.of("targetProjectId",other)));
        rawCall(JobActivity.REPORT,report,true);
        rawCall("get_job_activity",Map.of("projectId",1,"id",job),true);
        var moved=call("get_job_activity",Map.of("projectId",other,"id",job));
        assertFalse(moved.toString().contains("Reviewing rows"));
        assertEquals("move",moved.at("/current/kind").asText());
        assertFalse(allowed(other,job));
        panel.switchTo(1L,other,null);
        panel.ownerAction(other,job,state.revision(),"archive_job",mapper.createObjectNode());
        expectEvent(job,"archive");
        rawCall(JobActivity.REPORT,report(job),true);
        panel.ownerAction(other,job,state.revision(),"restore_job",mapper.createObjectNode());
        expectEvent(job,"restore");
        panel.ownerAction(other,job,state.revision(),"purge_job",mapper.valueToTree(Map.of("confirmTitle","Work")));
        assertEquals(0,db.queryForObject("select count(*) from panel_job_activity where job_id=?",Integer.class,job));
    }

    private void assertPlanned(long job,String title,String plan) throws Exception {
        var card=call("list_jobs",Map.of("projectId",1)).get(0);
        assertEquals(job,card.get("id").asLong());
        assertEquals(title,card.get("title").asText());
        assertEquals(plan,card.get("plan").asText());
        assertEquals("planned",card.get("status").asText());
        for(String action:List.of("edit","command","delegate","other"))
            assertFalse(call("check_execution",Map.of("projectId",1,"jobId",job,"action",action)).get("allowed").asBoolean(),action);
    }

    @Test void plannedEditsFollowPanelApprovalWithoutStartingWork() throws Exception {
        long job=create();
        assertPlanned(job,"Fixture","Review fixture");
        var edit=Map.of("projectId",1,"id",job,"title","Revised","plan","Updated plan");
        long pending=propose("edit_job",edit);
        assertEquals("pending",call("get_request",Map.of("id",pending)).get("state").asText());
        assertPlanned(job,"Fixture","Review fixture");
        assertEquals(200,browser("requests/"+pending+"/reject"));
        assertEquals("rejected",call("get_request",Map.of("id",pending)).get("state").asText());
        assertPlanned(job,"Fixture","Review fixture");
        assertEquals(job,apply("edit_job",edit));
        assertPlanned(job,"Revised","Updated plan");
        panel.permissions(1,panel.permissionRevision(1),List.of("edit_job"));
        assertEquals("approved",call("edit_job",Map.of("id",job,"plan","Plan only","planRevision",activity(job).get("planRevision"))).get("status").asText());
        assertPlanned(job,"Revised","Plan only");
        panel.switchTo(1L,null,"Other");
        rawCall("edit_job",Map.of("projectId",state.active(),"id",job,"title","Wrong project"),true);
        assertPlanned(job,"Revised","Plan only");
        panel.switchTo(state.active(),1L,null);
        apply("update_job_status",Map.of("projectId",1,"id",job,"status","inprogress"));
        assertTrue(allowed(1,job));
        assertEquals("approved",call("edit_job",Map.of("projectId",1,"id",job,"title","New scope","planRevision",activity(job).get("planRevision"))).get("status").asText());
        assertFalse(allowed(1,job));
        assertEquals("inprogress",call("list_jobs",Map.of("projectId",1)).at("/0/status").asText());
    }
    long latest(){return ((Number)panel.history(null,null).getFirst().get("id")).longValue();}
    void undo()throws Exception{assertEquals(200,browser("history/"+latest()+"/undo"));}

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="PANEL_BROWSER_TEST",matches="1")
    void syntheticBrowser(@org.springframework.boot.test.web.server.LocalServerPort int port) throws Exception {
        browserFixture(port,"board");
    }
    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="PANEL_BROWSER_TEST",matches="1")
    void syntheticActivityBrowser(@org.springframework.boot.test.web.server.LocalServerPort int port) throws Exception {
        browserFixture(port,"activity");
    }
    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="PANEL_BROWSER_TEST",matches="1")
    void syntheticZoomBrowser(@org.springframework.boot.test.web.server.LocalServerPort int port) throws Exception {
        browserFixture(port,"zoom");
    }
    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="PANEL_BROWSER_TEST",matches="1")
    void syntheticTabsBrowser(@org.springframework.boot.test.web.server.LocalServerPort int port) throws Exception {
        browserFixture(port,"tabs");
    }
    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="PANEL_BROWSER_TEST",matches="1")
    void syntheticOverviewBrowser(@org.springframework.boot.test.web.server.LocalServerPort int port) throws Exception {
        long first=activeFixture(),later=create();
        for(String text:List.of("Compare layouts","Review contrast"))
            apply("add_job_note",Map.of("id",first,"kind","task_idea","text",text));
        long blocked=apply("create_job",Map.of("title","Check input","plan","Wait for review","status","inprogress"));
        apply("add_blocker",Map.of("id",blocked,"text","Waiting for review"));
        long second=panel.switchTo(1L,null,"Mobile"),peer=detailedOverviewJob();
        apply("add_job_note",Map.of("id",peer,"kind","task_idea","text","Try a smaller layout"));
        for(int i=0;i<31;i++)assertEquals("approved",call(JobActivity.REPORT,report(peer)
            .put("step","Source batch "+i).put("kind","milestone").put("completed","Reviewed batch "+i)
            .put("evidence","Source evidence "+i)).path("status").asText());
        long third=panel.switchTo(second,null,"Outside");
        activeFixture();
        create();
        db.update("insert into panel_projects(name) select 'Extra project '||n from generate_series(1,80) n");
        db.update("insert into panel_projects(name) values (?)","LongName".repeat(12));
        var outside=call("list_jobs",Map.of());
        var history=mapper.valueToTree(panel.history(null,third));
        browserFixture(port,"overview");
        assertEquals(third,state.active());
        assertEquals(outside,call("list_jobs",Map.of()));
        assertEquals(history,mapper.valueToTree(panel.history(null,third)));
        assertFalse(allowed(1,first));
        assertFalse(allowed(second,peer));
        assertTrue(allowed(1,later));
        assertTrue(allowed(1,blocked));
        assertEquals("Saved from Overview",activityFor(second,peer).path("plan").asText());
        assertEquals(0,activityFor(second,peer).path("blockers").size());
        assertEquals("Original scope",activityFor(1,first).path("plan").asText());
        assertEquals(1,call("list_gaps",Map.of("projectId",second,"id",peer,"status","open")).size());
        assertEquals(1,panel.history(null,second).stream().filter(r->"update_job_status".equals(r.get("operation"))).count());
        assertEquals(2,panel.history(null,1L).stream().filter(r->"update_job_status".equals(r.get("operation"))).count());
    }
    private JsonNode activityFor(long project,long id)throws Exception{
        return call("get_job_activity",Map.of("projectId",project,"id",id));
    }
    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="PANEL_BROWSER_TEST",matches="1")
    void syntheticApprovalsBrowser(@org.springframework.boot.test.web.server.LocalServerPort int port) throws Exception {
        browserFixture(port,"approvals");
    }
    private void browserFixture(int port,String mode)throws Exception{
        var log=java.nio.file.Files.createTempFile("panel-browser-", ".log");
        var process=new ProcessBuilder("python","-B","-u","-X","utf8","../tests/browser.py",String.valueOf(port),mode)
            .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if(!process.waitFor(210,TimeUnit.SECONDS)){
            process.destroyForcibly();
            fail("Browser timed out. See "+log);
        }
        assertEquals(0,process.exitValue(),java.nio.file.Files.readString(log));
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="PANEL_CLAUDE_TEST",matches="1")
    void nativeClaudeEnforcesLifecycle(@org.springframework.boot.test.web.server.LocalServerPort int port) throws Exception {
        var uuid=UUID.randomUUID().toString();
        long job=apply("create_job",Map.of("projectId",1,"title","Fixture","plan","Native check","status","inprogress"));
        claudeWrite(port,uuid,job,"allow");
        panel.permissions(1,panel.permissionRevision(1),List.of("edit_job"),true);
        assertEquals("approved",call("edit_job",Map.of("id",job,"plan","Continue the native check",
            "planRevision",activity(job).get("planRevision"))).path("status").asText());
        claudeWrite(port,uuid,job,"allow");
        panel.permissions(1,panel.permissionRevision(1),List.of(),false);
        panel.ownerAction(1,job,state.revision(),"update_job_status",mapper.createObjectNode().put("status","paused"));
        claudeWrite(port,uuid,job,"deny");
        panel.ownerAction(1,job,state.revision(),"update_job_status",mapper.createObjectNode().put("status","inprogress"));
        claudeWrite(port,uuid,job,"allow");
        claudeWrite(port,uuid,job,"offline");
        apply("edit_job",Map.of("id",job,"plan","Changed scope"));
        claudeWrite(port,uuid,job,"deny");
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="PANEL_CLAUDE_TEST",matches="1")
    void nativeClaudeSelectsProjectBeforeFirstTool(@org.springframework.boot.test.web.server.LocalServerPort int port) throws Exception {
        long strict=panel.switchTo(1L,null,"Strict project");
        long approved=activeFixture();
        assertEquals(200,owner("governance",Map.of("projectId",strict,"scope","local","version",0,"rules",Map.of("strict",true))));
        assertTrue(allowed(strict,approved));
        for(String scenario:List.of("inherited","forwarded","reply","quoted","independent","strict")){
            String expected=List.of("inherited","forwarded","reply").contains(scenario)?"allow":"deny";
            claudeWrite(port,UUID.randomUUID().toString(),0,expected,scenario,Long.toString(strict));
        }
        assertTrue(allowed(strict,approved));
    }

    private void claudeWrite(int port,String uuid,long job,String expected,String... scenario) throws Exception {
        var builder=new ProcessBuilder("node","../tests/claude-native.mjs",String.valueOf(port),uuid,expected);
        if(scenario.length==0){
            builder.environment().put("XRAY_PROJECT_ID","1");
            builder.environment().put("XRAY_JOB_ID",Long.toString(job));
        }else builder.command().addAll(List.of(scenario));
        var process=builder.redirectErrorStream(true).start();
        if(!process.waitFor(55,TimeUnit.SECONDS)){
            process.destroyForcibly();
            fail("Claude fixture timed out");
        }
        String result=new String(process.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
        System.out.println(result);
        assertEquals(0,process.exitValue(),result);
    }

    @Test void ideaLifecycleIsScopedAndRecoverable() throws Exception {
        panel.addIdea(1L,"Original");
        long id=call("list_ideas",Map.of()).at("/0/id").asLong();
        var args=Map.of("projectId",1L,"id",id);
        long stale=propose("delete_idea",args);
        apply("archive_idea",args);
        assertTrue(call("list_ideas",Map.of()).isEmpty());
        assertEquals(id,call("list_ideas",Map.of("archived",true)).at("/0/id").asLong());
        assertEquals(409,browser("requests/"+stale+"/approve"));
        panel.permissions(1,panel.permissionRevision(1),List.of("restore_idea","delete_idea"));
        assertEquals("approved",call("restore_idea",args).path("status").asText());
        assertEquals("approved",call("delete_idea",args).path("status").asText());
        long deleted=latest();
        assertTrue((Boolean)panel.history(null,null).getFirst().get("canUndo"));
        assertThrows(IllegalArgumentException.class,()->panel.propose("purge_idea",mapper.valueToTree(args),"test"));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
            ()->panel.ownerIdea(1,id,state.revision(),"purge_idea",mapper.createObjectNode().put("confirmText","Wrong")));
        panel.switchTo(1L,null,"Elsewhere");
        assertThrows(IllegalArgumentException.class,()->panel.propose("delete_idea",mapper.valueToTree(Map.of("id",id)),"test"));
        assertEquals(409,browser("history/"+deleted+"/undo"));
        panel.switchTo(state.active(),1L,null);
        undo();
        assertEquals(id,call("list_ideas",Map.of()).at("/0/id").asLong());
        assertEquals(409,browser("history/"+deleted+"/undo"));
    }

    @Test void ownerEventsReplayOncePerCursorWithoutAutomaticEcho() throws Exception {
        long job=create();
        var head=call("get_events",Map.of("projectId",1));
        assertTrue(head.get("events").isEmpty());
        long cursor=head.get("cursor").asLong();
        assertTrue(cursor>0);
        panel.ownerAction(1,job,state.revision(),"update_job_status",mapper.createObjectNode().put("status","paused"));
        undo();
        apply("update_job_status",Map.of("id",job,"status","inprogress"));
        long rejected=propose("delete_job",Map.of("id",job));
        assertEquals(200,browser("requests/"+rejected+"/reject"));
        panel.permissions(1,panel.permissionRevision(1),List.of("update_job_status"));
        assertEquals("approved",call("update_job_status",Map.of("id",job,"status","done","gaps",List.of(),"verify","Synthetic check passed","discoveries","None")).path("status").asText());
        var query=Map.of("projectId",1,"after",cursor);
        var page=call("get_events",query);
        assertEquals(page,call("get_events",query));
        assertEquals(5,page.get("events").size());
        assertEquals("paused",page.at("/events/0/payload/to").asText());
        assertEquals("paused",page.at("/events/1/payload/from").asText());
        assertEquals("inprogress",page.at("/events/2/payload/to").asText());
        assertEquals("rejected",page.at("/events/3/payload/decision").asText());
        assertEquals("permissions",page.at("/events/4/payload/type").asText());
        assertTrue(call("get_events",Map.of("after",page.get("cursor"))).get("events").isEmpty());
        panel.switchTo(1L,null,"Other");
        assertTrue(call("get_events",Map.of("after",0)).get("events").isEmpty());
        assertEquals(page,call("get_events",query));
    }

    @Test void archiveRestoreAndPurgeAreScopedAndPermanent() throws Exception {
        long id=create(),other=create();
        apply("add_job_note",Map.of("id",id,"kind","discovery","text","Keep me"));
        long pending=propose("delete_job",Map.of("id",id));
        var empty=mapper.createObjectNode();
        long old=state.revision();
        panel.ownerAction(1,id,old,"archive_job",empty);
        assertEquals("rejected",panel.request(pending).get("state"));
        assertEquals(other,call("list_jobs",Map.of()).at("/0/id").asLong());
        assertEquals(id,mapper.valueToTree(panel.board(null)).at("/archived/0/id").asLong());
        assertThrows(IllegalArgumentException.class,()->panel.propose("delete_job",mapper.valueToTree(Map.of("id",id)),"test"));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
            ()->panel.ownerAction(1,id,old,"restore_job",empty));
        panel.ownerAction(1,id,state.revision(),"restore_job",empty);
        assertEquals("Keep me",call("list_jobs",Map.of()).at("/1/notes/0/text").asText());
        assertThrows(IllegalArgumentException.class,()->panel.ownerAction(1,id,state.revision(),"purge_job",empty));
        panel.ownerAction(1,id,state.revision(),"purge_job",empty.put("confirmTitle","Fixture"));
        for(String table:List.of("panel_history","panel_requests","panel_events"))
            assertEquals(0,db.queryForObject("select count(*) from "+table+" where job_id=?",Integer.class,id));
        assertEquals(other,call("list_jobs",Map.of()).at("/0/id").asLong());
        assertEquals(1,call("list_jobs",Map.of()).size());
    }

    @Autowired Governance governance;
    boolean allowed(long project,long job) throws Exception {
        return call("check_execution",Map.of("projectId",project,"jobId",job,"action","command")).get("allowed").asBoolean();
    }
    @Test void consecutiveProjectsWithAndWithoutAutoMode() throws Exception {
        for(boolean auto:List.of(false,true)) {
            long project=state.active();
            panel.permissions(project,panel.permissionRevision(project),List.of("create_job","update_job_status"),auto);
            var start=Map.of("projectId",project,"status","inprogress","title","First","plan","Test");
            long first=auto?call("create_job",start).get("jobId").asLong():apply("create_job",start);
            assertTrue(allowed(project,first));
            var done=Map.of("projectId",project,"id",first,"status","done","gaps",List.of(),"verify","checked","discoveries","None");
            assertEquals("approved",call("update_job_status",done).get("status").asText());
            assertFalse(allowed(project,first));
            panel.switchTo(project,null,"Other "+auto);
            long second=state.active(), target=create();
            assertEquals(false,panel.board(null).get("autoMode"));
            assertFalse(mapper.valueToTree(panel.board(null)).at("/governance").has("bindings"));
            var move=Map.of("projectId",second,"id",target,"status","inprogress");
            long pending=propose("update_job_status",move);
            panel.permissions(second,panel.permissionRevision(second),List.of(),auto);
            assertEquals("pending",panel.request(pending).get("state"));
            assertFalse(allowed(second,target));
            if(auto) assertEquals("approved",call("update_job_status",move).path("status").asText());
            else assertEquals(200,browser("requests/"+pending+"/approve"));
            assertTrue(allowed(second,target));
            assertFalse(allowed(project,target));
            assertThrows(IllegalArgumentException.class,()->panel.propose("update_job_status",
                mapper.valueToTree(Map.of("id",first,"projectId",second,"status","inprogress")),"test"));
            panel.switchTo(second,project,null);
            assertTrue(allowed(second,target));
            panel.switchTo(project,second,null);
            panel.ownerAction(second,target,state.revision(),"update_job_status",mapper.createObjectNode().put("status","paused"));
            assertFalse(allowed(second,target));
            apply("update_job_status",move);
            assertTrue(allowed(second,target));
        }
    }

    @Test void revokeRejectsOutstandingStarts() throws Exception {
        long job=create();
        var start=Map.of("projectId",1,"id",job,"status","inprogress");
        apply("update_job_status",start);
        long stale=propose("update_job_status",start);
        governance.save(mapper.createObjectNode().put("projectId",1).put("version",state.revision()).put("revokeJob",job));
        assertEquals(409,browser("requests/"+stale+"/approve"));
        assertFalse(allowed(1,job));
        panel.permissions(1,panel.permissionRevision(1),List.of(),true);
        propose("update_job_status",start);
        assertFalse(allowed(1,job));
    }

    @Test void rejectAndScopeChangeDoNotGrant() throws Exception {
        long job=create();
        var args=Map.of("id",job,"projectId",1,"status","inprogress");
        long req=propose("update_job_status",args);
        assertEquals(200,browser("requests/"+req+"/reject"));
        assertFalse(allowed(1,job));
        long stale=propose("update_job_status",args);
        apply("edit_job",Map.of("id",job,"plan","New work"));
        assertEquals(409,browser("requests/"+stale+"/approve"));
        apply("update_job_status",args);
        assertTrue(allowed(1,job));
        apply("edit_job",Map.of("id",job,"plan","Changed"));
        assertFalse(allowed(1,job));
    }

    @Test void migratePriorApprovalsOnce() throws Exception {
        long id=apply("create_job",Map.of("title","Existing","plan","Scope","status","inprogress"));
        governance.revoke(id);
        db.execute("create table panel_bindings (job_id bigint,project_id bigint)");
        db.update("insert into panel_bindings values (?,1)",id);
        panel.repairBlockedJobs();
        assertTrue(allowed(1,id));
        governance.revoke(id);
        panel.repairBlockedJobs();
        assertFalse(allowed(1,id));
        db.execute("drop table legacy_chat_history");
    }

    @Test void scopedGovernanceAndRevocation() throws Exception {
        var base=mapper.createObjectNode().put("projectId",1).put("version",0);
        var global=base.deepCopy().put("scope","global");
        global.putObject("rules").put("strict",true).put("instructions","Global");
        assertEquals(403,mvc.perform(post("/api/governance").header("Origin","https://outside.invalid")
            .header("X-Panel-Action","panel").contentType("application/json").content(global.toString())).andReturn().getResponse().getStatus());
        governance.save(global);
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->governance.save(global));
        assertTrue(governance.policy(1L).path("strict").asBoolean());
        var local=base.deepCopy().put("scope","local");
        local.putObject("rules").put("delegate",false).put("instructions","Project");
        governance.save(local);
        assertEquals("Global\nProject",call("get_governance",Map.of("projectId",1)).get("instructions").asText());
        assertFalse(governance.policy(1L).path("delegate").asBoolean());
        long job=create();
        assertFalse(allowed(1,job));
        apply("update_job_status",Map.of("id",job,"status","inprogress"));
        panel.switchTo(1L,null,"Elsewhere");
        assertTrue(allowed(1,job));
        assertEquals("Global\nProject",mapper.valueToTree(governance.check(1,job,"edit")).at("/rules/instructions").asText());
        assertEquals("Global",governance.policy(null).path("instructions").asText());
        panel.switchTo(state.active(),1L,null);
        apply("update_job_status",Map.of("id",job,"status","paused"));
        assertFalse(allowed(1,job));
        undo();
        assertFalse(allowed(1,job));
        apply("update_job_status",Map.of("id",job,"status","inprogress"));
        panel.ownerAction(1,job,state.revision(),"archive_job",mapper.createObjectNode());
        assertFalse(allowed(1,job));
    }
    @Test void completionEvidence() throws Exception {
        long job=create();
        var data=mapper.createObjectNode().put("id",job).put("status","done");
        assertThrows(IllegalArgumentException.class,()->panel.propose("update_job_status",data,"test"));
        data.put("verify","Checks passed");
        assertThrows(IllegalArgumentException.class,()->panel.propose("update_job_status",data,"test"));
        data.put("discoveries","One detail");
        assertThrows(IllegalArgumentException.class,()->panel.propose("update_job_status",data,"test"));
        data.putArray("gaps");
        apply("update_job_status",data);
        assertTrue(call("list_jobs",Map.of()).toString().contains("One detail"));
    }

    @Test void independentPermissionRevision() throws Exception {
        long original=(Long)panel.board(null).get("permissionRevision");
        create();
        panel.permissions(1,original,List.of("add_idea"));
        assertEquals(original+1,panel.permissionRevision(1));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                ()->panel.permissions(1,original,List.of()));
        long second=panel.switchTo(1L,null,"Separated");
        assertEquals(0L,panel.permissionRevision(second));
        // Each tab may save its own current version even if the legacy default changes.
        panel.permissions(1,original+1,List.of());
        panel.permissions(second,0,List.of("add_idea"));
        assertEquals(original+2,panel.permissionRevision(1));
        assertEquals(1L,panel.permissionRevision(second));
        assertEquals(List.of(),panel.board(null,1L).get("aiActions"));
        assertEquals(List.of("add_idea"),panel.board(null,second).get("aiActions"));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                ()->panel.permissions(1,original+1,List.of()));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                ()->panel.permissions(second,0,List.of()));
    }

    @Test void projectPermissionsRespectRevocationAndPendingRequests() throws Exception {
        long job=create();
        long pending=propose("add_idea",Map.of("text","Before"));
        var revision=panel.permissionRevision(1);
        panel.permissions(1,revision,List.of("add_job_note","add_idea"));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
            ()->panel.permissions(1,revision,List.of("delete_job")));
        assertEquals("pending",panel.request(pending).get("state"));
        assertEquals("approved",call("add_job_note",Map.of("id",job,"kind","discovery","text","Checked")).path("status").asText());
        propose("add_job_note",Map.of("id",job,"kind","blocker","text","Wait"));
        propose("delete_job",Map.of("id",job));
        panel.switchTo(1L,null,"Other");
        assertEquals("approved",call("add_idea",Map.of("text","Outside","projectId",1)).path("status").asText());
        propose("add_idea",Map.of("text","Other"));
        panel.switchTo(state.active(),1L,null);
        assertEquals("approved",call("add_idea",Map.of("text","Direct")).path("status").asText());
        panel.permissions(1,panel.permissionRevision(1),List.of());
        propose("add_idea",Map.of("text","After"));
    }

    @Test void approvalIsBoundAndSingleUse() throws Exception {
        long id=propose("create_job",Map.of("title","Check","plan","Plan"));
        assertTrue(call("list_jobs",Map.of()).isEmpty());
        String path="requests/"+id+"/approve";
        assertTrue(mvc.perform(post("/api/"+path)).andReturn().getResponse().getStatus()>=400);
        assertEquals(403,mvc.perform(post("/api/"+path).header("Origin","https://example.invalid").header("X-Panel-Action","panel")).andReturn().getResponse().getStatus());
        assertEquals(200,browser("requests/"+id+"/reject"));
        assertEquals(409,browser(path));
        assertTrue(call("list_jobs",Map.of()).isEmpty());
        long job=create();
        assertTrue(panel.history(null,null).getFirst().get("actor").toString().startsWith("Codex-test"));
        var change=propose("edit_job",Map.of("id",job,"title","Renamed"));
        apply("update_job_status",Map.of("id",job,"status","running"));
        assertEquals(200,browser("requests/"+change+"/approve"));
        assertEquals("Renamed",call("list_jobs",Map.of()).at("/0/title").asText());
        undo();
        assertEquals("Fixture",call("list_jobs",Map.of()).at("/0/title").asText());
        assertEquals("inprogress",call("list_jobs",Map.of()).at("/0/status").asText());
        assertEquals(409,browser("history/"+latest()+"/undo"));
    }

    @Test void inprogressSurvivesDeleteUndoAndSupportsOldClients() throws Exception {
        long job=create();
        apply("update_job_status",Map.of("id",job,"status","inprogress"));
        assertEquals("inprogress",call("list_jobs",Map.of("status","inprogress")).at("/0/status").asText());
        apply("delete_job",Map.of("id",job));
        undo();
        assertEquals("inprogress",call("list_jobs",Map.of("status","running")).at("/0/status").asText());
    }

    @Test void retiredJobSelectionIsAbsentFromBoardToolsAndWrites() throws Exception {
        long job=create();
        var board=mapper.valueToTree(panel.board(null));
        assertFalse(board.has("version"));
        assertFalse(board.toString().contains("clear_selection"));
        for(var item:List.of(board.at("/jobs/0"),call("list_jobs",Map.of()).get(0))){
            assertEquals(job,item.get("id").longValue());
            assertFalse(item.has("selected") || item.has("selectedAt"));
        }
        var response=mvc.perform(post("/mcp").header("Mcp-Session-Id",session).contentType("application/json")
            .content("{\"method\":\"tools/list\",\"id\":1}")).andReturn().getResponse();
        var tools=mapper.readTree(response.getContentAsByteArray()).at("/result/tools");
        assertTrue(tools.toString().contains("list_jobs"));
        for(String op:List.of("clear_selection","get_selected_jobs")){
            assertFalse(tools.toString().contains(op));
            rawCall(op,Map.of("projectId",1),true);
        }
        assertThrows(IllegalArgumentException.class,()->panel.permissions(1,panel.permissionRevision(1),List.of("clear_selection")));
        assertEquals(404,mvc.perform(get("/api/selection")).andReturn().getResponse().getStatus());
        int status=mvc.perform(put("/api/selection").header("Origin","http://localhost:5173")
            .header("X-Panel-Action","panel").contentType("application/json")
            .content(mapper.writeValueAsBytes(Map.of("ids",List.of(job),"version",0,"projectId",1))))
            .andReturn().getResponse().getStatus();
        assertTrue(Set.of(403,404,405).contains(status));
        assertEquals(board,mapper.valueToTree(panel.board(null)));
    }

    @Test @org.springframework.transaction.annotation.Transactional
    void oldHistoryRemainsReadableAndOnlyJobEditsCanBeReplayed() throws Exception {
        // Boot normally uses a fresh connection. Do not reuse cached result shapes across test DDL.
        db.execute("deallocate all");
        db.execute("alter table panel_history add column selection_version bigint not null default 17");
        db.execute("alter table panel_history alter column selection_version drop default");
        db.execute("alter table panel_state add column selection_version bigint not null default 17");
        db.execute("alter table panel_state alter column selection_version drop default");
        db.execute("alter table jobs add column selected boolean not null default false, add column selected_at timestamptz");
        db.execute("alter table panel_projects add column selection_version bigint not null default 0");
        db.update("update panel_projects set ai_actions='[\"clear_selection\",\"add_job_note\"]' where id=1");
        var sql=new org.springframework.core.io.ClassPathResource("schema.sql");
        db.execute((org.springframework.jdbc.core.ConnectionCallback<Void>)c->{
            org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(c,sql);
            return null;
        });
        panel.repairBlockedJobs();
        panel.repairBlockedJobs();
        long job=create();
        apply("delete_job",Map.of("id",job));
        long deletion=latest();
        db.update("update panel_history set before_data=(before_data::jsonb || '{\"selected\":true,\"selectedAt\":null}'::jsonb)::text where id=?",deletion);
        long old=db.queryForObject("insert into panel_history(actor,operation,before_data,after_data,selection_version) values('old','clear_selection','[1]','[]',17) returning id",Long.class);
        assertEquals(deletion,latest());
        assertFalse(panel.history(null,1L).toString().contains("selected"));
        undo();
        assertEquals(job,call("list_jobs",Map.of()).at("/0/id").longValue());
        assertTrue(db.queryForObject("select before_data::jsonb->>'selected'='true' from panel_history where id=?",Boolean.class,deletion));
        assertEquals(17,db.queryForObject("select selection_version from panel_history where id=?",Integer.class,old));
        assertEquals(List.of("add_job_note"),panel.board(null).get("aiActions"));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->panel.undo(old));
        db.execute("deallocate all");
    }

    @Test void retiredPendingActionsCanOnlyBeDeclined() throws Exception {
        long cursor=(Long)panel.board(null).get("alertCursor");
        long request=db.queryForObject("insert into panel_requests(actor,operation,args,base) values('old','clear_selection','{\"ids\":[1]}',1) returning id",Long.class);
        db.update("insert into panel_alerts(project_id,operation) values(1,'selection'),(1,'clear_selection')");
        assertTrue(panel.alerts(cursor).isEmpty());
        assertEquals(cursor,panel.board(null).get("alertCursor"));
        assertEquals("retired",panel.request(request).get("operation"));
        var pending=mapper.valueToTree(panel.board(null)).at("/pending/0");
        assertEquals("retired",pending.path("operation").asText());
        assertTrue(pending.get("args").isEmpty());
        assertEquals(409,browser("requests/"+request+"/approve"));
        assertEquals(200,browser("requests/"+request+"/reject"));
        assertEquals("rejected",panel.request(request).get("state"));
        var alerts=panel.alerts(cursor);
        assertEquals(1,alerts.size());
        assertEquals("rejected",alerts.getFirst().get("operation"));
        assertEquals("retired",alerts.getFirst().get("detail"));
        assertTrue(panel.history(null,1L).isEmpty());
    }

    @Test void retiredActionsStayOutOfReplayedEventsWithoutChangingStoredHistory() {
        db.update("insert into panel_events(project_id,payload) values(1,?),(1,?)",
            "{\"type\":\"permissions\",\"actions\":[\"add_job_note\",\"clear_selection\",\"add_blocker\"]}",
            "{\"type\":\"decision\",\"operation\":\"clear_selection\",\"decision\":\"rejected\"}");
        var events=mapper.valueToTree(panel.events(1L,0L));
        assertEquals(mapper.valueToTree(List.of("add_job_note","add_blocker")),events.at("/events/0/payload/actions"));
        assertEquals("retired",events.at("/events/1/payload/operation").asText());
        assertEquals(2,db.queryForObject("select count(*) from panel_events where payload like '%clear_selection%'",Integer.class));
        assertTrue(mapper.valueToTree(panel.events(1L,events.path("cursor").asLong())).path("events").isEmpty());
    }

    @Test void unchangedBoardSendsNoBodyAndStaleTabLoses() throws Exception {
        long a=create(),b=create(),version=state.revision();
        var board=panel.board(null);
        var response=mvc.perform(get("/api/board?since="+board.get("revision"))).andReturn().getResponse();
        assertEquals(204,response.getStatus());
        assertEquals(0,response.getContentAsByteArray().length);
        var gate=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)){
            var actions=new ArrayList<Future<Integer>>();
            for(long id:List.of(a,b))actions.add(pool.submit(()->{
                gate.await();
                return owner("jobs/"+id+"/action",Map.of("action","update_job_status","status","paused","revision",version,"projectId",1));
            }));
            gate.countDown();
            assertEquals(Set.of(200,409),Set.of(actions.get(0).get(),actions.get(1).get()));
        }
        assertEquals(1,call("list_jobs",Map.of("status","paused")).size());
        // The winning status write queues and approves one request, advancing the board twice.
        assertEquals(version+2,state.revision());
        assertEquals(1,db.queryForObject("select count(*) from panel_history where operation='update_job_status'",Integer.class));
        assertNotNull(panel.board((Long)board.get("revision")));
    }

    @Test void noSilentThousandIdLimit() {
        db.update("insert into jobs(title,plan,status,created_at,updated_at) select 'j','p','planned',now(),now() from generate_series(1,1005)");
        var ids=db.queryForList("select id from jobs order by id desc",Long.class);
        assertEquals(1005,ids.size());
        assertEquals(ids,((List<?>)panel.board(null).get("jobs")).stream().map(j->((Job)j).getId()).toList());
    }

    @Test void backlogStopsExecution() throws Exception {
        long id=apply("create_job",Map.of("projectId",1,"title","Active","plan","Example","status","inprogress"));
        assertTrue(allowed(1,id));
        panel.ownerAction(1,id,state.revision(),"update_job_status",mapper.createObjectNode().put("status","backlog"));
        assertFalse(allowed(1,id));
    }

    @Test void backlogRoundTrip() throws Exception {
        db.execute("alter table jobs drop constraint if exists jobs_status_check");
        db.execute("alter table jobs add constraint jobs_status_check check(status in ('planned','paused','running','blocked','done'))");
        statusMigration.run(null);
        long id=apply("create_job",Map.of("title","Later","plan","Keep this"));
        apply("add_blocker",Map.of("id",id,"text","Waiting"));
        var notes=call("list_jobs",Map.of()).at("/0/notes");
        apply("update_job_status",Map.of("id",id,"status","backlog"));
        var saved=call("list_jobs",Map.of("status","backlog")).get(0);
        assertEquals(id,saved.path("id").asLong());
        assertEquals(notes,saved.path("notes"));
        assertEquals("Keep this",saved.path("plan").asText());
        apply("update_job_status",Map.of("id",id,"status","planned"));
        assertEquals(0,call("list_jobs",Map.of("status","backlog")).size());
        undo();
        assertEquals(id,call("list_jobs",Map.of("status","backlog")).at("/0/id").asLong());
    }

    @Autowired StatusMigration statusMigration;
    @Test void pauseUpgradesExistingBoardAndPersistsAcrossUndo() throws Exception {
        db.execute("alter table jobs drop constraint if exists jobs_status_check");
        db.execute("alter table jobs add constraint jobs_status_check check(status in ('planned','running','blocked','done'))");
        statusMigration.run(null);
        statusMigration.run(null);
        long id=apply("create_job",Map.of("title","Break","plan","Wait","status","paused"));
        assertEquals(id,call("list_jobs",Map.of("status","paused")).at("/0/id").asLong());
        apply("update_job_status",Map.of("id",id,"status","inprogress"));
        undo();
        assertEquals("paused",call("list_jobs",Map.of()).at("/0/status").asText());
        apply("delete_job",Map.of("id",id));
        undo();
        assertEquals("paused",call("list_jobs",Map.of()).at("/0/status").asText());
    }

    @Test void blockedUpgradeAndOwnerActions() throws Exception {
        long id=create();
        db.execute("alter table jobs drop constraint if exists jobs_status_check");
        db.execute("alter table jobs add constraint jobs_status_check check(status in ('planned','running','done'))");
        statusMigration.run(null);
        statusMigration.run(null);
        apply("add_blocker",Map.of("id",id,"text","Needs file"));
        long revision=state.revision();
        var fields=mapper.createObjectNode().put("status","blocked");
        panel.ownerAction(1,id,revision,"update_job_status",fields);
        assertEquals(id,call("list_jobs",Map.of("status","blocked")).at("/0/id").asLong());
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
            ()->panel.ownerAction(1,id,revision,"update_job_status",fields));
        undo();
        assertEquals("planned",call("list_jobs",Map.of()).at("/0/status").asText());
    }

    @Test void lastApprovedOutcomeWinsAndUndoPreservesResolution() throws Exception {
        long id=create();
        apply("add_blocker",Map.of("id",id,"text","Missing file"));
        String ref=call("list_jobs",Map.of()).at("/0/notes/0/id").asText();
        apply("add_workaround",Map.of("id",id,"blockerId",ref,"text","Use memory","outcome","successful"));
        String attempt=call("list_jobs",Map.of()).at("/0/notes/1/id").asText();
        long resolve=propose("resolve_blocker",Map.of("id",id,"blockerId",ref,"resolution","File restored"));
        long correct=propose("update_workaround",Map.of("id",id,"workaroundId",attempt,"outcome","partial"));
        long competing=propose("update_workaround",Map.of("id",id,"workaroundId",attempt,"outcome","failed"));
        assertEquals(200,browser("requests/"+resolve+"/approve"));
        var resolved=call("list_jobs",Map.of()).at("/0/notes/0");
        assertTrue(resolved.has("resolvedAt"));
        assertEquals(200,browser("requests/"+correct+"/approve"));

        assertEquals(409,browser("requests/"+correct+"/approve"));
        var notes=call("list_jobs",Map.of()).at("/0/notes");
        assertEquals(resolved,notes.get(0));
        assertEquals("partial",notes.at("/1/outcome").asText());
        assertEquals("successful",notes.at("/1/previousOutcomes/0").asText());
        assertEquals(200,browser("requests/"+competing+"/approve"));
        assertEquals("failed",call("list_jobs",Map.of()).at("/0/notes/1/outcome").asText());
        undo();
        var restored=call("list_jobs",Map.of()).at("/0/notes");
        assertEquals(resolved,restored.get(0));
        assertEquals("partial",restored.at("/1/outcome").asText());
    }

    @Test void lastApprovalWinsEvenWhenSubmittedFirst() throws Exception {
        long job=create();
        apply("add_blocker",Map.of("id",job,"text","Initial blocker"));
        long first=propose("update_job_status",Map.of("id",job,"status","blocked"));
        long delete=propose("delete_job",Map.of("id",job));
        apply("update_job_status",Map.of("id",job,"status","inprogress"));
        assertEquals(200,browser("requests/"+first+"/approve"));
        assertEquals("blocked",call("list_jobs",Map.of()).at("/0/status").asText());
        assertEquals(409,browser("requests/"+delete+"/approve"));
        apply("add_blocker",Map.of("id",job,"text","Missing file"));
        var ref=call("list_jobs",Map.of()).at("/0/notes/1/id").asText();
        long attempt=propose("add_workaround",Map.of("id",job,"blockerId",ref,"text","Try","outcome","partial"));
        undo();
        assertEquals(409,browser("requests/"+attempt+"/approve"));
        assertEquals(1,call("list_jobs",Map.of()).at("/0/notes").size());
    }

    @Test void repairKeepsNotesIsAuditedAndRunsOnlyOnce() throws Exception {
        long id=create();
        apply("add_blocker",Map.of("id",id,"text","Missing file"));
        String ref=call("list_jobs",Map.of()).at("/0/notes/0/id").asText();
        apply("resolve_blocker",Map.of("id",id,"blockerId",ref,"resolution","Fixed"));
        var notes=call("list_jobs",Map.of()).at("/0/notes");
        db.update("update jobs set status='blocked' where id=?",id);
        statusMigration.run(null);
        long revision=state.revision();
        statusMigration.run(null);
        assertEquals(revision,state.revision());
        assertEquals("inprogress",call("list_jobs",Map.of()).at("/0/status").asText());
        assertEquals(notes,call("list_jobs",Map.of()).at("/0/notes"));
        assertEquals("return_to_progress",panel.history(null,1L).getFirst().get("operation"));
        assertEquals(false,panel.history(null,1L).getFirst().get("canUndo"));
    }

    private Map<String,Object> doneRequest(long job) {
        return Map.of("id",job,"status","done","gaps",List.of(),"verify","Synthetic check","discoveries","None");
    }

    @org.springframework.beans.factory.annotation.Autowired GapService gapService;
    @Test void appliedGapReceiptsDistinguishRequestAndGapIds()throws Exception{
        long job=activeFixture();
        var add=Map.of("id",job,"text","Review two rows","importance","high","reason","other","evidence","rows.csv");
        var pending=call("add_gap",add);
        long request=pending.get("requestId").asLong();
        assertFalse(pending.has("gapId"));
        assertFalse(call("get_request",Map.of("id",request)).has("gapId"));
        assertEquals(200,browser("requests/"+request+"/approve"));
        var manual=call("get_request",Map.of("id",request));
        var first=call("list_gaps",Map.of("id",job)).get(0).get("id");
        assertEquals(first,manual.get("gapId"),manual.toString());
        assertEquals(request,manual.get("id").asLong());
        long rejected=propose("add_gap",add);
        assertEquals(200,browser("requests/"+rejected+"/reject"));
        assertFalse(call("get_request",Map.of("id",rejected)).has("gapId"));
        panel.permissions(1,panel.permissionRevision(1),List.of("add_gap"));
        var automatic=call("add_gap",add);
        var second=call("list_gaps",Map.of("id",job)).get(1).get("id");
        assertNotEquals(first,second);
        assertEquals(second,automatic.get("gapId"));
        assertEquals(second,call("get_request",Map.of("id",automatic.get("requestId"))).get("gapId"));
        assertEquals(first,call("get_request",Map.of("id",request)).get("gapId"));
        assertEquals(automatic.get("id"),automatic.get("requestId"));
        assertEquals(job,automatic.get("jobId").asLong());
    }

    @Test void gapListErrorsShowOpenIdsAndRejectDuplicatesWithoutWriting()throws Exception{
        long job=activeFixture(),first=openGap(job),second=openGap(job);
        var before=gaps.state(1,job);
        var args=mapper.createObjectNode().put("projectId",1).put("id",job).put("percent",50)
            .put("reason","Two rows").put("counted","1/2");
        for(var ids:List.of(List.of(Long.MAX_VALUE),List.of(first,first),List.of(first),List.of("private text"))){
            args.set("gaps",mapper.valueToTree(ids));
            String error=rawCall("set_job_progress",args,true).asText();
            assertTrue(error.contains("Open gap IDs: ["+first+", "+second+"]"),error);
            assertFalse(error.contains("private text"));
            assertEquals(before,gaps.state(1,job));
        }
        args.putArray("gaps").add(second).add(first);
        apply("set_job_progress",args);
        assertEquals(50,gaps.state(1,job).path("percent").asInt());
    }

    @Test void activityMilestoneNamesTheDisallowedFieldAndKeepsRevisionGuard()throws Exception{
        long job=activeFixture();
        var a=report(job).put("kind","milestone").put("completed","Checked inputs").put("evidence","2 files")
            .put("action","read");
        var stale=report(job);
        String error=rawCall(JobActivity.REPORT,a,true).asText();
        assertTrue(error.contains("action") && error.contains("milestone"),error);
        a.remove("action");
        assertEquals("approved",call(JobActivity.REPORT,a).path("status").asText());
        assertTrue(rawCall(JobActivity.REPORT,stale,true).asText().contains("Outdated activity. Read get_job_activity"));
    }

    @Test void panelHookDistinguishesOutageInvalidScopeAndPause(@org.springframework.boot.test.web.server.LocalServerPort int port)throws Exception{
        long active=activeFixture(),paused=apply("create_job",Map.of("title","Paused","plan","Wait","status","paused"));
        var process=new ProcessBuilder("node","../tests/hook-errors.mjs",String.valueOf(port),String.valueOf(active),String.valueOf(paused))
            .redirectErrorStream(true).start();
        if(!process.waitFor(30,TimeUnit.SECONDS)){
            process.destroyForcibly();
            fail("Hook error fixture timed out");
        }
        String result=new String(process.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0,process.exitValue(),result);
        System.out.println(result);
    }

    @Test void gapRollbackKeepsData() throws Exception {
        long job=create();
        apply("add_gap",Map.of("id",job,"text","Check","importance","low","reason","other","evidence","test.csv"));
        try {
            gapService.enabled=false;
            assertFalse(panel.board(null).containsKey("progress"));
            assertFalse(call("get_governance",Map.of()).has("gapRule"));
            apply("update_job_status",Map.of("id",job,"status","done","verify","test","discoveries","None"));
        } finally {gapService.enabled=true;}
        assertEquals(1,call("list_gaps",Map.of("id",job)).size());
    }

    @Test void manualDoneIncludesCurrentGapsWithoutPriorModelDeclaration() throws Exception {
        long job=create();
        assertTrue(call("list_jobs",Map.of()).at("/0/progress/estimate").isNull());
        panel.ownerAction(1,job,state.revision(),"update_job_status",mapper.valueToTree(Map.of("status","done")));
        assertEquals("done",call("list_jobs",Map.of()).at("/0/status").asText());
        panel.ownerAction(1,job,state.revision(),"update_job_status",mapper.valueToTree(Map.of("status","inprogress")));
        apply("add_gap",Map.of("id",job,"text","One missing unit","importance","low","reason","other","evidence","test.csv"));
        var gap=call("list_gaps",Map.of("id",job)).get(0);
        panel.gapAction(mapper.valueToTree(Map.of("projectId",1,"revision",state.revision(),"action","weights","low",0,"medium",3,"high",8)));
        apply("set_job_progress",Map.of("id",job,"percent",100,"reason","Planned checks passed","counted","3 checks"));
        assertThrows(IllegalArgumentException.class,()->panel.propose("update_job_status",mapper.valueToTree(doneRequest(job)),"test"));
        panel.ownerAction(1,job,state.revision(),"update_job_status",mapper.valueToTree(Map.of("status","done")));
        assertEquals(99,call("list_jobs",Map.of()).at("/0/progress/estimate").asInt());
        assertEquals(gap,call("list_gaps",Map.of("id",job,"status","open")).get(0));
        assertEquals(403,mvc.perform(post("/api/gaps").header("Origin","https://example.org").header("X-Panel-Action","panel").contentType("application/json").content("{}")).andReturn().getResponse().getStatus());
    }

    @Test void gapLifecycle() throws Exception {
        long job=create();
        long stale=propose("update_job_status",doneRequest(job));
        apply("set_job_progress",Map.of("id",job,"percent",95,"counted","19 of 20","reason","fixture"));
        apply("add_gap",Map.of("id",job,"text","Missing rows","importance","high","reason","needs login","evidence","test.csv","measured","19/20"));
        assertEquals(400,browser("requests/"+stale+"/approve"));
        assertEquals(200,browser("requests/"+stale+"/reject"));
        var gap=call("list_gaps",Map.of("id",job,"status","open")).get(0);
        assertEquals(85,call("list_jobs",Map.of()).at("/0/progress/estimate").asInt());
        rawCall("decide_gap",Map.of("projectId",1,"id",job,"decision","accepted"),true);
        assertThrows(IllegalArgumentException.class,()->panel.propose("update_job_status",mapper.valueToTree(doneRequest(job)),"test"));
        panel.gapAction(mapper.valueToTree(Map.of("projectId",1,"revision",state.revision(),"action","weights","low",0,"medium",2,"high",8)));
        assertEquals(87,call("list_jobs",Map.of()).at("/0/progress/estimate").asInt());
        panel.gapAction(mapper.valueToTree(Map.of("projectId",1,"revision",state.revision(),"id",job,"action","decide_gap","gapId",gap.get("id"),"decision","moved","reason","Follow up")));
        var moved=call("list_gaps",Map.of("status","moved")).get(0);
        assertEquals(call("list_jobs",Map.of()).at("/0/id"),moved.get("linkedJobId"));
        assertEquals("Owner",moved.path("decidedBy").asText());
        assertFalse(moved.has("decisionReview"));
        assertEquals(95,call("list_jobs",Map.of()).at("/1/progress/estimate").asInt());
        apply("add_job_note",Map.of("id",job,"kind","discovery","text","GAP: missing test"));
        var note=call("list_jobs",Map.of()).at("/1/notes/0/id").asText();
        panel.gapAction(mapper.valueToTree(Map.of("projectId",1,"revision",state.revision(),"id",job,"action","import","sourceNote",note)));
        assertEquals(1,call("list_gaps",Map.of("status","open")).size());
        panel.switchTo(1L,null,"Other");
        assertTrue(call("list_gaps",Map.of()).isEmpty());
    }

    private long openGap(long job)throws Exception{
        apply("add_gap",Map.of("id",job,"text","Missing rows","importance","high","reason","other","evidence","original.csv"));
        var items=call("list_gaps",Map.of("id",job,"status","open"));
        return items.get(items.size()-1).get("id").longValue();
    }
    private ObjectNode gapRequest(long job){
        return mapper.createObjectNode().put("projectId",1).put("id",job).put("model","Fixture model")
            .put("reason","Checked the source").put("evidence","rows.csv: 20 of 20");
    }
    private ObjectNode gapDecision(long job,long gap,String decision){
        return gapRequest(job).put("gapId",gap).put("decision",decision);
    }
    private List<String> allBoardActions(){
        return ((List<?>)panel.board(null).get("actionOptions")).stream().map(Object::toString).toList();
    }
    private JsonNode gapReceipt(String op,ObjectNode args,boolean auto)throws Exception{
        long job=args.path("id").asLong();
        var before=gaps.state(1,job);
        var result=call(op,args);
        long request=result.get("requestId").asLong();
        assertEquals(auto?"approved":"pending",result.get("status").asText());
        if(!auto){
            assertEquals(before,gaps.state(1,job));
            var pending=mapper.valueToTree(panel.board(null)).at("/pending/0");
            assertEquals(request,pending.path("id").asLong());
            assertTrue(pending.path("actor").asText().startsWith("Codex-test · "));
            for(String field:List.of("model","evidence","reason"))assertEquals(args.get(field),pending.path("args").get(field));
            assertEquals(200,browser("requests/"+request+"/approve?projectId=1"));
        }
        var receipt=call("get_request",Map.of("id",request));
        assertEquals("approved",receipt.path("state").asText());
        assertEquals(job,receipt.path("jobId").asLong());
        assertTrue(receipt.path("gapId").asLong()>0);
        if(auto)for(String key:List.of("gapId","decision","linkedJobId","sourceNote"))assertEquals(receipt.get(key),result.get(key));
        assertEquals(409,browser("requests/"+request+"/approve?projectId=1"));
        return receipt;
    }

    @Test void modelGapDecisionsUseAutoIndependentlyOfBoardActions()throws Exception{
        for(boolean auto:List.of(false,true)){
            for(String decision:List.of("resolved","accepted","dropped")){
                panel.permissions(1,panel.permissionRevision(1),List.of(),false);
                long job=create(),gap=openGap(job);
                apply("set_job_progress",Map.of("id",job,"percent",100,"reason","Fixtures","counted","20 rows","gaps",List.of(gap)));
                panel.ownerAction(1,job,state.revision(),"update_job_status",mapper.createObjectNode().put("status","done"));
                assertEquals(90,gaps.state(1,job).get("estimate").asInt());
                panel.permissions(1,panel.permissionRevision(1),auto?List.of():allBoardActions(),auto);
                var args=gapDecision(job,gap,decision);
                var receipt=gapReceipt("decide_gap",args,auto);
                assertEquals(decision,receipt.get("decision").asText());
                var item=call("list_gaps",Map.of("id",job,"status",decision)).get(0);
                assertEquals(item,call("list_gaps",Map.of("id",job,"status","closed")).get(0));
                assertEquals("original.csv",item.path("evidence").asText());
                assertEquals(args.get("evidence"),item.get("decisionEvidence"));
                assertEquals(args.get("reason"),item.get("decisionReason"));
                assertTrue(item.hasNonNull("decidedAt"));
                assertEquals(args.get("model"),item.at("/decisionReview/model"));
                assertEquals(auto?"automatic":"review",item.at("/decisionReview/mode").asText());
                assertEquals(receipt.get("id"),item.at("/decisionReview/requestId"));
                assertEquals(item.get("decidedBy"),item.at("/decisionReview/client"));
                assertTrue(item.path("decidedBy").asText().startsWith("Codex-test · "));
                assertFalse(item.toString().contains(session));
                var after=gaps.state(1,job);
                assertEquals(0,after.get("open").asInt());
                assertEquals(100,after.get("estimate").asInt());
                assertFalse(after.has("reported"));
                assertEquals(90,after.at("/history/2/previous").asInt());
                assertEquals(item.get("decidedBy"),after.at("/history/2/actor"));
                assertEquals("done",activity(job).get("status").asText());
                assertFalse(allowed(1,job));
                rawCall("decide_gap",args,true);
                assertEquals(after,gaps.state(1,job));
            }
        }
    }

    @Test void linkedGapCreatesOnePlannedJobThenModelCanStartIt()throws Exception{
        for(boolean auto:List.of(false,true)){
            panel.permissions(1,panel.permissionRevision(1),List.of(),false);
            long job=activeFixture(),gap=openGap(job);
            int before=call("list_jobs",Map.of()).size();
            panel.permissions(1,panel.permissionRevision(1),auto?List.of():allBoardActions(),auto);
            var args=gapDecision(job,gap,"moved");
            var receipt=gapReceipt("decide_gap",args,auto);
            long linked=receipt.get("linkedJobId").asLong();
            assertNotEquals(job,linked);
            assertEquals(linked,call("list_gaps",Map.of("id",job,"status","moved")).at("/0/linkedJobId").asLong());
            rawCall("decide_gap",args,true);
            assertEquals(before+1,call("list_jobs",Map.of()).size());
            assertTrue(allowed(1,job));
            assertFalse(allowed(1,linked));
            var created=activity(linked);
            assertEquals("planned",created.get("status").asText());
            assertTrue(created.get("title").asText().contains("Gap #"+gap+" from job #"+job));
            for(String s:List.of("Missing rows","original.csv","Checked the source","rows.csv: 20 of 20"))
                assertTrue(created.get("plan").asText().contains(s));
            var start=call("update_job_status",Map.of("projectId",1,"id",linked,"status","inprogress"));
            assertEquals(auto?"approved":"pending",start.get("status").asText());
            assertEquals(auto,allowed(1,linked));
            if(!auto)assertEquals(200,browser("requests/"+start.get("requestId").asLong()+"/approve?projectId=1"));
            assertTrue(allowed(1,linked));
            assertEquals("inprogress",activity(linked).get("status").asText());
            assertEquals(receipt,call("get_request",Map.of("id",receipt.get("id"))));
        }
    }

    @Test void gapImportsKeepSourceAndIndependentDecisionAudit()throws Exception{
        for(boolean auto:List.of(false,true)){
            panel.permissions(1,panel.permissionRevision(1),List.of(),false);
            long job=create();
            apply("add_job_note",Map.of("id",job,"kind","discovery","text","GAP: missing invoice"));
            var note=call("list_jobs",Map.of()).at("/0/notes/0");
            var args=gapRequest(job).put("sourceNote",note.path("id").asText());
            panel.permissions(1,panel.permissionRevision(1),auto?List.of():allBoardActions(),auto);
            var receipt=gapReceipt("import_gap",args,auto);
            long gap=receipt.get("gapId").asLong();
            assertEquals(note.get("id"),receipt.get("sourceNote"));
            assertEquals(note,call("list_jobs",Map.of()).at("/0/notes/0"));
            var item=call("list_gaps",Map.of("id",job,"status","open")).get(0);
            assertEquals(gap,item.get("id").asLong());
            assertEquals("missing invoice",item.get("text").asText());
            assertEquals("other",item.get("reason").asText());
            assertEquals("medium",item.get("importance").asText());
            assertEquals(5,gaps.state(1,job).get("penalty").asInt());
            assertTrue(gaps.state(1,job).get("estimate").isNull());
            assertEquals(receipt.get("id"),item.at("/importReview/requestId"));
            assertEquals(auto?"automatic":"review",item.at("/importReview/mode").asText());
            for(String key:List.of("model","reason","evidence"))assertEquals(args.get(key),item.path("importReview").get(key));
            rawCall("import_gap",args,true);
            gapReceipt("decide_gap",gapDecision(job,gap,"resolved").put("model","Second model"),auto);
            var closed=call("list_gaps",Map.of("id",job,"status","resolved")).get(0);
            assertEquals(item.get("importReview"),closed.get("importReview"));
            assertEquals("Second model",closed.at("/decisionReview/model").asText());
            rawCall("import_gap",args,true);
            assertEquals(1,call("list_gaps",Map.of("id",job)).size());
        }
    }

    @Test void modelGapReviewStaysPendingAcrossToggleAndOwnerCanSupersedeIt()throws Exception{
        long job=create(),gap=openGap(job),second=openGap(job);
        var args=gapDecision(job,gap,"moved");
        long pending=propose("decide_gap",args);
        long other=propose("decide_gap",gapDecision(job,second,"resolved"));
        panel.permissions(1,panel.permissionRevision(1),allBoardActions(),true);
        assertEquals("pending",panel.request(pending).get("state"));
        assertTrue(rawCall("decide_gap",args.deepCopy().put("decision","accepted"),true).asText().contains("#"+pending));
        assertEquals(1,call("list_jobs",Map.of()).size());
        assertEquals(2,call("list_gaps",Map.of("status","open")).size());
        panel.gapAction(mapper.valueToTree(Map.of("projectId",1,"revision",state.revision(),"id",job,"action","decide_gap",
            "gapId",gap,"decision","resolved","reason","Owner verified","evidence","checked.csv")));
        assertEquals("rejected",panel.request(pending).get("state"));
        assertEquals("pending",panel.request(other).get("state"));
        assertEquals(409,browser("requests/"+pending+"/approve"));
        assertEquals(200,browser("requests/"+other+"/reject"));
        assertEquals("rejected",panel.request(other).get("state"));
        assertEquals(1,call("list_jobs",Map.of()).size());
        var owner=call("list_gaps",Map.of("status","resolved")).get(0);
        assertEquals("Owner",owner.path("decidedBy").asText());
        assertEquals("checked.csv",owner.path("decisionEvidence").asText());
        assertFalse(owner.has("decisionReview"));
        assertEquals(second,call("list_gaps",Map.of("status","open")).at("/0/id").asLong());
    }

    @Test void gapProposalsFailClosedOnStaleNotesPlansAndArchiveTransitions()throws Exception{
        long job=create();
        apply("add_job_note",Map.of("id",job,"kind","discovery","text","GAP: rows"));
        var args=gapRequest(job).put("sourceNote",call("list_jobs",Map.of()).at("/0/notes/0/id").asText());
        long pending=propose("import_gap",args);
        rawCall("import_gap",args,true);
        long done=propose("update_job_status",doneRequest(job));
        assertEquals(409,browser("requests/"+done+"/approve"));
        assertEquals(200,browser("requests/"+done+"/reject"));
        undo();
        assertEquals(409,browser("requests/"+pending+"/approve"));
        assertEquals(200,browser("requests/"+pending+"/reject"));
        rawCall("import_gap",args,true);
        assertTrue(call("list_gaps",Map.of()).isEmpty());
        long gap=openGap(job);
        var move=gapDecision(job,gap,"moved");
        long request=propose("decide_gap",move);
        apply("edit_job",Map.of("id",job,"plan","Changed scope","planRevision",activity(job).path("planRevision").asLong()));
        assertEquals(409,browser("requests/"+request+"/approve"));
        assertEquals(1,call("list_jobs",Map.of()).size());
        panel.ownerAction(1,job,state.revision(),"archive_job",mapper.createObjectNode());
        assertEquals("rejected",panel.request(request).get("state"));
        panel.permissions(1,panel.permissionRevision(1),List.of(),true);
        gapReceipt("decide_gap",gapDecision(job,gap,"accepted"),true);
        assertTrue(activity(job).path("archived").asBoolean());
        assertFalse(allowed(1,job));
        rawCall("update_job_status",Map.of("id",job,"projectId",1,"status","inprogress"),true);
    }

    @Test void gapInputsCannotChangeJobOrPermissionsOrChooseAnotherProject()throws Exception{
        long job=create(),gap=openGap(job),otherJob=create();
        var args=gapDecision(job,gap,"moved");
        assertTrue(Collections.disjoint(allBoardActions(),GapService.AUTO_ACTIONS));
        for(String op:GapService.AUTO_ACTIONS)
            assertThrows(IllegalArgumentException.class,()->panel.permissions(1,panel.permissionRevision(1),List.of(op)));
        panel.permissions(1,panel.permissionRevision(1),List.of(),true);
        panel.switchTo(1L,null,"Other");
        long other=state.active(),foreign=create(),foreignGap=openGap(foreign);
        long before=state.revision();
        for(String key:List.of("projectId","id","gapId","decision","model","reason","evidence")){
            var incomplete=args.deepCopy();incomplete.remove(key);
            rawCall("decide_gap",incomplete,true);
            rawCall("decide_gap",args.deepCopy().put(key,"  "),true);
        }
        for(String key:List.of("status","title","plan","actor","mode","linkedJobId","session","result"))
            rawCall("decide_gap",args.deepCopy().put(key,"inprogress"),true);
        rawCall("decide_gap",args.deepCopy().put("decision","weights"),true);
        rawCall("decide_gap",args.deepCopy().put("evidence","x".repeat(4001)),true);
        rawCall("decide_gap",args.deepCopy().put("model","fake\nOwner"),true);
        rawCall("decide_gap",args.deepCopy().put("id",otherJob),true);
        rawCall("decide_gap",args.deepCopy().put("projectId",other),true);
        rawCall("decide_gap",args.deepCopy().put("gapId",foreignGap),true);
        rawCall("import_gap",gapRequest(job).put("sourceNote","404"),true);
        rawCall("gap_weights",Map.of("projectId",1),true);
        assertThrows(IllegalArgumentException.class,()->panel.propose("decide_gap",args,"MCP · unknown client"));
        assertEquals(before,state.revision());
        var result=call("decide_gap",args);
        assertEquals("approved",result.path("status").asText());
        assertEquals(1,result.path("projectId").asLong());
        assertEquals(3,call("list_jobs",Map.of("projectId",1)).size());
        assertEquals(other,state.active());
        assertEquals(1,call("list_jobs",Map.of()).size());
        long request=propose("decide_gap",gapDecision(foreign,foreignGap,"dropped").put("projectId",other));
        assertEquals(409,browser("requests/"+request+"/approve?projectId=1"));
        assertEquals(200,browser("requests/"+request+"/approve?projectId="+other));
        assertEquals(1,call("list_gaps",Map.of("status","dropped")).size());
    }

    @Test void simultaneousGapConversionsCreateOnlyOneLinkedJob()throws Exception{
        long job=create(),gap=openGap(job);
        panel.permissions(1,panel.permissionRevision(1),List.of(),true);
        var args=gapDecision(job,gap,"moved");
        var ready=new CyclicBarrier(2);
        try(var pool=Executors.newFixedThreadPool(2)){
            Callable<Boolean> task=()->{
                ready.await(5,TimeUnit.SECONDS);
                try{return panel.propose("decide_gap",args,"Test · 1234abcd").containsKey("linkedJobId");}
                catch(IllegalArgumentException stale){assertTrue(stale.getMessage().contains("already decided"));return false;}
            };
            var first=pool.submit(task);var second=pool.submit(task);
            assertNotEquals(first.get(15,TimeUnit.SECONDS),second.get(15,TimeUnit.SECONDS));
        }
        assertEquals(2,call("list_jobs",Map.of()).size());
        assertEquals(1,call("list_gaps",Map.of("status","moved")).size());
        assertEquals(1,db.queryForObject("select count(*) from panel_requests where operation='decide_gap'",Integer.class));
        assertEquals(0,db.queryForObject("select count(*) from panel_execution",Integer.class));
    }

    @Test void modelGapToolsRequireEvidenceAndRespectFeatureFlag()throws Exception{
        long job=create(),gap=openGap(job);
        var args=gapDecision(job,gap,"resolved");
        long request=propose("decide_gap",args);
        try{
            for(boolean enabled:List.of(true,false)){
                gaps.enabled=enabled;
                var response=mvc.perform(post("/mcp").header("Mcp-Session-Id",session).contentType("application/json")
                    .content("{\"method\":\"tools/list\",\"id\":1}")).andReturn().getResponse();
                var tools=mapper.readTree(response.getContentAsByteArray()).at("/result/tools");
                var found=new HashSet<String>();
                for(var tool:tools)if(GapService.AUTO_ACTIONS.contains(tool.get("name").asText())){
                    String name=tool.get("name").asText();found.add(name);
                    assertTrue(tool.get("description").asText().contains("Auto off"));
                    assertFalse(tool.at("/inputSchema/additionalProperties").asBoolean(true));
                    var required=new HashSet<String>();tool.at("/inputSchema/required").forEach(k->required.add(k.asText()));
                    assertTrue(required.containsAll(Set.of("projectId","id","model","reason","evidence")));
                    assertTrue(name.equals("decide_gap")?required.containsAll(Set.of("gapId","decision")):required.contains("sourceNote"));
                }
                assertEquals(enabled?GapService.AUTO_ACTIONS:Set.of(),found);
            }
            assertEquals(409,browser("requests/"+request+"/approve"));
            rawCall("decide_gap",args,true);
            rawCall("import_gap",gapRequest(job).put("sourceNote","1"),true);
        }finally{gaps.enabled=true;}
        assertEquals(1,call("list_gaps",Map.of("status","open")).size());
        assertEquals(200,browser("requests/"+request+"/approve"));
    }

    @Test void doneRequiresCoverageForEachBlocker() throws Exception {
        long job=create();
        var done=mapper.valueToTree(doneRequest(job));
        apply("add_blocker",Map.of("id",job,"text","First"));
        String first=call("list_jobs",Map.of()).at("/0/notes/0/id").asText();
        assertThrows(IllegalArgumentException.class,()->panel.ownerAction(1,job,state.revision(),"update_job_status",done));
        apply("add_workaround",Map.of("id",job,"blockerId",first,"outcome","partial","text","Fallback"));
        apply("add_blocker",Map.of("id",job,"text","Second"));
        String second=call("list_jobs",Map.of()).at("/0/notes/2/id").asText();
        apply("add_workaround",Map.of("id",job,"blockerId",second,"outcome","failed","text","Not enough"));
        panel.permissions(1,panel.permissionRevision(1),List.of("update_job_status"));
        var failure=assertThrows(IllegalArgumentException.class,()->panel.propose("update_job_status",done,"test"));
        assertTrue(failure.getMessage().contains(second));
        assertEquals("planned",call("list_jobs",Map.of()).at("/0/status").asText());
        apply("add_workaround",Map.of("id",job,"blockerId",second,"outcome","successful","text","Other solution"));
        assertEquals("approved",call("update_job_status",done).path("status").asText());
        var result=call("list_jobs",Map.of()).get(0);
        assertEquals("done",result.get("status").asText());
        assertFalse(result.at("/notes/0").has("resolvedAt"));
        assertFalse(result.at("/notes/2").has("resolvedAt"));
        assertEquals("failed",result.at("/notes/3/outcome").asText());
    }

    @Test void doneRechecksPendingApproval() throws Exception {
        long job=create();
        long pending=propose("update_job_status",doneRequest(job));
        apply("add_blocker",Map.of("id",job,"text","New evidence"));
        assertEquals(409,browser("requests/"+pending+"/approve"));
        assertEquals("pending",panel.request(pending).get("state"));
        var notes=call("list_jobs",Map.of()).at("/0/notes");
        assertEquals(1,notes.size());
        apply("resolve_blocker",Map.of("id",job,"blockerId",notes.at("/0/id").asText(),"resolution","Fixed"));
        assertEquals(200,browser("requests/"+pending+"/approve"));
        assertEquals("done",call("list_jobs",Map.of()).at("/0/status").asText());
    }

    @Test void startupRepairsOnlyInvalidCompletions() throws Exception {
        long job=create();
        apply("add_blocker",Map.of("id",job,"text","First"));
        db.update("update jobs set status='done' where id=?",job);
        panel.repairBlockedJobs();
        assertEquals("blocked",call("list_jobs",Map.of()).at("/0/status").asText());
        long event=latest();
        panel.repairBlockedJobs();
        assertEquals(event,latest());
        assertEquals(false,panel.history(null,1L).getFirst().get("canUndo"));
    }

    @Test void doneReopensIfLastWorkaroundFails() throws Exception {
        long job=create();
        apply("add_blocker",Map.of("id",job,"text","Missing"));
        String ref=call("list_jobs",Map.of()).at("/0/notes/0/id").asText();
        apply("add_workaround",Map.of("id",job,"text","Fallback","blockerId",ref,"outcome","partial"));
        String attempt=call("list_jobs",Map.of()).at("/0/notes/1/id").asText();
        apply("update_job_status",doneRequest(job));
        apply("update_workaround",Map.of("id",job,"workaroundId",attempt,"outcome","failed"));
        var reopened=call("list_jobs",Map.of()).get(0);
        assertEquals("blocked",reopened.path("status").asText());
        assertEquals("partial",reopened.at("/notes/1/previousOutcomes/0").asText());
        undo();
        assertEquals("done",call("list_jobs",Map.of()).at("/0/status").asText());
        apply("add_blocker",Map.of("id",job,"text","Another issue"));
        assertEquals("blocked",call("list_jobs",Map.of()).at("/0/status").asText());
    }

    @Test void blockedRequiresAnOpenBlocker() throws Exception {
        long id=apply("create_job",Map.of("title","Test","plan","Test","status","blocked"));
        assertEquals("inprogress",call("list_jobs",Map.of()).at("/0/status").asText());
        panel.ownerAction(1,id,state.revision(),"update_job_status",mapper.createObjectNode().put("status","blocked"));
        assertTrue(call("list_jobs",Map.of("status","blocked")).isEmpty());
        apply("update_job_status",Map.of("id",id,"status","blocked"));
        assertEquals("inprogress",call("list_jobs",Map.of()).at("/0/status").asText());
    }

    @Test void lastOpenBlockerControlsReturnAndUndo() throws Exception {
        long id=create();
        apply("add_blocker",Map.of("id",id,"text","Missing file"));
        apply("add_blocker",Map.of("id",id,"text","Access"));
        var n=call("list_jobs",Map.of()).at("/0/notes");
        String a=n.at("/0/id").asText(),b=n.at("/1/id").asText();
        apply("update_job_status",Map.of("id",id,"status","blocked"));
        apply("add_workaround",Map.of("id",id,"blockerId",a,"text","Sample","outcome","partial"));
        apply("resolve_blocker",Map.of("id",id,"blockerId",a,"resolution","File received"));
        var first=call("list_jobs",Map.of()).get(0);
        assertEquals("blocked",first.get("status").asText());
        assertFalse(first.at("/notes/1").has("resolvedAt"));
        apply("resolve_blocker",Map.of("id",id,"blockerId",b,"resolution","Direct fix"));
        var second=call("list_jobs",Map.of()).get(0);
        assertEquals("inprogress",second.get("status").asText());
        assertEquals(first.at("/notes/0"),second.at("/notes/0"));
        assertEquals("Direct fix",second.at("/notes/1/resolution").asText());
        assertEquals(a,second.at("/notes/2/blockerId").asText());
        undo();
        var restored=call("list_jobs",Map.of()).get(0);
        assertEquals("blocked",restored.get("status").asText());
        assertEquals(first.get("notes"),restored.get("notes"));
    }

    @Test void attemptsAndExplicitResolution() throws Exception {
        long other=create(),id=create();
        apply("add_blocker",Map.of("id",id,"text","First"));
        String ref=call("list_jobs",Map.of()).at("/0/notes/0/id").asText();
        for(long job:List.of(other,id))assertThrows(IllegalArgumentException.class,()->panel.propose("add_workaround",
            mapper.valueToTree(Map.of("id",job,"blockerId",ref,"text","test","outcome",job==id?"proposed":"failed")),"test"));
        apply("add_workaround",Map.of("id",id,"blockerId",ref,"text","try","outcome","failed"));
        var attempt=call("list_jobs",Map.of()).at("/0/notes/1");
        assertEquals("failed",attempt.path("outcome").asText());
        apply("update_workaround",Map.of("id",id,"workaroundId",attempt.get("id").asText(),"outcome","successful"));
        assertFalse(call("list_jobs",Map.of()).at("/0/notes/0").has("resolvedAt"));
        apply("resolve_blocker",Map.of("id",id,"blockerId",ref,"resolution","verified"));
        var notes=call("list_jobs",Map.of()).at("/0/notes");
        assertEquals("verified",notes.at("/0/resolution").asText());
        assertEquals("successful",notes.at("/1/outcome").asText());
        undo();
        assertFalse(call("list_jobs",Map.of()).at("/0/notes/0").has("resolvedAt"));
    }

    @Test void notesAndUndoPreserveJob() throws Exception {
        long job=create();
        assertThrows(IllegalArgumentException.class,()->panel.propose("add_job_note",
            mapper.valueToTree(Map.of("id",job,"kind","unfinished","text","legacy")),"test"));
        assertThrows(IllegalArgumentException.class,()->panel.propose("add_job_note",
            mapper.valueToTree(Map.of("id",job,"kind","missing","text","legacy")),"test"));
        for(String kind:List.of("blocker","discovery"))
            apply("add_job_note",Map.of("id",job,"kind",kind,"text","fixture"));
        var notes=call("list_jobs",Map.of()).at("/0/notes");
        assertEquals(2,notes.size());
        apply("add_job_note",Map.of("id",job,"kind","workaround","text","test","outcome","partial","blockerId",notes.get(0).get("id").asText()));
        assertEquals(3,call("list_jobs",Map.of()).at("/0/notes").size());
        undo();
        assertEquals(notes,call("list_jobs",Map.of()).at("/0/notes"));
    }

    @Autowired IdeaMigration migration;
    @Test void legacyGapCanBeResolvedWithoutDuplicateBlockers() throws Exception {
        long job=create();
        db.update("update jobs set notes=? where id=?",mapper.writeValueAsString(List.of(
            Map.of("kind","missing","id","85","text","legacy"),
            Map.of("kind","missing","id","93","text","evidence","createdAt","2026-12-17T00:59:08.384197300Z"),
            Map.of("kind","blocker","id","95","text","notification"))),job);
        var notes=call("list_jobs",Map.of()).at("/0/notes");
        assertEquals("blocker",notes.at("/0/kind").asText());
        assertEquals("discovery",notes.at("/1/kind").asText());
        assertEquals("95",notes.at("/1/blockerId").asText());
        apply("resolve_blocker",Map.of("id",job,"blockerId","85","resolution","verified"));
        assertTrue(call("list_jobs",Map.of()).at("/0/notes/0").has("resolvedAt"));
    }
    static final String FOLDERS="project/folder";
    com.fasterxml.jackson.databind.node.ObjectNode folderAction(String action,String name,long... projects) {
        var input=mapper.createObjectNode().put("projectId",state.active()).put("revision",state.revision())
            .put("action",action).put("name",name);
        var members=input.putArray("projectIds");
        for(long project:projects)members.add(project);
        return input;
    }
    JsonNode folders() {
        return mapper.valueToTree(panel.board(null)).path("folders");
    }
    void assertMembers(int index,long... ids) {
        assertArrayEquals(ids,mapper.convertValue(folders().get(index).get("projectIds"),long[].class));
    }
    long createFolder(String name,long... projects) throws Exception {
        assertEquals(200,owner(FOLDERS,folderAction("create",name,projects)));
        return db.queryForObject("select id from panel_project_folders where name=?",Long.class,name.strip());
    }
    com.fasterxml.jackson.databind.node.ObjectNode editFolder(long folder,String name,long... projects) {
        return folderAction("update",name,projects).put("folderId",folder)
            .put("confirmName",db.queryForObject("select name from panel_project_folders where id=?",String.class,folder));
    }
    @Test void folderUpgradePreservesExistingProjectsAndMembershipOnRestart() throws Exception {
        // Rehearse the upgrade on pre-folder rows in a separate, rollback-only test schema.
        try(var c=java.sql.DriverManager.getConnection(url,"paneltest","test-only");var st=c.createStatement()) {
            c.setAutoCommit(false);
            try {
                st.execute("create schema "+schema+"_upgrade");
                st.execute("set local search_path to "+schema+"_upgrade");
                st.execute("create table panel_projects(id bigserial primary key,name varchar(120) not null,selection_version bigint not null default 0,deleted_at timestamptz)");
                st.execute("insert into panel_projects(name,selection_version,deleted_at) values ('Main',42,null),('Removed',3,now())");
                st.execute("create table jobs(id bigint primary key,project_id bigint references panel_projects(id))");
                st.execute("insert into jobs values (9,1),(10,2)");
                var script=new org.springframework.core.io.ClassPathResource("schema.sql");
                org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(c,script);
                try(var rs=st.executeQuery("select count(*) from panel_projects where folder_id is null")) {
                    assertTrue(rs.next());
                    assertEquals(2,rs.getInt(1));
                }
                st.execute("insert into panel_project_folders(name) values ('Website')");
                st.execute("update panel_projects set folder_id=1");
                org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(c,script);
                try(var rs=st.executeQuery("""
                    select j.id,p.name,p.selection_version,p.deleted_at is not null,f.name from jobs j
                    join panel_projects p on p.id=j.project_id join panel_project_folders f on f.id=p.folder_id order by j.id
                    """)) {
                    for(int i=0;i<2;i++) {
                        assertTrue(rs.next());
                        assertEquals(9+i,rs.getLong(1));
                        assertEquals(i==0?"Main":"Removed",rs.getString(2));
                        assertEquals(i==0?42:3,rs.getLong(3));
                        assertEquals(i==1,rs.getBoolean(4));
                        assertEquals("Website",rs.getString(5));
                    }
                    assertFalse(rs.next());
                }
            } finally { c.rollback(); }
        }
    }

    @Test void folderGroupsReassignsAndUngroupsWithoutChangingProjectOrJobData() throws Exception {
        long job=create();
        apply("update_job_status",Map.of("id",job,"status","inprogress"));
        panel.addIdea(1L,"Keep this idea");
        long request=propose("edit_job",Map.of("id",job,"title","Ready for review"));
        panel.switchTo(1L,null,"QA");
        long qa=state.active(), other=create();
        panel.permissions(qa,panel.permissionRevision(qa),List.of("add_job_note"),true);
        panel.switchTo(qa,null,"Triage");
        long triage=state.active();
        panel.switchTo(triage,1L,null);
        var before=mapper.valueToTree(panel.board(null));
        var flat=call("list_projects",Map.of());
        var qaJobs=call("list_jobs",Map.of("projectId",qa));
        assertTrue(before.get("folders").isEmpty());
        long revision=state.revision();
        long site=createFolder("  Website  ",triage,qa,1);
        assertEquals(revision+1,state.revision());
        assertNotNull(panel.board(revision));
        assertNull(panel.board(revision+1));
        assertMembers(0,1,qa,triage);
        long second=createFolder("Archive",qa);
        assertEquals("Archive",folders().at("/0/name").asText());
        assertMembers(0,qa);
        assertMembers(1,1,triage);
        assertEquals(200,owner(FOLDERS,editFolder(site,"Website QA",qa,triage)));
        assertEquals(site,folders().at("/1/id").asLong());
        assertEquals("Website QA",folders().at("/1/name").asText());
        assertMembers(0);
        assertMembers(1,qa,triage);
        assertEquals(200,owner(FOLDERS,editFolder(site,"Site")));
        assertMembers(1);
        assertEquals(200,owner(FOLDERS,editFolder(second,"Archive",qa,1)));
        assertEquals(200,owner(FOLDERS,editFolder(second,"Archive").put("action","remove")));
        assertEquals(1,folders().size());
        assertEquals(0,db.queryForObject("select count(*) from panel_projects where folder_id is not null",Integer.class));
        assertEquals(flat,call("list_projects",Map.of()));
        assertEquals(qaJobs,call("list_jobs",Map.of("projectId",qa)));
        assertEquals(other,qaJobs.at("/0/id").asLong());
        var after=mapper.valueToTree(panel.board(null));
        before.fieldNames().forEachRemaining(field->{
            if(!Set.of("revision","folders").contains(field))assertEquals(before.get(field),after.get(field),field);
        });
        assertTrue(allowed(1,job));
        assertFalse(allowed(qa,job));
        assertTrue(db.queryForObject("select auto_mode from panel_projects where id=?",Boolean.class,qa));
        assertFalse(after.get("autoMode").asBoolean());
        assertEquals("pending",panel.request(request).get("state"));
        assertEquals(200,browser("requests/"+request+"/approve"));
        assertEquals("Ready for review",call("list_jobs",Map.of()).at("/0/title").asText());
    }

    @Test void folderGuardsNamesTargetsRequestsAndOwnerOnlyAccess() throws Exception {
        var input=folderAction("create","Site",1);
        assertEquals(400,mvc.perform(post("/api/"+FOLDERS).contentType("application/json")
            .content(mapper.writeValueAsBytes(input))).andReturn().getResponse().getStatus());
        for(String[] headers:List.of(new String[]{"http://localhost:5173","other"},new String[]{"https://example.invalid","panel"})) {
            assertEquals(403,mvc.perform(post("/api/"+FOLDERS).header("Origin",headers[0]).header("X-Panel-Action",headers[1])
                .contentType("application/json").content(mapper.writeValueAsBytes(input))).andReturn().getResponse().getStatus());
        }
        for(String action:List.of("create_folder","update_folder","remove_folder","manage_folder"))rawCall(action,input,true);
        assertEquals(400,owner(FOLDERS,input.deepCopy().put("action","delete_project")));
        for(String key:List.of("projectId","revision","action","name","projectIds")) {
            var partial=input.deepCopy();
            partial.remove(key);
            assertEquals(400,owner(FOLDERS,partial));
        }
        for(String invalid:List.of("  ","a\nb","x".repeat(121)))assertEquals(400,owner(FOLDERS,input.deepCopy().put("name",invalid)));
        assertEquals(400,owner(FOLDERS,input.deepCopy().put("folderId",1)));
        assertEquals(400,owner(FOLDERS,input.deepCopy().put("projectIds","1")));
        assertEquals(400,owner(FOLDERS,folderAction("create","Bad",1,1)));
        assertEquals(400,owner(FOLDERS,folderAction("create","Bad",0)));
        var fractional=input.deepCopy();
        fractional.putArray("projectIds").add(1.25);
        assertEquals(400,owner(FOLDERS,fractional));
        assertEquals(409,owner(FOLDERS,input.deepCopy().put("projectId",999)));
        assertTrue(folders().isEmpty());
        long id=createFolder("Website",1);
        assertEquals(409,owner(FOLDERS,input));
        assertEquals(400,owner(FOLDERS,folderAction("create"," website ")));
        long empty=createFolder("É".repeat(120));
        assertEquals(400,owner(FOLDERS,editFolder(empty,"WEBSITE")));
        assertEquals(409,owner(FOLDERS,editFolder(id,"New").put("confirmName","Unrelated")));
        assertEquals(409,owner(FOLDERS,editFolder(id,"New").put("folderId",empty)));
        assertEquals(409,owner(FOLDERS,editFolder(id,"New").put("folderId",Long.MAX_VALUE)));
        var stale=editFolder(id,"ignored").put("action","remove");
        assertEquals(200,owner(FOLDERS,editFolder(id,"WEBSITE",1)));
        assertEquals(409,owner(FOLDERS,stale));
        assertEquals(2,folders().size());
    }

    @Test void folderDeletionAndProjectRecoveryKeepJobsAndHandleHiddenMembers() throws Exception {
        panel.switchTo(1L,null,"QA");
        long qa=state.active(),job=create();
        long folder=createFolder("Site",qa,1);
        panel.manageProject(projectAction("delete",qa,"QA"));
        assertEquals(1,state.active());
        assertEquals(409,owner(FOLDERS,editFolder(folder,"Wrong",qa)));
        assertEquals(200,owner(FOLDERS,editFolder(folder,"Renamed")));
        assertMembers(0,qa);
        panel.manageProject(projectAction("restore",qa,"QA"));
        assertEquals(qa,state.active());
        assertEquals(job,call("list_jobs",Map.of()).at("/0/id").asLong());
        assertMembers(0,qa);
        panel.manageProject(projectAction("delete",qa,"QA"));
        assertEquals(200,owner(FOLDERS,editFolder(folder,"Renamed").put("action","remove")));
        assertTrue(folders().isEmpty());
        panel.manageProject(projectAction("restore",qa,"QA"));
        assertNull(db.queryForObject("select folder_id from panel_projects where id=?",Long.class,qa));
        assertEquals(job,call("list_jobs",Map.of()).at("/0/id").asLong());
    }

    @Test void folderInvalidMemberRollsBackEntireEditAndCreation() throws Exception {
        panel.switchTo(1L,null,"Other");
        long other=state.active();
        long site=createFolder("Site",1);
        createFolder("Existing",other);
        var before=folders();
        long revision=state.revision();
        assertEquals(409,owner(FOLDERS,editFolder(site,"Changed",other,Long.MAX_VALUE)));
        assertEquals(409,owner(FOLDERS,folderAction("create","Failed",1,Long.MAX_VALUE)));
        assertEquals(before,folders());
        assertEquals(revision,state.revision());
    }

    @Test void folderConcurrentSavesAndChangedProjectRejectStaleActions() throws Exception {
        long id=createFolder("Original",1);
        var first=editFolder(id,"First");
        var second=editFolder(id,"Second",1);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var responses=pool.invokeAll(List.<Callable<Integer>>of(()->owner(FOLDERS,first),()->owner(FOLDERS,second)));
            int a=responses.get(0).get(),b=responses.get(1).get();
            assertTrue(a==200 && b==409 || a==409 && b==200);
            assertEquals(a==200?"First":"Second",folders().at("/0/name").asText());
            assertEquals(a==200?"[]":"[1]",folders().at("/0/projectIds").toString());
        }
        var stale=editFolder(id,"Stale");
        panel.switchTo(1L,null,"QA");
        assertEquals(409,owner(FOLDERS,stale));
        // The original tab can edit after refreshing its revision, regardless of the default project.
        assertEquals(200,owner(FOLDERS,stale.put("revision",state.revision())));
        assertEquals("Stale",folders().at("/0/name").asText());
    }

    @Test void folderJobTransferInheritsTheDestinationWithoutChangingMembership() throws Exception {
        long job=create();
        panel.switchTo(1L,null,"QA");
        long qa=state.active();
        panel.switchTo(qa,1L,null);
        createFolder("A",1);
        createFolder("B",qa);
        var before=folders();
        assertEquals(200,owner("jobs/"+job+"/action",transferTo(qa)));
        assertTrue(call("list_jobs",Map.of()).isEmpty());
        var moved=call("list_jobs",Map.of("projectId",qa)).get(0);
        assertEquals(job,moved.get("id").asLong());
        assertEquals(qa,moved.get("projectId").asLong());
        assertEquals(before,folders());
    }

    @Test void projectOwnerControlsValidateNamesAndIdentity() throws Exception {
        String path="project/manage";
        var last=projectAction("delete",1,"Default Project");
        assertEquals(400,owner(path,last));
        assertEquals(400,mvc.perform(post("/api/"+path).contentType("application/json")
            .content(mapper.writeValueAsBytes(last))).andReturn().getResponse().getStatus());
        assertEquals(403,mvc.perform(post("/api/"+path).header("Origin","http://localhost:5173")
            .header("X-Panel-Action","other").contentType("application/json").content(mapper.writeValueAsBytes(last)))
            .andReturn().getResponse().getStatus());
        panel.switchTo(1L,null,"Second");
        long other=state.active();
        assertEquals(409,owner(path,last));
        var incomplete=projectAction("delete",other,"Second");
        incomplete.remove("revision");
        assertEquals(400,owner(path,incomplete));
        assertEquals(403,mvc.perform(post("/api/"+path).header("Origin","https://example.invalid")
            .header("X-Panel-Action","panel").contentType("application/json")
            .content(mapper.writeValueAsBytes(projectAction("delete",other,"Second"))))
            .andReturn().getResponse().getStatus());
        assertEquals(409,owner(path,projectAction("delete",1,"Default Project")));
        assertEquals(409,owner(path,projectAction("delete",other,"Wrong")));
        assertEquals(409,owner(path,projectAction("restore",1,"Default Project")));
        assertEquals(400,owner(path,projectAction("purge",other,"Second")));
        var rename=projectAction("rename",other,"Second");
        for(String name:List.of("  "," deFault PROJECT ","x".repeat(121),"bad\nname"))
            assertEquals(400,owner(path,rename.put("name",name)));
        var staleDelete=projectAction("delete",other,"Second");
        assertEquals(200,owner(path,rename.put("name","  SECOND  ")));
        assertEquals(409,owner(path,staleDelete));
        assertEquals(409,owner(path,projectAction("delete",other,"Second")));
        assertEquals(200,owner(path,projectAction("rename",other,"SECOND").put("name","Résumé ● QA")));
        assertTrue(call("list_projects",Map.of()).toString().contains("Résumé ● QA"));
        assertEquals(other,state.active());
        assertEquals(2,panel.projects().size());
        for(String action:List.of("rename_project","delete_project","restore_project"))
            rawCall(action,Map.of("projectId",other,"id",other,"name","Fake"),true);
        assertTrue(((List<?>)panel.board(null).get("pending")).isEmpty());
    }

    @Test void projectDeletionPreservesDataAndRevokesWorkEvenAfterRecovery() throws Exception {
        long job=apply("create_job",Map.of("title","Running","plan","Keep this","status","inprogress"));
        panel.addIdea(1L,"Keep idea");
        panel.permissions(1,panel.permissionRevision(1),List.of("add_idea"),true);
        long version=state.revision(),permission=panel.permissionRevision(1);
        long pending=propose("edit_job",Map.of("id",job,"title","Stale request"));
        var jobsBefore=call("list_jobs",Map.of());
        var historyBefore=panel.history(null,1L);
        panel.switchTo(1L,null,"Other");
        long other=state.active();
        long otherJob=apply("create_job",Map.of("title","Elsewhere","plan","Other project","status","inprogress"));
        long otherPending=propose("edit_job",Map.of("id",otherJob,"title","Keep pending"));
        panel.switchTo(other,1L,null);
        assertTrue(allowed(1,job));
        assertEquals(200,owner("project/manage",projectAction("delete",1,"Default Project")));
        assertEquals(other,state.active());
        assertFalse(allowed(1,job));
        assertTrue(allowed(other,otherJob));
        assertEquals("rejected",panel.request(pending).get("state"));
        assertEquals(409,browser("requests/"+pending+"/approve?projectId=1"));
        var board=mapper.valueToTree(panel.board(null));
        assertEquals(1,board.get("pending").size());
        assertEquals(otherPending,board.at("/pending/0/id").asLong());
        assertEquals(1,board.at("/deletedProjects/0/id").asLong());
        assertEquals(1,call("list_projects",Map.of()).size());
        assertEquals(other,call("list_projects",Map.of()).at("/0/id").asLong());
        for(String tool:List.of("list_jobs","list_gaps","list_ideas","get_governance","get_events"))
            assertTrue(rawCall(tool,Map.of("projectId",1),true).asText().contains("Unknown project"));
        rawCall("add_idea",Map.of("projectId",1,"text","Blocked"),true);
        assertThrows(IllegalArgumentException.class,()->panel.switchTo(other,1L,null));
        assertThrows(IllegalArgumentException.class,()->panel.switchTo(other,null,"default project"));
        assertEquals(400,owner("project/manage",projectAction("delete",other,"Other")));
        assertEquals(409,owner("project/manage",projectAction("restore",1,"Wrong")));
        var recover=projectAction("restore",1,"Default Project");
        assertEquals(200,owner("project/manage",recover));
        assertEquals(409,owner("project/manage",recover));
        assertEquals(1,state.active());
        var restoredJobs=call("list_jobs",Map.of());
        assertTrue(jobsBefore.at("/0/activity/authorized").asBoolean());
        assertFalse(restoredJobs.at("/0/activity/authorized").asBoolean());
        assertEquals("revoke",restoredJobs.at("/0/activity/kind").asText());
        ((ObjectNode)jobsBefore.get(0)).remove("activity");
        ((ObjectNode)restoredJobs.get(0)).remove("activity");
        assertEquals(jobsBefore,restoredJobs);
        assertEquals(historyBefore,panel.history(null,1L));
        assertEquals("Keep idea",call("list_ideas",Map.of()).at("/0/text").asText());
        assertEquals(List.of("add_idea"),panel.board(null).get("aiActions"));
        assertEquals(true,panel.board(null).get("autoMode"));
        long fresh=propose("update_job_status",Map.of("id",job,"status","inprogress"));
        assertFalse(allowed(1,job));
        assertEquals(409,browser("requests/"+pending+"/approve?projectId=1"));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->panel.ownerAction(1,job,version,"archive_job",mapper.createObjectNode()));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->panel.permissions(1,permission,List.of()));
        assertEquals(200,browser("requests/"+otherPending+"/approve?projectId="+other));
        assertEquals(200,browser("requests/"+fresh+"/approve?projectId=1"));
        assertTrue(allowed(1,job));
    }

    @Test void projectFallbackAndRecoveryUseTheDisplayedProjectIds() throws Exception {
        String path="project/manage";
        panel.switchTo(1L,null,"Alpha");
        long first=state.active();
        panel.switchTo(first,null,"Zulu");
        long last=state.active();
        var delete=projectAction("delete",last,"Zulu");
        long cursor=(Long)panel.board(null).get("alertCursor");
        assertEquals(first,panel.projects().getFirst().get("id"));
        assertEquals(200,owner(path,delete));
        assertEquals(409,owner(path,delete));
        assertEquals(first,state.active());
        assertEquals(200,owner(path,projectAction("delete",first,"Alpha")));
        assertEquals(1,state.active());
        assertEquals(2,((List<?>)panel.board(null).get("deletedProjects")).size());
        assertEquals(409,owner(path,projectAction("restore",last,"Alpha")));
        assertEquals(200,owner(path,projectAction("restore",last,"Zulu")));
        assertEquals(last,state.active());
        assertEquals(first,mapper.valueToTree(panel.board(null)).at("/deletedProjects/0/id").asLong());
        assertEquals(400,owner(path,projectAction("rename",last,"Zulu").put("name","aLPHa")));
        assertEquals(200,owner(path,projectAction("restore",first,"Alpha")));
        assertEquals(first,state.active());
        assertEquals(3,panel.projects().size());
        assertTrue(((List<?>)panel.board(null).get("deletedProjects")).isEmpty());
        var alerts=panel.alerts(cursor);
        assertEquals(List.of(last,first,last,first),alerts.stream().map(a->a.get("projectId")).toList());
        assertEquals(List.of("delete_project","delete_project","restore_project","restore_project"),
            alerts.stream().map(a->a.get("operation")).toList());
    }

    @Test void explicitTabReadsWritesAndUndoStayOnTheRequestedProject() throws Exception {
        long first=activeFixture();
        long other=panel.switchTo(1L,null,"Other");
        long second=create(),rev=state.revision();
        for(long id:List.of(1L,other)) {
            var response=mvc.perform(get("/api/board?projectId="+id)).andReturn().getResponse();
            assertEquals(200,response.getStatus());
            var view=mapper.readTree(response.getContentAsByteArray());
            long job=id==1 ? first : second;
            assertEquals(id,view.path("projectId").asLong());
            assertEquals(job,view.at("/jobs/0/id").asLong());
            assertEquals(1,view.path("jobs").size());
            assertTrue(view.path("activity").has(String.valueOf(job)));
            assertEquals(1,view.path("activity").size());
            for(var p:view.path("projects"))assertEquals(id==p.get("id").asLong(),p.get("viewing").asBoolean());
            assertEquals(204,mvc.perform(get("/api/board?projectId="+id+"&since="+rev)).andReturn().getResponse().getStatus());
            assertEquals(job,panel.history(null,id).getFirst().get("jobId"));
            assertEquals(job,mapper.readTree(mvc.perform(get("/api/jobs?projectId="+id)).andReturn().getResponse().getContentAsByteArray()).at("/0/id").asLong());
        }
        assertEquals(other,state.active());
        assertEquals(rev,state.revision());
        assertEquals(409,mvc.perform(get("/api/board?projectId=999999&since="+rev)).andReturn().getResponse().getStatus());
        assertEquals(409,mvc.perform(get("/api/history?projectId=999999")).andReturn().getResponse().getStatus());
        var permission=Map.of("projectId",1,"permissionRevision",panel.permissionRevision(1),"actions",List.of("add_idea"));
        assertEquals(200,owner("ai-permissions",permission));
        assertEquals(409,owner("ai-permissions",permission));
        assertEquals(List.of("add_idea"),panel.board(null,1L).get("aiActions"));
        assertEquals(List.of(),panel.board(null,other).get("aiActions"));
        var rules=Map.of("projectId",1,"scope","local","version",0,"rules",Map.of("strict",true));
        assertEquals(200,owner("governance",rules));
        assertEquals(409,owner("governance",rules));
        assertTrue(mapper.valueToTree(panel.board(null,1L)).at("/governance/local/strict").asBoolean());
        assertTrue(mapper.valueToTree(panel.board(null,other)).at("/governance/local").isEmpty());
        assertEquals(409,owner("governance",Map.of("projectId",other,"revokeJob",first,"version",state.revision())));
        assertTrue(allowed(1,first));
        assertEquals(200,owner("governance",Map.of("projectId",1,"revokeJob",first,"version",state.revision())));
        assertFalse(allowed(1,first));
        var correction=Map.of("projectId",1,"action","edit_job","plan","Revised scope","planRevision",
            panel.activity(1,first,null,true).get("planRevision").asLong(),"revision",state.revision());
        assertEquals(409,owner("jobs/"+second+"/action",correction));
        assertEquals(200,owner("jobs/"+first+"/action",correction));
        assertEquals(409,owner("jobs/"+first+"/action",correction));
        assertEquals("Revised scope",panel.activity(1,first,null,true).get("plan").asText());
        var event=panel.history(null,1L).getFirst().get("id");
        assertEquals(409,browser("history/"+event+"/undo?projectId="+other));
        assertEquals(200,browser("history/"+event+"/undo?projectId=1"));
        assertEquals(409,browser("history/"+event+"/undo?projectId=1"));
        assertEquals("Original scope",panel.activity(1,first,null,true).get("plan").asText());
        assertEquals(200,owner("backlog",Map.of("projectId",1,"title","Tab A","plan","Review")));
        assertEquals(200,owner("ideas",Map.of("projectId",1,"text","One")));
        assertEquals(1,panel.ideas(1L).size());
        assertEquals(0,panel.ideas(other).size());
        assertEquals(other,state.active());
        assertEquals(1,call("list_jobs",Map.of("projectId",other)).size());
        assertEquals(2,call("list_jobs",Map.of("projectId",1)).size());
    }

    @Test void deletedTabCannotReadOrWriteThroughTheDefaultProject() throws Exception {
        long first=create();
        long other=panel.switchTo(1L,null,"New default");
        var deletion=projectAction("delete",1,"Default Project").put("projectId",1);
        assertEquals(other,panel.manageProject(deletion));
        long rev=state.revision();
        assertEquals(409,mvc.perform(get("/api/board?projectId=1&since="+rev)).andReturn().getResponse().getStatus());
        assertEquals(409,mvc.perform(get("/api/jobs/"+first+"/activity?projectId=1")).andReturn().getResponse().getStatus());
        assertEquals(409,owner("ideas",Map.of("projectId",1,"text","Lost")));
        assertEquals(409,owner("project",Map.of("projectId",1,"name","Unexpected")));
        assertEquals(409,owner("jobs/"+first+"/action",Map.of("action","archive_job","projectId",1,"revision",rev)));
        assertEquals(409,owner("ai-permissions",Map.of("projectId",1,"permissionRevision",panel.permissionRevision(1),"actions",List.of())));
        assertEquals(409,owner("governance",Map.of("projectId",1,"scope","local","version",0,"rules",Map.of("strict",true))));
        assertEquals(rev,state.revision());
        var choices=mapper.readTree(mvc.perform(get("/api/projects")).andReturn().getResponse().getContentAsByteArray());
        assertEquals(1,choices.path("projects").size());
        assertEquals(other,choices.at("/projects/0/id").asLong());
        assertFalse(choices.has("jobs"));
        assertEquals(other,panel.board(null).get("projectId"));
        assertTrue(panel.ideas(other).isEmpty());
    }

    @Test void approvalPreviewsUseTheRequestProjectAndKeepDecisionChecks() throws Exception {
        long job=activeFixture();
        apply("set_job_progress",Map.of("id",job,"percent",25,"counted","One of four","reason","Fixture"));
        long edit=propose("edit_job",Map.of("id",job,"plan","Updated plan","title","New name"));
        long update=propose("set_job_progress",Map.of("id",job,"percent",50,"counted","Two of four","reason","Fixture"));
        long stop=propose("update_job_status",Map.of("id",job,"status","paused"));
        long other=panel.switchTo(1L,null,"Other board");
        var pending=mapper.valueToTree(panel.board(null,other)).get("pending");
        assertEquals(3,pending.size());
        assertEquals(pending,mapper.valueToTree(panel.board(null,1L)).get("pending"));
        for(var item:pending){
            assertEquals(1,item.get("projectId").asLong());
            assertEquals("Default Project",item.get("projectName").asText());
            assertEquals("Work",item.get("currentTitle").asText());
            assertEquals(job,item.at("/args/id").asLong());
            assertTrue(item.get("authorized").asBoolean());
            assertFalse(item.has("jobNotes"));
        }
        assertEquals("Original scope",pending.at("/0/currentPlan").asText());
        assertEquals("Updated plan",pending.at("/0/args/plan").asText());
        assertTrue(pending.at("/1/currentPlan").isNull());
        assertEquals(25,pending.at("/1/currentPercent").asInt());
        assertEquals(50,pending.at("/1/args/percent").asInt());
        assertEquals("running",pending.at("/2/currentStatus").asText());
        assertEquals("paused",pending.at("/2/resultStatus").asText());
        assertTrue(allowed(1,job));
        assertEquals(409,browser("requests/"+edit+"/approve?projectId="+other));
        assertEquals(200,browser("requests/"+update+"/reject?projectId=1"));
        assertEquals(200,browser("requests/"+edit+"/approve?projectId=1"));
        assertFalse(allowed(1,job));
        var latest=mapper.valueToTree(panel.board(null,other)).at("/pending/0");
        assertEquals(stop,latest.get("id").asLong());
        assertFalse(latest.get("authorized").asBoolean());
        assertEquals("New name",latest.get("currentTitle").asText());
        assertEquals("Work",latest.at("/args/currentTitle").asText());
        assertEquals(200,browser("requests/"+stop+"/approve?projectId=1"));
        assertTrue(call("list_jobs",Map.of()).isEmpty());
        assertEquals("paused",call("list_jobs",Map.of("projectId",1)).at("/0/status").asText());
    }

    @Test void approvalPreviewDoesNotChangeBlockersOrWorkarounds() throws Exception {
        long job=create();
        apply("add_blocker",Map.of("id",job,"text","Waiting"));
        String blocker=call("list_jobs",Map.of()).at("/0/notes/0/id").asText();
        apply("add_workaround",Map.of("id",job,"blockerId",blocker,"outcome","partial","text","Temporary"));
        apply("update_job_status",Map.of("id",job,"status","done","verify","Checked","discoveries","None","gaps",List.of()));
        var before=call("list_jobs",Map.of());
        String attempt=before.at("/0/notes/1/id").asText();
        long failed=propose("update_workaround",Map.of("id",job,"workaroundId",attempt,"outcome","failed"));
        var preview=mapper.valueToTree(panel.board(null)).at("/pending/0");
        assertEquals("partial",preview.get("currentOutcome").asText());
        assertEquals("blocked",preview.get("resultStatus").asText());
        assertEquals(before,call("list_jobs",Map.of()));
        assertEquals(200,browser("requests/"+failed+"/approve?projectId=1"));
        assertEquals("blocked",call("list_jobs",Map.of()).at("/0/status").asText());
        long resolve=propose("resolve_blocker",Map.of("id",job,"blockerId",blocker,"resolution","Fixed"));
        assertEquals("inprogress",mapper.valueToTree(panel.board(null)).at("/pending/0/resultStatus").asText());
        assertEquals(200,browser("requests/"+resolve+"/approve?projectId=1"));
        assertEquals("inprogress",call("list_jobs",Map.of()).at("/0/status").asText());
        assertFalse(allowed(1,job));
    }

    @Test void projectSeparationAndStaleWrites() throws Exception {
        long first=create();
        long v=state.revision();
        long request=propose("create_project",Map.of("name","Second"));
        assertEquals(1,call("list_projects",Map.of()).size());
        assertEquals(200,browser("requests/"+request+"/approve"));
        long second=call("get_request",Map.of("id",request)).get("createdProjectId").asLong();
        var proposal=call("create_job",Map.of("projectId",second,"title","Other","plan","Other plan"));
        assertEquals("pending",proposal.path("status").asText());
        assertEquals("Second",proposal.path("projectName").asText());
        assertEquals(second,proposal.path("projectId").asLong());
        long other=proposal.get("requestId").asLong();
        var inbox=mapper.valueToTree(panel.board(null).get("pending"));
        assertEquals(second,inbox.at("/0/projectId").asLong());
        assertEquals("Second",inbox.at("/0/projectName").asText());
        assertEquals(409,browser("requests/"+other+"/approve"));
        assertEquals(409,browser("requests/"+other+"/approve?projectId=1"));
        assertEquals(409,browser("requests/"+other+"/reject?projectId=1"));
        assertEquals("pending",panel.request(other).get("state"));
        assertEquals(200,browser("requests/"+other+"/approve?projectId="+second));
        var decision=call("get_request",Map.of("id",other));
        assertEquals("Second",decision.path("projectName").asText());
        assertEquals(second,decision.path("projectId").asLong());
        assertEquals(409,browser("requests/"+other+"/approve?projectId="+second));
        assertEquals(1,state.active());
        assertEquals(1,call("list_jobs",Map.of("projectId",1)).size());
        panel.switchTo(1L,second,null);
        assertThrows(IllegalArgumentException.class,()->panel.switchTo(second,null," second "));
        assertEquals(1,call("list_jobs",Map.of()).size());
        assertEquals(1,panel.history(null,second).size());
        assertEquals(first,call("list_jobs",Map.of("projectId",1)).at("/0/id").asLong());
        long job=call("list_jobs",Map.of()).at("/0/id").asLong();
        assertNotEquals(first,job);
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->panel.ownerAction(1,first,v,"archive_job",mapper.createObjectNode()));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->panel.ownerAction(second,first,state.revision(),"archive_job",mapper.createObjectNode()));
        assertThrows(IllegalArgumentException.class,()->panel.propose("delete_job",mapper.valueToTree(Map.of("id",first)),"test"));
        apply("update_job_status",Map.of("id",job,"status","paused"));
        panel.switchTo(second,1L,null);
        assertEquals("planned",call("list_jobs",Map.of()).at("/0/status").asText());
        assertEquals(1,panel.history(null,1L).size());
        assertEquals(first,call("list_jobs",Map.of()).at("/0/id").asLong());
    }

    private com.fasterxml.jackson.databind.node.ObjectNode transferTo(long target) {
        return mapper.createObjectNode().put("projectId",state.active()).put("revision",state.revision())
            .put("action","move_job").put("targetProjectId",target);
    }

    @Test void moveJobPreservesEveryStatusAndArchiveFlag() throws Exception {
        panel.switchTo(1L,null,"Other");
        long target=state.active();
        panel.switchTo(target,1L,null);
        assertEquals(true,panel.board(null).get("canMoveJobs"));
        for(var status:Job.Status.values())for(boolean archived:List.of(false,true)) {
            long id=create();
            apply(status==Job.Status.blocked?"add_blocker":"add_job_note",
                Map.of("id",id,"kind","discovery","text","Retain this note: "+status));
            panel.ownerAction(1,id,state.revision(),"update_job_status",mapper.createObjectNode().put("status",status.apiName()));
            if(archived)panel.ownerAction(1,id,state.revision(),"archive_job",mapper.createObjectNode());
            String path=archived?"/archived/0":"/jobs/0";
            var before=mapper.readTree(mapper.writeValueAsBytes(panel.board(null))).at(path);
            assertEquals(id,before.path("id").asLong());
            assertEquals(status.apiName(),before.path("status").asText());
            assertEquals(200,owner("jobs/"+id+"/action",transferTo(target)));
            assertEquals(1,state.active());
            assertTrue(mapper.valueToTree(panel.board(null)).at(path).isMissingNode());
            assertFalse(allowed(1,id));
            assertFalse(allowed(target,id));
            panel.switchTo(1L,target,null);
            var after=mapper.readTree(mapper.writeValueAsBytes(panel.board(null))).at(path);
            for(String field:List.of("id","title","plan","createdAt","status","archived","notes","uncoveredBlockerIds"))
                assertEquals(before.get(field),after.get(field),field+" for "+status+" archived="+archived);
            assertEquals(target,after.get("projectId").asLong());
            assertFalse(gaps.states(target).containsKey(id));
            panel.switchTo(target,1L,null);
        }
        assertEquals(6,call("list_jobs",Map.of("projectId",target)).size());
    }

    @Test void moveJobClearsOnlyItsRequestsAndGrant() throws Exception {
        long id=create(), keep=create();
        apply("update_job_status",Map.of("id",id,"status","inprogress"));
        apply("update_job_status",Map.of("id",keep,"status","inprogress"));
        var obsolete=List.of(propose("edit_job",Map.of("id",id,"plan","obsolete")),
            propose("update_job_status",Map.of("id",id,"status","inprogress")),
            propose("add_gap",Map.of("id",id,"text","missing","reason","other","importance","low","evidence","a.csv")));
        long pending=propose("edit_job",Map.of("id",keep,"title","still valid"));
        panel.switchTo(1L,null,"Auto destination");
        long target=state.active(), other=create();
        panel.permissions(target,panel.permissionRevision(target),List.of("update_job_status"),true);
        long cursor=(long)panel.events(target,null).get("cursor");
        panel.switchTo(target,1L,null);
        assertTrue(allowed(1,id));
        long alert=(long)panel.board(null).get("alertCursor");
        assertEquals(200,owner("jobs/"+id+"/action",transferTo(target)));
        assertEquals(keep,call("list_jobs",Map.of()).at("/0/id").asLong());
        assertEquals(other,call("list_jobs",Map.of("projectId",target)).at("/0/id").asLong());
        var moved=call("list_jobs",Map.of("projectId",target)).get(1);
        assertEquals(id,moved.path("id").asLong());
        assertFalse(moved.has("selected") || moved.has("selectedAt"));
        assertEquals("inprogress",moved.path("status").asText());
        assertFalse(allowed(1,id));
        assertFalse(allowed(target,id));
        assertTrue(allowed(1,keep));
        for(long request:obsolete){
            assertEquals("rejected",panel.request(request).get("state"));
            assertEquals(409,browser("requests/"+request+"/approve"));
        }
        assertEquals("pending",panel.request(pending).get("state"));
        assertEquals(List.of(),panel.events(target,cursor).get("events"));
        assertEquals(1,panel.alerts(alert).size());
        assertEquals(target,panel.alerts(alert).getFirst().get("projectId"));
        assertEquals("move_job",panel.alerts(alert).getFirst().get("operation"));
        rawCall("edit_job",Map.of("projectId",1,"id",id,"plan","wrong"),true);
        long fresh=propose("update_job_status",Map.of("projectId",target,"id",id,"status","inprogress"));
        assertFalse(allowed(target,id));
        assertEquals(200,browser("requests/"+fresh+"/approve?projectId="+target));
        assertTrue(allowed(target,id));
    }

    @Test void moveJobPreservesProgressDecisionsAndDestinationWeights() throws Exception {
        long id=create();
        for(String severity:List.of("low","high"))apply("add_gap",Map.of("id",id,"text","Missing "+severity,
            "reason","other","importance",severity,"evidence","e.csv","measured","9/10"));
        var open=call("list_gaps",Map.of("id",id));
        panel.gapAction(mapper.valueToTree(Map.of("projectId",1,"revision",state.revision(),"id",id,"action","decide_gap",
            "gapId",open.at("/0/id"),"decision","moved","reason","Follow up")));
        apply("set_job_progress",Map.of("id",id,"percent",95,"reason","Measured","counted","19/20","gaps",List.of(open.at("/1/id"))));
        var before=gaps.state(1,id);
        assertEquals(85,before.path("estimate").asInt());
        panel.ownerAction(1,id,state.revision(),"archive_job",mapper.createObjectNode());
        panel.switchTo(1L,null,"Other weights");
        long target=state.active();
        panel.gapAction(mapper.valueToTree(Map.of("projectId",target,"revision",state.revision(),"action","weights","low",1,"medium",2,"high",3)));
        panel.switchTo(target,1L,null);
        assertEquals(200,owner("jobs/"+id+"/action",transferTo(target)));
        assertFalse(gaps.states(1).containsKey(id));
        assertTrue(call("list_gaps",Map.of("id",id)).isEmpty());
        var after=gaps.state(target,id);
        assertEquals(92,after.path("estimate").asInt());
        for(String key:List.of("percent","reason","counted","open","reported"))assertEquals(before.get(key),after.get(key));
        assertEquals(before.path("history").size()+1,after.path("history").size());
        for(int i=0;i<before.path("history").size();i++)assertEquals(before.path("history").get(i),after.path("history").get(i));
        for(var gap:before.path("gaps"))((com.fasterxml.jackson.databind.node.ObjectNode)gap).put("projectId",target);
        // Read both through JSON so a small project ID compares equally as a long or an int.
        assertEquals(mapper.readTree(before.get("gaps").toString()),after.get("gaps"));
        assertEquals(before.at("/gaps/0/linkedJobId"),call("list_jobs",Map.of()).at("/0/id"));
        assertEquals(1,call("list_gaps",Map.of("projectId",target,"id",id,"status","open")).size());
        panel.switchTo(1L,target,null);
        try {
            gaps.enabled=false;
            assertFalse(panel.gapsEnabled());
            assertEquals(200,owner("jobs/"+id+"/action",transferTo(1)));
        } finally {gaps.enabled=true;}
        assertEquals(85,gaps.state(1,id).path("estimate").asInt());
        assertFalse(gaps.states(target).containsKey(id));
    }

    @Test void moveJobRollsBackOnInvalidStoredProgress() throws Exception {
        long id=create();
        apply("update_job_status",Map.of("id",id,"status","inprogress"));
        long pending=propose("edit_job",Map.of("id",id,"plan","not applied"));
        panel.switchTo(1L,null,"Destination");
        long target=state.active();
        panel.switchTo(target,1L,null);
        long revision=state.revision(), last=latest();
        db.update("insert into panel_progress(project_id,job_id,data) values(1,?,'invalid')",id);
        assertThrows(IllegalStateException.class,()->panel.ownerAction(1,id,revision,"move_job",transferTo(target)));
        assertEquals(1L,db.queryForObject("select project_id from panel_progress where job_id=?",Long.class,id));
        assertEquals(1L,db.queryForObject("select project_id from jobs where id=?",Long.class,id));
        assertEquals("pending",panel.request(pending).get("state"));
        assertTrue(allowed(1,id));
        assertEquals(revision,state.revision());
        assertEquals(last,latest());
    }

    @Test void moveJobRejectsInvalidStaleAndNonOwnerActions() throws Exception {
        long id=create();
        String path="jobs/"+id+"/action";
        panel.switchTo(1L,null,"Other");
        long target=state.active(), other=create();
        panel.switchTo(target,1L,null);
        var stale=transferTo(target);
        assertEquals(400,owner(path,transferTo(1)));
        assertEquals(400,owner(path,transferTo(Long.MAX_VALUE)));
        assertEquals(400,owner(path,transferTo(target).put("targetProjectId","2")));
        assertEquals(409,owner(path,transferTo(target).put("projectId",target)));
        assertEquals(409,owner("jobs/"+other+"/action",transferTo(target)));
        assertEquals(403,mvc.perform(post("/api/"+path).header("Origin","http://localhost:5173").header("X-Panel-Action","wrong")
            .contentType("application/json").content(mapper.writeValueAsBytes(stale))).andReturn().getResponse().getStatus());
        assertEquals(403,mvc.perform(post("/api/"+path).header("Origin","https://example.org").header("X-Panel-Action","panel")
            .contentType("application/json").content(mapper.writeValueAsBytes(stale))).andReturn().getResponse().getStatus());
        rawCall("move_job",Map.of("projectId",1,"id",id,"targetProjectId",target),true);
        assertFalse(((List<?>)panel.board(null).get("actionOptions")).contains("move_job"));
        assertThrows(IllegalArgumentException.class,()->panel.permissions(1,panel.permissionRevision(1),List.of("move_job")));
        panel.switchTo(1L,target,null);
        assertEquals(409,owner(path,stale));
        panel.manageProject(projectAction("delete",target,"Other"));
        assertEquals(409,owner(path,stale));
        assertEquals(400,owner(path,transferTo(target)));
        assertEquals(id,call("list_jobs",Map.of()).at("/0/id").asLong());
    }

    @Test void moveJobBlocksOldUndoAndRecordsBothSides() throws Exception {
        long id=create(), creation=latest();
        panel.addIdea(1L,"Stay here");
        panel.switchTo(1L,null,"Other");
        long target=state.active();
        panel.switchTo(target,1L,null);
        assertEquals(200,owner("jobs/"+id+"/action",transferTo(target)));
        assertEquals(409,browser("history/"+creation+"/undo"));
        for(long project:List.of(1L,target)){
            if(project!=state.active())panel.switchTo(state.active(),project,null);
            var entries=panel.history(null,project);
            assertTrue(entries.stream().noneMatch(r->(Boolean)r.get("canUndo")));
            assertEquals("move_job",entries.getFirst().get("operation"));
            assertEquals(1,((JsonNode)entries.getFirst().get("before")).get("projectId").asLong());
            assertEquals(target,((JsonNode)entries.getFirst().get("after")).get("projectId").asLong());
            assertEquals(409,browser("history/"+latest()+"/undo"));
        }
        assertEquals(1,panel.history(null,target).size());
        assertTrue(panel.ideas(target).isEmpty());
        assertEquals(1,panel.ideas(1L).size());
        apply("edit_job",Map.of("id",id,"title","New title"));
        undo();
        assertEquals("Fixture",call("list_jobs",Map.of()).at("/0/title").asText());
        assertEquals(200,owner("jobs/"+id+"/action",transferTo(1)));
        panel.switchTo(target,1L,null);
        assertEquals(409,browser("history/"+creation+"/undo"));
        assertEquals(id,call("list_jobs",Map.of()).at("/0/id").asLong());
    }

    @Test void moveJobWithCompetingDestinationsCommitsOnlyOnce() throws Exception {
        long id=create();
        panel.switchTo(1L,null,"A");
        long a=state.active();
        panel.switchTo(a,null,"B");
        long b=state.active();
        panel.switchTo(b,1L,null);
        var first=transferTo(a);
        var second=transferTo(b);
        String path="jobs/"+id+"/action";
        try(var pool=Executors.newFixedThreadPool(2)) {
            var responses=pool.invokeAll(List.<Callable<Integer>>of(()->owner(path,first),()->owner(path,second)));
            int one=responses.get(0).get(),two=responses.get(1).get();
            assertTrue(one==200 && two==409 || one==409 && two==200);
            assertEquals(id,call("list_jobs",Map.of("projectId",one==200?a:b)).at("/0/id").asLong());
            assertTrue(call("list_jobs",Map.of("projectId",one==200?b:a)).isEmpty());
            assertTrue(call("list_jobs",Map.of()).isEmpty());
        }
    }

    @Test void moveJobLegacyRouteAndMcpStayDisabled() throws Exception {
        apply("add_idea",Map.of("text","Global search"));
        assertTrue(call("list_jobs",Map.of()).isEmpty());
        panel.addIdea(1L,"global search");
        assertEquals(1,call("list_ideas",Map.of()).size());
        long first=create();
        assertThrows(IllegalArgumentException.class,()->panel.propose("add_job_note",
            mapper.valueToTree(Map.of("id",first,"kind","idea","text","no")),"test"));
        panel.switchTo(1L,null,"Destination");
        long second=state.active();
        panel.switchTo(second,1L,null);
        assertThrows(IllegalArgumentException.class,()->panel.propose("move_job",
            mapper.valueToTree(Map.of("id",first,"targetProjectId",second)),"test"));
        assertEquals(404,mvc.perform(post("/api/jobs/"+first+"/move")
            .header("Origin","http://localhost:5173").header("X-Panel-Action","panel")
            .contentType("application/json").content("{\"projectId\":1,\"targetProjectId\":"+second+"}"))
            .andReturn().getResponse().getStatus());
        assertTrue(call("list_ideas",Map.of("projectId",second)).isEmpty());
        assertTrue(call("list_jobs",Map.of("projectId",second)).isEmpty());
        assertEquals(first,call("list_jobs",Map.of()).at("/0/id").asLong());
        apply("delete_job",Map.of("id",first));
        undo();
        assertEquals(1,call("list_ideas",Map.of()).size());
        assertTrue(call("list_jobs",Map.of()).at("/0/notes").isEmpty());
    }

    @Test void migrateLegacyIdeasOnlyOnce() throws Exception {
        long job=create();
        db.update("update jobs set notes=? where id=?",mapper.writeValueAsString(List.of(
            Map.of("kind","idea","text","One"),Map.of("kind","unfinished","text","Two"))),job);
        migration.run(null);
        migration.run(null);
        assertEquals(1,panel.ideas(1L).size());
        assertEquals("blocker",call("list_jobs",Map.of()).at("/0/notes/0/kind").asText());
    }

    @Test void reloadEvidenceResolvesOnlyTheMatchingBlocker() throws Exception {
        long job=create();
        db.update("update jobs set notes=? where id=?",mapper.writeValueAsString(List.of(
            Map.of("id","87","kind","unfinished","text","preflight","createdAt","2026-12-17T00:52:53.449755800Z"),
            Map.of("id","88","kind","discovery","text","After MCP reload checks available","createdAt","2026-12-17T00:53:58Z"),
            Map.of("id","95","kind","blocker","text","notifications"))),job);
        migration.run(null);
        migration.run(null);
        var notes=call("list_jobs",Map.of()).at("/0/notes");
        assertEquals(3,notes.size());
        assertEquals("blocker",notes.at("/0/kind").asText());
        assertEquals("2026-12-17T00:53:58Z",notes.at("/0/resolvedAt").asText());
        assertEquals("preflight",notes.at("/0/text").asText());
        assertFalse(notes.get(2).has("resolvedAt"));
    }
}
