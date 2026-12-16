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
        db.update("delete from panel_requests");
        db.update("delete from panel_history");
        db.update("delete from jobs");
        db.update("delete from panel_ideas");
        db.update("update panel_state set active_project=1");
        db.update("delete from panel_projects where id<>1");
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
        if(!process.waitFor(75, TimeUnit.SECONDS)){
            process.destroyForcibly();
            fail("Browser timed out. See "+log);
        }
        var result=java.nio.file.Files.readString(log);
        assertEquals(0,process.exitValue(),result);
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
        for(String kind:List.of("blocker","discovery","missing","unfinished"))
            apply("add_job_note",Map.of("id",job,"kind",kind,"text","fixture"));
        var notes=call("list_jobs",Map.of()).at("/0/notes");
        assertEquals(4,notes.size());
        apply("add_job_note",Map.of("id",job,"kind","workaround","text","test","outcome","partial","blockerId",notes.get(0).get("id").asText()));
        assertEquals(5,call("list_jobs",Map.of()).at("/0/notes").size());
        undo();
        assertEquals(notes,call("list_jobs",Map.of()).at("/0/notes"));
    }

    @Autowired IdeaMigration migration;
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
        assertEquals("unfinished",call("list_jobs",Map.of()).at("/0/notes/0/kind").asText());
    }
}
