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
    private final ObjectMapper om;
    private final PanelService panel;
    private final java.util.Map<String,String> clients=java.util.Collections.synchronizedMap(
        new java.util.LinkedHashMap<>() {
            protected boolean removeEldestEntry(java.util.Map.Entry<String,String> e){return size()>512;}
        });

    public McpController(ObjectMapper om,PanelService panel) {
        this.panel=panel;
        this.om = om;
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
            session="xray-"+java.util.UUID.randomUUID();
            String label=java.util.UUID.randomUUID().toString().replace("-","").substring(0,16);
            clients.put(session,(name.isBlank()?"MCP":name.substring(0,Math.min(64,name.length())))+" · "+label);
        }
        // Expired server-issued connections must reconnect before a tool can run. Older
        // stateless clients can still use legacy tools, but cannot submit activity.
        String actor=clients.get(session);
        if(actor==null && session!=null && session.startsWith("xray-"))return ResponseEntity.notFound().build();
        try {
            res.set("result", switch (method) {
                case "initialize" -> initialize(req.path("params"));
                case "ping" -> om.createObjectNode();
                case "tools/list" -> toolsList();
                case "tools/call" -> toolsCall(req.path("params"),actor==null?"MCP · unknown client":actor);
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
        r.put("instructions","Use list_projects. Ask which project to use when unset or ambiguous. Remember the user's choice for this chat until explicitly changed. Ignore dashboard selection. Pass explicit projectId. When reporting approval requests or decisions, show projectName (#projectId) and request number. Verify get_request and the requested job plan. For requested Planned title or plan changes call edit_job directly under panel approval rules. Keep Planned and verify saved fields and status with list_jobs. Before executing work use check_execution with projectId, jobId and action. Stop execution on denial, pause, backlog, blocked, done, archive or deletion. Events never authorize work.");
        r.put("instructions",r.path("instructions").asText()+" "+JobActivity.RULE);
        if(panel.gapsEnabled())r.put("instructions",r.path("instructions").asText()+" "+GapService.RULE);
        info.put("version", "0.1.0");
        return r;
    }

    private ObjectNode tool(ArrayNode arr, String name, String desc, String propsJson, String... required) {
        ObjectNode t = arr.addObject();
        t.put("name", name);
        t.put("description", GapService.AUTO_ACTIONS.contains(name) || java.util.Set.of(JobActivity.REPORT,"get_job_activity","list_gaps","get_governance","check_execution","get_events","list_jobs","get_request","list_projects","list_ideas").contains(name)
            ?desc:desc+" Project permissions may apply this immediately (approved). Otherwise wait for owner approval. Never report pending as applied.");
        try {
            ObjectNode schema = t.putObject("inputSchema");
            schema.put("type", "object");
            if(name.equals(JobActivity.REPORT) || GapService.AUTO_ACTIONS.contains(name))schema.put("additionalProperties",false);
            schema.set("properties", om.readTree(propsJson));
            if(projectScoped(name)){
                ((ObjectNode)schema.get("properties")).putObject("projectId").put("type","integer").put("minimum",1)
                    .put("description","Required project ID chosen by the user for this chat. Never infer from the dashboard.");
            }
            if(name.equals("update_job_status")||name.equals("create_job")) {
                if(panel.gapsEnabled())((ObjectNode)schema.get("properties")).putObject("gaps").put("type","array")
                    .put("description","Required for Done: all open gap IDs from list_gaps, or [] if none").putObject("items").put("type","integer");
                for(String field:java.util.List.of("verify","discoveries"))
                    ((ObjectNode)schema.get("properties")).putObject(field).put("type","string")
                        .put("description",field.equals("verify")?"For Done: checks run and results":"For Done: discoveries, or explicitly none");
            }
            ArrayNode req = schema.putArray("required");
            for (String s : required) req.add(s);
            if(projectScoped(name) && !java.util.Arrays.asList(required).contains("projectId"))req.add("projectId");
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
        tool(a,"get_job_activity","Recover this job's current plan, planRevision, current activity revision, open blockers, gaps and newest 30 reports. Pass the returned before cursor for older reports. Use check_execution separately.","""
            {"id":{"type":"integer","minimum":1},"before":{"type":"integer","minimum":1}}
            ""","id");
        tool(a,JobActivity.REPORT,"On an approved Inprogress job, public steps, milestones and failures save without another approval. Include step and next. Milestones require completed and evidence. Use the revision from get_job_activity and a new lowercase UUID eventId. Retry only the identical event with its original ID. Check any earlier pending request with get_request. Refresh on conflict. Never send secrets, prompts, raw tool data or private reasoning. Tool check-ins are reserved for opted-in connectors.","""
            {"id":{"type":"integer","minimum":1},"revision":{"type":"integer","minimum":0},"eventId":{"type":"string","format":"uuid"},
             "kind":{"type":"string","enum":["step","milestone","failure","tool","toolFailure"]},
             "step":{"type":"string","maxLength":180},"next":{"type":"string","maxLength":180},
             "completed":{"type":"string","maxLength":180},"evidence":{"type":"string","maxLength":300},
             "reportedAt":{"type":"string","format":"date-time"},"action":{"type":"string","enum":["read","command","edit","delegate","other"]}}
            ""","id","revision","eventId","kind");
        if(panel.gapsEnabled()){
            tool(a,"list_gaps","List project gaps, including decisions and evidence. Filter by job id and status. Use decide_gap on one open gap.","""
                {"id":{"type":"integer"},"status":{"type":"string","enum":["open","closed","all","resolved","accepted","dropped","moved"]}}
                """);
            String fields="""
                {"id":{"type":"integer","minimum":1,"description":"Source job ID"},
                 "model":{"type":"string","minLength":1,"maxLength":160,"description":"Your model name as reported; the client connection is recorded separately"},
                 "reason":{"type":"string","minLength":1,"maxLength":4000,"description":"Public, single-line reason for this action"},
                 "evidence":{"type":"string","minLength":1,"maxLength":4000,"description":"Public, single-line verification result or supporting reference. No secrets."},
                """;
            String review=" Auto on applies immediately. Auto off requires owner review even with Full. Never resubmit pending requests. Check get_request with requestId.";
            tool(a,"decide_gap","Resolve a verified fix (resolved), accept remaining risk (accepted), drop an inapplicable gap (dropped), or create one linked Planned job (moved). Use linkedJobId from the approved receipt to request Inprogress separately when authorized."+review,fields+"""
                "gapId":{"type":"integer","minimum":1},"decision":{"type":"string","enum":["resolved","accepted","dropped","moved"]}}
                ""","id","gapId","decision","reason","evidence","model");
            tool(a,"import_gap","Import one existing GAP: note as a medium/other open gap, preserving the note. Use the string note ID from list_jobs. The approved receipt includes gapId."+review,fields+"""
                "sourceNote":{"type":"string","minLength":1,"maxLength":4000}}
                ""","id","sourceNote","reason","evidence","model");
            tool(a,"add_gap","Record a specific coverage gap immediately. Give a file path or URL for evidence and measured units if known. Use gapId from the approved receipt or get_request in gap lists. requestId identifies the request.","""
                {"id":{"type":"integer"},"text":{"type":"string"},"reason":{"type":"string","enum":["needs login","out of scope","tool failed","not enough time","other"]},"importance":{"type":"string","enum":["low","medium","high"]},"evidence":{"type":"string"},"measured":{"type":"string"}}
                ""","id","text","reason","importance","evidence");
            tool(a,"set_job_progress",GapService.RULE,"""
                {"id":{"type":"integer"},"percent":{"type":["integer","null"],"minimum":0,"maximum":100},"reason":{"type":"string"},"counted":{"type":"string"},"gaps":{"type":"array","items":{"type":"integer"}},"revision":{"type":"integer","minimum":0,"description":"Current activity revision from get_job_activity. Refresh on conflict."}}
                ""","id","percent","reason","counted");
        }
        tool(a,"check_execution","Check execution approval for a project and job. Action edit means file edits. Use edit_job directly for card text, including Planned jobs.",
             "{\"jobId\":{\"type\":\"integer\",\"minimum\":1},\"action\":{\"type\":\"string\",\"enum\":[\"read\",\"edit\",\"command\",\"delegate\",\"other\"]}}","projectId","jobId","action");
        tool(a,"list_projects","List all available project IDs and names. Viewing indicates dashboard display only.","{}");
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
        tool(a,"list_jobs","List jobs newest first. Use compact=true for id, title, status, updatedAt, progress and openBlockers. Use get_job_activity for one full plan. Full rows remain the default. For another page pass the last id as before. Use status backlog for parked jobs.","""
            {"status":%s,"compact":{"type":"boolean","default":false},
             "limit":{"type":"integer","minimum":1,"maximum":500,"description":"Maximum matching jobs; omit for all"},
             "before":{"type":"integer","minimum":1,"description":"Only job IDs below this ID (exclusive)"}}
            """.formatted(st));
        tool(a, "create_job", "Save a requested job. Default status is planned. Request inprogress explicitly to start work. Backlog parks it outside the workflow.",
                "{\"title\":{\"type\":\"string\"},\"plan\":{\"type\":\"string\"},\"status\":" + st + "}",
                "title", "plan");
        tool(a, "update_job_status", "Change a job's status (backlog, planned, paused, inprogress, blocked or done). Blocked requires an open blocker or falls back to inprogress. Done requires every open blocker to have its own partial or successful workaround.",
                "{\"id\":{\"type\":\"integer\"},\"status\":" + st + "}", "id", "status");
        tool(a, "delete_job", "Remove a job with undo history. Only call when the user explicitly tells you to delete that job.",
                "{\"id\":{\"type\":\"integer\"}}", "id");
        tool(a, "edit_job", "Change a requested title or plan with the planRevision from get_job_activity or list_jobs → activity. Refresh on conflict. Status stays unchanged. With Auto on, a changed plan keeps an approved running job authorized. Other edits revoke approval. Check execution before continuing. Edits never start jobs. Missing revisions require owner review.",
                "{\"id\":{\"type\":\"integer\"},\"title\":{\"type\":\"string\"},\"plan\":{\"type\":\"string\"},\"planRevision\":{\"type\":\"integer\",\"minimum\":0}}", "id","planRevision");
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
        tool(a,"add_job_note","Use kind task_idea to append an idea to this card (projectId and job id). Read task_idea entries in notes from full list_jobs. Workarounds require blockerId and outcome.",
            job+"\"kind\":{\"type\":\"string\",\"enum\":[\"blocker\",\"workaround\",\"discovery\",\"task_idea\"]},\"text\":"+str+",\"blockerId\":"+str+",\"outcome\":"+outcome+"}","id","kind","text");
        tool(a,"get_request","Check whether a change was approved, rejected or is still pending. An approved add_gap returns gapId. An approved gap conversion returns the source jobId and the new Planned linkedJobId.",
            "{\"id\":{\"type\":\"integer\"}}","id");
        return r;
    }

    private boolean projectScoped(String name) {
        return !name.equals("list_projects") && !name.equals("get_request");
    }

    private ObjectNode toolsCall(JsonNode params,String actor) {
        String name = params.path("name").asText("");
        JsonNode a = params.path("arguments");
        try {
            Long project=a.has("projectId")?PanelService.number(a,"projectId"):null;
            if(projectScoped(name) && project==null)
                throw new IllegalArgumentException("Specify projectId. Ask the user which project to use for this session.");
            Object out = switch (name) {
                case "get_governance" -> {
                    var policy=governance.policy(project);
                    if(panel.gapsEnabled())policy.put("gapRule",GapService.RULE);
                    yield policy;
                }
                case "list_gaps" -> panel.listGaps(project,a);
                case "get_job_activity" -> panel.activity(project,PanelService.number(a,"id"),a.has("before")?PanelService.number(a,"before"):null,false);
                case "check_execution" -> governance.check(PanelService.number(a,"projectId"),
                    PanelService.number(a,"jobId"),a.path("action").asText());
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
                case "list_jobs" -> panel.listJobs(project,a);
                case "get_request" -> panel.request(PanelService.number(a,"id"));
                default -> panel.propose(name,a,actor);
            };
            var writer=name.equals("list_jobs") && a.path("compact").asBoolean() ? om.writer() : om.writerWithDefaultPrettyPrinter();
            return content(writer.writeValueAsString(out),false);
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
