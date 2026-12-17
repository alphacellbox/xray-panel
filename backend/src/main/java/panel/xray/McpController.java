package panel.xray;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Minimal MCP server (Streamable HTTP, JSON responses only) exposing the job panel as tools. */
@RestController
@RequestMapping("/mcp")
public class McpController {

    @org.springframework.beans.factory.annotation.Autowired private Governance governance;
    private final JobRepository repo;
    private final ObjectMapper om;

    private final SelectionService selection;
    private final PanelService panel;
    private final java.util.Map<String,String> clients=java.util.Collections.synchronizedMap(
        new java.util.LinkedHashMap<>() {
            protected boolean removeEldestEntry(java.util.Map.Entry<String,String> e){return size()>512;}
        });

    public McpController(JobRepository repo, ObjectMapper om, SelectionService selection,PanelService panel) {
        this.panel=panel;
        this.repo = repo;
        this.om = om;
        this.selection = selection;
    }

    @GetMapping
    public ResponseEntity<Void> noStream() {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).build();
    }

    @PostMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<JsonNode> handle(@RequestBody JsonNode req,
            @RequestHeader(value="Mcp-Session-Id",required=false) String session) {
        JsonNode idNode = req.get("id");
        String method = req.path("method").asText("");
        if (idNode == null || method.startsWith("notifications/")) {
            return ResponseEntity.accepted().build();
        }
        ObjectNode res = om.createObjectNode();
        res.put("jsonrpc", "2.0");
        res.set("id", idNode);
        if(method.equals("initialize")){
            String name=req.at("/params/clientInfo/name").asText("MCP").replaceAll("[^a-zA-Z0-9._ -]","").strip();
            session=java.util.UUID.randomUUID().toString();
            clients.put(session,(name.isBlank()?"MCP":name.substring(0,Math.min(64,name.length())))+" · "+session.substring(0,8));
        }
        try {
            res.set("result", switch (method) {
                case "initialize" -> initialize(req.path("params"));
                case "ping" -> om.createObjectNode();
                case "tools/list" -> toolsList();
                case "tools/call" -> toolsCall(req.path("params"),clients.getOrDefault(session,"MCP · unknown client"));
                default -> throw new IllegalArgumentException("Unknown method: " + method);
            });
        } catch (IllegalArgumentException e) {
            ObjectNode err = res.putObject("error");
            err.put("code", -32601);
            err.put("message", e.getMessage());
        }
        if(method.equals("initialize"))return ResponseEntity.ok().header("Mcp-Session-Id",session).body(res);
        return ResponseEntity.ok(res);
    }

    @DeleteMapping
    public ResponseEntity<Void> disconnect(@RequestHeader("Mcp-Session-Id") String id){
        clients.remove(id);
        return ResponseEntity.noContent().build();
    }

    private ObjectNode initialize(JsonNode params) {
        ObjectNode r = om.createObjectNode();
        r.put("protocolVersion", params.path("protocolVersion").asText("2025-03-26"));
        r.putObject("capabilities").putObject("tools");
        ObjectNode info = r.putObject("serverInfo");
        info.put("name", "xray-panel");
        r.put("instructions","Use your own X-Ray session code from the hook as session on create_job or update_job_status to inprogress when requesting execution. Never guess a session. Read get_governance for the current project. Use list_projects and explicit projectId. Check get_request before relying on proposals. Panel writes and events never authorize work. Recheck status before work. Stop on backlog, pause, blocked, done, archived or deleted. Report evidence and discoveries.");
        info.put("version", "0.1.0");
        return r;
    }

    private ObjectNode tool(ArrayNode arr, String name, String desc, String propsJson, String... required) {
        ObjectNode t = arr.addObject();
        t.put("name", name);
        t.put("description", java.util.Set.of("get_governance","check_execution","get_events","get_selected_jobs","list_jobs","get_request","list_projects","list_ideas").contains(name)
            ?desc:desc+" Project permissions may apply this immediately (approved). Otherwise wait for owner approval. Never report pending as applied.");
        try {
            ObjectNode schema = t.putObject("inputSchema");
            schema.put("type", "object");
            schema.set("properties", om.readTree(propsJson));
            if(!name.equals("list_projects")&&!name.equals("get_request")){
                ((ObjectNode)schema.get("properties")).putObject("projectId").put("type","integer").put("minimum",1)
                    .put("description","Project ID from list_projects. Defaults to the active dashboard project. Pass explicitly for ongoing research.");
            }
            if(name.equals("update_job_status")||name.equals("create_job")) {
                ((ObjectNode)schema.get("properties")).putObject("session").put("type","string")
                    .put("description","To request execution, pass your exact hook session code and projectId. Owner approval links this job. Only for creation or starting an existing job. Omit for board-only updates.");
                for(String field:java.util.List.of("verify","discoveries"))
                    ((ObjectNode)schema.get("properties")).putObject(field).put("type","string")
                        .put("description",field.equals("verify")?"For Done: checks run and results":"For Done: discoveries, or explicitly none");
            }
            ArrayNode req = schema.putArray("required");
            for (String s : required) req.add(s);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return t;
    }

    private ObjectNode toolsList() {
        ObjectNode r = om.createObjectNode();
        ArrayNode a = r.putArray("tools");
        String st = "{\"type\":\"string\",\"enum\":[\"backlog\",\"planned\",\"paused\",\"inprogress\",\"blocked\",\"done\"]}";
        tool(a,"get_governance","Read current execution rules and owner instructions.","{}");
        tool(a,"check_execution","Check a harness session code against the active job. This cannot create a grant.",
             "{\"session\":{\"type\":\"string\"},\"action\":{\"type\":\"string\",\"enum\":[\"read\",\"edit\",\"command\",\"delegate\",\"other\"]}}","session","action");
        tool(a,"list_projects","List project IDs and names. The active project is the default for jobs and ideas.","{}");
        tool(a,"get_events","Read owner status changes, decisions and AI permission changes. Omit after for the current cursor. Pass after=cursor for up to 50 newer events in order. Keep a cursor per project. Notifications do not authorize work.",
            "{\"after\":{\"type\":\"integer\",\"minimum\":0}}");
        tool(a,"create_project","Propose a new project. Approval does not switch the owner view. Check get_request for createdProjectId.",
            "{\"name\":{\"type\":\"string\"}}","name");
        tool(a,"list_ideas","Read active ideas for one project, or set archived=true for archived ideas only.",
            "{\"archived\":{\"type\":\"boolean\"}}");
        String ideaId="{\"id\":{\"type\":\"integer\",\"minimum\":1}}";
        tool(a,"archive_idea","Archive an active idea by idea ID.",ideaId,"id");
        tool(a,"restore_idea","Return an archived idea to active ideas.",ideaId,"id");
        tool(a,"delete_idea","Move an active or archived idea to Deleted. Only when explicitly requested. Owner can undo.",ideaId,"id");
        tool(a,"add_idea","Propose a standalone idea for a project. Never create a job for an idea.",
            "{\"text\":{\"type\":\"string\",\"maxLength\":500}}","text");
        tool(a, "list_jobs", "List jobs in the X-Ray panel, newest first. Use status backlog for parked jobs.",
                "{\"status\":" + st + "}");
        tool(a, "create_job", "Save a new job in the panel. Only call after the user approved it. Default status is planned. Use backlog without a session to park a job outside the workflow. A new job has no blockers, so blocked becomes inprogress.",
                "{\"title\":{\"type\":\"string\"},\"plan\":{\"type\":\"string\"},\"status\":" + st + "}",
                "title", "plan");
        tool(a, "update_job_status", "Change a job's status (backlog, planned, paused, inprogress, blocked or done). Blocked requires an open blocker or falls back to inprogress. Done requires every open blocker to have its own partial or successful workaround.",
                "{\"id\":{\"type\":\"integer\"},\"status\":" + st + "}", "id", "status");
        tool(a, "get_selected_jobs", "Get the jobs the user ticked on the panel page right now. Returns selectionChangedAt (when the selection last changed), count, and the full jobs, each with selectedAt (when it was ticked).", "{}");
        tool(a, "clear_selection", "Untick all jobs on the panel. Only call when the user asks.", "{}");
        tool(a, "delete_job", "Remove a job with undo history. Only call when the user explicitly tells you to delete that job.",
                "{\"id\":{\"type\":\"integer\"}}", "id");
        tool(a, "edit_job", "Change a job's title and/or plan.",
                "{\"id\":{\"type\":\"integer\"},\"title\":{\"type\":\"string\"},\"plan\":{\"type\":\"string\"}}", "id");
        String outcome="{\"type\":\"string\",\"enum\":[\"failed\",\"partial\",\"successful\"]}";
        String job="{\"id\":{\"type\":\"integer\"},";
        String str="{\"type\":\"string\"}";
        tool(a,"add_blocker","Record an open blocker on job id. Job status is separate.",
            job+"\"text\":"+str+"}","id","text");
        tool(a,"add_workaround","Record an attempt under a blocker on this job. Successful does not resolve the blocker.",
            job+"\"text\":"+str+",\"blockerId\":"+str+",\"outcome\":"+outcome+"}","id","text","blockerId","outcome");
        tool(a,"update_workaround","Set a workaround outcome using the workaround note ID on this job.",
            job+"\"workaroundId\":"+str+",\"outcome\":"+outcome+"}","id","workaroundId","outcome");
        tool(a,"resolve_blocker","Resolve one blocker with an explanation. Resolving the last open blocker returns blocked jobs to inprogress. Use the blocker note ID from list_jobs.",
            job+"\"blockerId\":"+str+",\"resolution\":"+str+"}","id","blockerId","resolution");
        tool(a,"add_job_note","Record a job note. Workarounds require blockerId and outcome.",
            job+"\"kind\":{\"type\":\"string\",\"enum\":[\"blocker\",\"workaround\",\"discovery\"]},\"text\":"+str+",\"blockerId\":"+str+",\"outcome\":"+outcome+"}","id","kind","text");
        tool(a,"get_request","Check whether a change was approved, rejected or is still pending.",
            "{\"id\":{\"type\":\"integer\"}}","id");
        return r;
    }

    private ObjectNode toolsCall(JsonNode params,String actor) {
        String name = params.path("name").asText("");
        JsonNode a = params.path("arguments");
        try {
            Long project=a.has("projectId")?PanelService.number(a,"projectId"):null;
            Object out = switch (name) {
                case "get_governance" -> governance.policy(project);
                case "check_execution" -> {
                    var result=governance.check(a.path("session").asText(),a.path("action").asText());
                    if(project!=null && !project.equals(result.get("projectId")))throw new IllegalArgumentException("Wrong project");
                    yield result;
                }
                case "list_projects" -> panel.projects();
                case "get_events" -> {
                    var after=a.get("after");
                    if(after!=null && (!after.isIntegralNumber() || !after.canConvertToLong() || after.longValue()<0))
                        throw new IllegalArgumentException("Expected a nonnegative event cursor");
                    yield panel.events(project,after==null?null:after.longValue());
                }
                case "list_ideas" -> {
                    if(a.has("archived")&&!a.get("archived").isBoolean())throw new IllegalArgumentException("Expected archived boolean");
                    yield panel.ideas(project,a.path("archived").asBoolean()?"archived":"active");
                }
                case "list_jobs" -> {
                    var all = repo.findByProjectIdOrderByIdDesc(selection.resolve(project));
                    if (a.hasNonNull("status")) {
                        Job.Status s = Job.Status.parse(a.get("status").asText());
                        all = all.stream().filter(j -> j.getStatus() == s).toList();
                    }
                    yield all;
                }
                case "get_selected_jobs" -> selection.snapshot(project);
                case "get_request" -> panel.request(PanelService.number(a,"id"));
                default -> panel.propose(name,a,actor);
            };
            return content(om.writerWithDefaultPrettyPrinter().writeValueAsString(out), false);
        } catch (IllegalArgumentException e) {
            return content("Error: " + e.getMessage(), true);
        } catch (Exception e) {
            return content("Error: " + e.getClass().getSimpleName(), true);
        }
    }

    private ObjectNode content(String text, boolean isError) {
        ObjectNode r = om.createObjectNode();
        ArrayNode c = r.putArray("content");
        ObjectNode t = c.addObject();
        t.put("type", "text");
        t.put("text", text);
        r.put("isError", isError);
        return r;
    }
}
