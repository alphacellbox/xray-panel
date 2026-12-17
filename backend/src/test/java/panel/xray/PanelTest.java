package panel.xray;

import com.fasterxml.jackson.databind.*;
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
    @Autowired SelectionService selection;
    @Autowired PanelService panel;
    private String session;

    @BeforeEach void fixture() throws Exception {
        assertEquals("xray_panel_test",db.queryForObject("select current_database()",String.class));
        assertEquals(schema,db.queryForObject("select current_schema()",String.class));
        db.update("delete from panel_bindings");
        db.update("delete from panel_governance where scope<>0");
        db.update("update panel_governance set rules='{}', revision=0");
        db.update("delete from panel_requests");
        db.update("delete from panel_events");
        db.update("delete from panel_history");
        db.update("delete from jobs");
        db.update("delete from panel_ideas");
        db.update("update panel_state set active_project=1");
        db.update("delete from panel_projects where id<>1");
        db.update("update panel_projects set ai_actions='[]'");
        var resp=mvc.perform(post("/mcp").contentType("application/json").content("""
           {"id":1,"method":"initialize","params":{"clientInfo":{"name":"Codex-test"}}}
           """)).andReturn().getResponse();
        session=resp.getHeader("Mcp-Session-Id");
        assertNotNull(session);
    }

    JsonNode call(String tool,Object args) throws Exception {
        var response=mvc.perform(post("/mcp").header("Mcp-Session-Id",session).contentType("application/json")
            .content(mapper.writeValueAsBytes(Map.of("method","tools/call","id",1,"params",Map.of("name",tool,"arguments",args)))))
            .andReturn().getResponse();
        var result=mapper.readTree(response.getContentAsByteArray()).path("result");
        var body=result.at("/content/0/text").asText();
        assertFalse(result.path("isError").asBoolean(),body);
        return mapper.readTree(body);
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
    long apply(String op,Object args)throws Exception {
        long id=propose(op,args);
        assertEquals(200,browser("requests/"+id+"/approve"));
        var r=call("get_request",Map.of("id",id));
        assertEquals("approved",r.get("state").asText());
        return r.path("jobId").asLong();
    }
    long create()throws Exception{return apply("create_job",Map.of("title","Fixture","plan","Review fixture"));}
    long latest(){return ((Number)panel.history(null,null).getFirst().get("id")).longValue();}
    void undo()throws Exception{assertEquals(200,browser("history/"+latest()+"/undo"));}

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="PANEL_BROWSER_TEST",matches="1")
    void syntheticBrowser(@org.springframework.boot.test.web.server.LocalServerPort int port) throws Exception {
        var log=java.nio.file.Files.createTempFile("panel-browser-", ".log");
        var process=new ProcessBuilder("python","-u","-X","utf8","../tests/browser.py",String.valueOf(port))
            .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if(!process.waitFor(110, TimeUnit.SECONDS)){
            process.destroyForcibly();
            fail("Browser timed out. See "+log);
        }
        var result=java.nio.file.Files.readString(log);
        assertEquals(0,process.exitValue(),result);
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="PANEL_CLAUDE_TEST",matches="1")
    void nativeClaudeEnforcesLifecycle(@org.springframework.boot.test.web.server.LocalServerPort int port) throws Exception {
        var uuid=UUID.randomUUID().toString();
        var digest=java.security.MessageDigest.getInstance("SHA-256").digest(uuid.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String key="claude-"+HexFormat.of().formatHex(digest,0,8);
        long request=propose("create_job",Map.of("projectId",1,"session",key,"title","Fixture","plan","Native check","status","inprogress"));
        assertEquals(200,browser("requests/"+request+"/approve"));
        long job=(long)panel.request(request).get("jobId");
        assertEquals(job,governance.check(key,"edit").get("jobId"));
        claudeWrite(port,uuid,"allow");
        panel.ownerAction(1,job,selection.revision(),"update_job_status",mapper.createObjectNode().put("status","paused"));
        assertEquals(job,governance.check(key,"edit").get("jobId"));
        claudeWrite(port,uuid,"deny");
        panel.ownerAction(1,job,selection.revision(),"update_job_status",mapper.createObjectNode().put("status","inprogress"));
        assertEquals(job,governance.check(key,"edit").get("jobId"));
        claudeWrite(port,uuid,"allow");
        claudeWrite(port,uuid,"offline");
        apply("edit_job",Map.of("id",job,"plan","Changed scope"));
        assertNull(governance.check(key,"edit").get("jobId"));
        claudeWrite(port,uuid,"deny");
    }

    private void claudeWrite(int port,String uuid,String expected) throws Exception {
        var process=new ProcessBuilder("node","../tests/claude-native.mjs",String.valueOf(port),uuid,expected)
            .redirectErrorStream(true).start();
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
            ()->panel.ownerIdea(1,id,selection.revision(),"purge_idea",mapper.createObjectNode().put("confirmText","Wrong")));
        panel.switchTo(1L,null,"Elsewhere");
        assertThrows(IllegalArgumentException.class,()->panel.propose("delete_idea",mapper.valueToTree(Map.of("id",id)),"test"));
        assertEquals(409,browser("history/"+deleted+"/undo"));
        panel.switchTo(selection.active(),1L,null);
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
        panel.ownerAction(1,job,selection.revision(),"update_job_status",mapper.createObjectNode().put("status","paused"));
        undo();
        apply("update_job_status",Map.of("id",job,"status","inprogress"));
        long rejected=propose("delete_job",Map.of("id",job));
        assertEquals(200,browser("requests/"+rejected+"/reject"));
        panel.permissions(1,panel.permissionRevision(1),List.of("update_job_status"));
        assertEquals("approved",call("update_job_status",Map.of("id",job,"status","done","verify","Synthetic check passed","discoveries","None")).path("status").asText());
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
        selection.set(1L,List.of(id,other),selection.version(1));
        long pending=propose("delete_job",Map.of("id",id));
        var empty=mapper.createObjectNode();
        long old=selection.revision();
        panel.ownerAction(1,id,old,"archive_job",empty);
        assertEquals("rejected",panel.request(pending).get("state"));
        assertEquals(List.of(other),selection.ids(1));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
            ()->selection.set(1L,List.of(id),selection.version(1)));
        assertThrows(IllegalArgumentException.class,()->panel.propose("delete_job",mapper.valueToTree(Map.of("id",id)),"test"));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
            ()->panel.ownerAction(1,id,old,"restore_job",empty));
        panel.ownerAction(1,id,selection.revision(),"restore_job",empty);
        assertEquals("Keep me",call("list_jobs",Map.of()).at("/1/notes/0/text").asText());
        assertThrows(IllegalArgumentException.class,()->panel.ownerAction(1,id,selection.revision(),"purge_job",empty));
        panel.ownerAction(1,id,selection.revision(),"purge_job",empty.put("confirmTitle","Fixture"));
        for(String table:List.of("panel_history","panel_requests","panel_events"))
            assertEquals(0,db.queryForObject("select count(*) from "+table+" where job_id=?",Integer.class,id));
        assertEquals(other,call("list_jobs",Map.of()).at("/0/id").asLong());
        assertEquals(1,call("list_jobs",Map.of()).size());
    }

    @Autowired Governance governance;
    @Test void approvalLinksAndPauseSuspends() throws Exception {
        String key="codex-aaaaaaaaaaaaaaaa";
        panel.permissions(1,panel.permissionRevision(1),List.of("create_job","update_job_status"));
        var args=Map.of("projectId",1,"session",key,"title","Fixture","plan","Test","status","inprogress");
        long req=propose("create_job",args);
        assertNull(governance.check(key,"command").get("jobId"));
        assertEquals(200,browser("requests/"+req+"/approve"));
        long job=(long)panel.request(req).get("jobId");
        assertEquals(job,governance.check(key,"command").get("jobId"));
        assertNull(governance.check("codex-bbbbbbbbbbbbbbbb","command").get("jobId"));
        panel.ownerAction(1,job,selection.revision(),"update_job_status",mapper.createObjectNode().put("status","paused"));
        assertEquals(false,governance.check(key,"edit").get("allowed"));
        assertEquals(job,governance.check(key,"command").get("jobId"));
        long resume=propose("update_job_status",Map.of("id",job,"status","inprogress"));
        assertEquals(false,governance.check(key,"command").get("allowed"));
        assertEquals(200,browser("requests/"+resume+"/approve"));
        assertEquals(true,governance.check(key,"command").get("allowed"));
        assertEquals(job,governance.check(key,"command").get("jobId"));
        long stale=propose("update_job_status",Map.of("projectId",1,"session",key,"id",job,"status","inprogress"));
        governance.save(mapper.createObjectNode().put("projectId",1).put("version",1).put("session",key).putNull("job"));
        assertEquals(409,browser("requests/"+stale+"/approve"));
        assertEquals(false,governance.check(key,"command").get("allowed"));
    }

    @Test void rejectAndScopeChangeDoNotGrant() throws Exception {
        String key="claude-cccccccccccccccc";
        long job=create();
        var args=Map.of("id",job,"projectId",1,"session",key,"status","inprogress");
        long req=propose("update_job_status",args);
        assertEquals(200,browser("requests/"+req+"/reject"));
        assertNull(governance.check(key,"edit").get("jobId"));
        long stale=propose("update_job_status",args);
        apply("edit_job",Map.of("id",job,"plan","New work"));
        assertEquals(409,browser("requests/"+stale+"/approve"));
        apply("update_job_status",args);
        assertEquals(job,governance.check(key,"edit").get("jobId"));
        apply("edit_job",Map.of("id",job,"plan","Changed"));
        assertEquals(false,governance.check(key,"edit").get("allowed"));
    }

    @Test void scopedGovernanceAndRevocation() throws Exception {
        var key="codex-0123456789abcdef";
        var base=mapper.createObjectNode().put("projectId",1).put("version",0);
        var global=base.deepCopy().put("scope","global");
        global.putObject("rules").put("strict",true).put("instructions","Global");
        assertEquals(403,mvc.perform(post("/api/governance").header("Origin","https://outside.invalid")
            .header("X-Panel-Action","panel").contentType("application/json").content(global.toString())).andReturn().getResponse().getStatus());
        governance.save(global);
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->governance.save(global));
        assertEquals(false,governance.check(key,"command").get("allowed"));
        assertEquals(true,governance.check(key,"read").get("allowed"));
        var local=base.deepCopy().put("scope","local");
        local.putObject("rules").put("delegate",false).put("instructions","Project");
        governance.save(local);
        assertEquals("Global\nProject",call("get_governance",Map.of("projectId",1)).get("instructions").asText());
        assertEquals(true,governance.check(key,"delegate").get("allowed"));
        long job=create();
        var binding=base.deepCopy().put("session",key).put("job",job);
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->governance.save(binding));
        apply("update_job_status",Map.of("id",job,"status","inprogress"));
        governance.save(binding);
        assertTrue(call("check_execution",Map.of("session",key,"action","command","projectId",1)).path("allowed").asBoolean());
        assertEquals(false,governance.check("claude-0123456789abcdef","command").get("allowed"));
        panel.switchTo(1L,null,"Elsewhere");
        assertEquals(false,governance.check(key,"edit").get("allowed"));
        assertEquals("Global",governance.policy(null).path("instructions").asText());
        panel.switchTo(selection.active(),1L,null);
        apply("update_job_status",Map.of("id",job,"status","paused"));
        assertEquals(false,governance.check(key,"edit").get("allowed"));
        undo();
        assertEquals(true,governance.check(key,"edit").get("allowed"));
        panel.ownerAction(1,job,selection.revision(),"archive_job",mapper.createObjectNode());
        assertEquals(false,governance.check(key,"command").get("allowed"));
    }
    @Test void completionEvidence() throws Exception {
        long job=create();
        var data=mapper.createObjectNode().put("id",job).put("status","done");
        assertThrows(IllegalArgumentException.class,()->panel.propose("update_job_status",data,"test"));
        data.put("verify","Checks passed");
        assertThrows(IllegalArgumentException.class,()->panel.propose("update_job_status",data,"test"));
        apply("update_job_status",data.put("discoveries","One detail"));
        assertTrue(call("list_jobs",Map.of()).toString().contains("One detail"));
    }

    @Test void independentPermissionRevision() throws Exception {
        long original=(Long)panel.board(null).get("permissionRevision");
        create();
        panel.permissions(1,original,List.of("add_idea"));
        assertEquals(original+1,panel.permissionRevision(1));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                ()->panel.permissions(1,original,List.of()));
        panel.switchTo(1L,null,"Separated");
        assertEquals(0L,panel.permissionRevision(selection.active()));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                ()->panel.permissions(1,original+1,List.of()));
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
        propose("add_idea",Map.of("text","Outside","projectId",1));
        propose("add_idea",Map.of("text","Other"));
        panel.switchTo(selection.active(),1L,null);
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

    @Test void deletingSelectedChangesTimestampAndUndoRestores() throws Exception {
        long job=create();
        selection.set(1L,List.of(job),selection.version(1L));
        var before=call("get_selected_jobs",Map.of());
        apply("delete_job",Map.of("id",job));
        var after=call("get_selected_jobs",Map.of());
        assertEquals(0,after.get("count").asInt());
        assertNotEquals(before.get("selectionChangedAt"),after.get("selectionChangedAt"));
        undo();
        assertEquals(List.of(job),selection.ids(1L));
        apply("clear_selection",Map.of());
        assertTrue(selection.ids(1L).isEmpty());
        undo();
        assertEquals(List.of(job),selection.ids(1L));
    }

    @Test void unchangedBoardSendsNoBodyAndStaleTabLoses() throws Exception {
        long a=create(),b=create(),version=selection.version(1L);
        var board=panel.board(null);
        var response=mvc.perform(get("/api/board?since="+board.get("revision"))).andReturn().getResponse();
        assertEquals(204,response.getStatus());
        assertEquals(0,response.getContentAsByteArray().length);
        var gate=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)){
            var actions=new ArrayList<Future<Integer>>();
            for(long id:List.of(a,b))actions.add(pool.submit(()->{
                gate.await();
                return mvc.perform(put("/api/selection").header("Origin","http://localhost:5173")
                    .header("X-Panel-Action","panel").contentType("application/json")
                    .content(mapper.writeValueAsBytes(Map.of("ids",List.of(id),"version",version,"projectId",1))))
                    .andReturn().getResponse().getStatus();
            }));
            gate.countDown();
            assertEquals(Set.of(200,409),Set.of(actions.get(0).get(),actions.get(1).get()));
        }
        assertEquals(1,selection.ids(1L).size());
        assertEquals(version+1,selection.version(1L));
        assertNotNull(panel.board((Long)board.get("revision")));
    }

    @Test void noSilentThousandIdLimit() {
        db.update("insert into jobs(title,plan,status,created_at,updated_at) select 'j','p','planned',now(),now() from generate_series(1,1005)");
        var ids=db.queryForList("select id from jobs order by id desc",Long.class);
        assertEquals(1005,ids.size());
        assertEquals(ids,selection.set(1L,ids,selection.version(1L)).get("ids"));
        assertEquals(List.of(),selection.set(1L,List.of(),selection.version(1L)).get("ids"));
    }

    @Test void backlogStopsLinkedExecution() throws Exception {
        String key="codex-cccccccccccccccc";
        long id=apply("create_job",Map.of("projectId",1,"session",key,"title","Active","plan","Example","status","inprogress"));
        assertEquals(true,governance.check(key,"command").get("allowed"));
        panel.ownerAction(1,id,selection.revision(),"update_job_status",mapper.createObjectNode().put("status","backlog"));
        assertEquals(false,governance.check(key,"command").get("allowed"));
        assertNull(governance.check(key,"command").get("jobId"));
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
        long revision=selection.revision();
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
        long revision=selection.revision();
        statusMigration.run(null);
        assertEquals(revision,selection.revision());
        assertEquals("inprogress",call("list_jobs",Map.of()).at("/0/status").asText());
        assertEquals(notes,call("list_jobs",Map.of()).at("/0/notes"));
        assertEquals("return_to_progress",panel.history(null,1L).getFirst().get("operation"));
        assertEquals(false,panel.history(null,1L).getFirst().get("canUndo"));
    }

    private Map<String,Object> doneRequest(long job) {
        return Map.of("id",job,"status","done","verify","Synthetic check","discoveries","None");
    }

    @Test void doneRequiresCoverageForEachBlocker() throws Exception {
        long job=create();
        var done=mapper.valueToTree(doneRequest(job));
        apply("add_blocker",Map.of("id",job,"text","First"));
        String first=call("list_jobs",Map.of()).at("/0/notes/0/id").asText();
        assertThrows(IllegalArgumentException.class,()->panel.ownerAction(1,job,selection.revision(),"update_job_status",done));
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
        panel.ownerAction(1,id,selection.revision(),"update_job_status",mapper.createObjectNode().put("status","blocked"));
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
    @Test void projectSeparationAndStaleWrites() throws Exception {
        long first=create();
        selection.set(1L,List.of(first),selection.version(1));
        long v=selection.version(1);
        long request=propose("create_project",Map.of("name","Second"));
        assertEquals(1,call("list_projects",Map.of()).size());
        assertEquals(200,browser("requests/"+request+"/approve"));
        long second=call("get_request",Map.of("id",request)).get("createdProjectId").asLong();
        long other=propose("create_job",Map.of("projectId",second,"title","Other","plan","Other plan"));
        assertTrue(((List<?>)panel.board(null).get("pending")).isEmpty());
        assertEquals(409,browser("requests/"+other+"/approve"));
        panel.switchTo(1L,second,null);
        assertThrows(IllegalArgumentException.class,()->panel.switchTo(second,null," second "));
        assertTrue(call("list_jobs",Map.of()).isEmpty());
        assertTrue(panel.history(null,second).isEmpty());
        assertEquals(1,call("get_selected_jobs",Map.of("projectId",1)).get("count").asInt());
        assertEquals(0,call("get_selected_jobs",Map.of()).get("count").asInt());
        assertEquals(200,browser("requests/"+other+"/approve"));
        long job=call("list_jobs",Map.of()).at("/0/id").asLong();
        assertNotEquals(first,job);
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->selection.set(1L,List.of(),v));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->selection.set(second,List.of(first),selection.version(second)));
        assertThrows(IllegalArgumentException.class,()->panel.propose("delete_job",mapper.valueToTree(Map.of("id",first)),"test"));
        selection.set(second,List.of(job),selection.version(second));
        apply("clear_selection",Map.of());
        assertEquals(List.of(first),selection.ids(1));
        panel.switchTo(second,1L,null);
        assertEquals(v,selection.version(1));
        assertEquals(1,panel.history(null,1L).size());
        assertEquals(first,call("list_jobs",Map.of()).at("/0/id").asLong());
    }

    @Test void removedMoveCannotTransferJobsIdeasOrSelection() throws Exception {
        apply("add_idea",Map.of("text","Global search"));
        assertTrue(call("list_jobs",Map.of()).isEmpty());
        panel.addIdea(1L,"global search");
        assertEquals(1,call("list_ideas",Map.of()).size());
        long first=create();
        assertThrows(IllegalArgumentException.class,()->panel.propose("add_job_note",
            mapper.valueToTree(Map.of("id",first,"kind","idea","text","no")),"test"));
        selection.set(1L,List.of(first),selection.version(1));
        panel.switchTo(1L,null,"Destination");
        long second=selection.active();
        panel.switchTo(second,1L,null);
        assertThrows(IllegalArgumentException.class,()->panel.propose("move_job",
            mapper.valueToTree(Map.of("id",first,"targetProjectId",second)),"test"));
        assertEquals(404,mvc.perform(post("/api/jobs/"+first+"/move")
            .header("Origin","http://localhost:5173").header("X-Panel-Action","panel")
            .contentType("application/json").content("{\"projectId\":1,\"targetProjectId\":"+second+"}"))
            .andReturn().getResponse().getStatus());
        assertTrue(selection.ids(1).contains(first));
        assertTrue(selection.ids(second).isEmpty());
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
