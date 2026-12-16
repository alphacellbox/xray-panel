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
    long latest(){return ((Number)panel.history(null).getFirst().get("id")).longValue();}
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
        assertTrue(panel.history(null).getFirst().get("actor").toString().startsWith("Codex-test"));
        var change=propose("edit_job",Map.of("id",job,"title","stale"));
        apply("update_job_status",Map.of("id",job,"status","running"));
        assertEquals(409,browser("requests/"+change+"/approve"));
        undo();
        assertEquals("planned",call("list_jobs",Map.of()).at("/0/status").asText());
        assertEquals(409,browser("history/"+latest()+"/undo"));
    }

    @Test void deletingSelectedChangesTimestampAndUndoRestores() throws Exception {
        long job=create();
        selection.set(List.of(job),selection.version());
        var before=call("get_selected_jobs",Map.of());
        apply("delete_job",Map.of("id",job));
        var after=call("get_selected_jobs",Map.of());
        assertEquals(0,after.get("count").asInt());
        assertNotEquals(before.get("selectionChangedAt"),after.get("selectionChangedAt"));
        undo();
        assertEquals(List.of(job),selection.ids());
        apply("clear_selection",Map.of());
        assertTrue(selection.ids().isEmpty());
        undo();
        assertEquals(List.of(job),selection.ids());
    }

    @Test void unchangedBoardSendsNoBodyAndStaleTabLoses() throws Exception {
        long a=create(),b=create(),version=selection.version();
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
                    .content(mapper.writeValueAsBytes(Map.of("ids",List.of(id),"version",version))))
                    .andReturn().getResponse().getStatus();
            }));
            gate.countDown();
            assertEquals(Set.of(200,409),Set.of(actions.get(0).get(),actions.get(1).get()));
        }
        assertEquals(1,selection.ids().size());
        assertEquals(version+1,selection.version());
        assertNotNull(panel.board((Long)board.get("revision")));
    }

    @Test void noSilentThousandIdLimit() {
        db.update("insert into jobs(title,plan,status,created_at,updated_at) select 'j','p','planned',now(),now() from generate_series(1,1005)");
        var ids=db.queryForList("select id from jobs order by id desc",Long.class);
        assertEquals(1005,ids.size());
        assertEquals(ids,selection.set(ids,selection.version()).get("ids"));
        assertEquals(List.of(),selection.set(List.of(),selection.version()).get("ids"));
    }

    @Test void notesAndUndoPreserveJob() throws Exception {
        long job=create();
        for(String kind:List.of("blocker","idea","discovery","missing","unfinished"))
            apply("add_job_note",Map.of("id",job,"kind",kind,"text","fixture"));
        var notes=call("list_jobs",Map.of()).at("/0/notes");
        assertEquals(5,notes.size());
        apply("add_job_note",Map.of("id",job,"kind","workaround","text","test","blockerId",notes.get(0).get("id").asText()));
        assertEquals(6,call("list_jobs",Map.of()).at("/0/notes").size());
        undo();
        assertEquals(notes,call("list_jobs",Map.of()).at("/0/notes"));
    }
}
