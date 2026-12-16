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

    private final JobRepository repo;
    private final ObjectMapper om;

    private final SelectionService selection;

    public McpController(JobRepository repo, ObjectMapper om, SelectionService selection) {
        this.repo = repo;
        this.om = om;
        this.selection = selection;
    }

    @GetMapping
    public ResponseEntity<Void> noStream() {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).build();
    }

    @PostMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<JsonNode> handle(@RequestBody JsonNode req) {
        JsonNode idNode = req.get("id");
        String method = req.path("method").asText("");
        if (idNode == null || method.startsWith("notifications/")) {
            return ResponseEntity.accepted().build();
        }
        ObjectNode res = om.createObjectNode();
        res.put("jsonrpc", "2.0");
        res.set("id", idNode);
        try {
            res.set("result", switch (method) {
                case "initialize" -> initialize(req.path("params"));
                case "ping" -> om.createObjectNode();
                case "tools/list" -> toolsList();
                case "tools/call" -> toolsCall(req.path("params"));
                default -> throw new IllegalArgumentException("Unknown method: " + method);
            });
        } catch (IllegalArgumentException e) {
            ObjectNode err = res.putObject("error");
            err.put("code", -32601);
            err.put("message", e.getMessage());
        }
        return ResponseEntity.ok(res);
    }

    private ObjectNode initialize(JsonNode params) {
        ObjectNode r = om.createObjectNode();
        r.put("protocolVersion", params.path("protocolVersion").asText("2025-03-26"));
        r.putObject("capabilities").putObject("tools");
        ObjectNode info = r.putObject("serverInfo");
        info.put("name", "xray-panel");
        info.put("version", "0.1.0");
        return r;
    }

    private ObjectNode tool(ArrayNode arr, String name, String desc, String propsJson, String... required) {
        ObjectNode t = arr.addObject();
        t.put("name", name);
        t.put("description", desc);
        try {
            ObjectNode schema = t.putObject("inputSchema");
            schema.put("type", "object");
            schema.set("properties", om.readTree(propsJson));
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
        String st = "{\"type\":\"string\",\"enum\":[\"planned\",\"running\",\"done\"]}";
        tool(a, "list_jobs", "List jobs in the X-Ray panel, newest first. Optional status filter.",
                "{\"status\":" + st + "}");
        tool(a, "create_job", "Save a new job in the panel. Only call after the user approved it. Default status is planned.",
                "{\"title\":{\"type\":\"string\"},\"plan\":{\"type\":\"string\"},\"status\":" + st + "}",
                "title", "plan");
        tool(a, "update_job_status", "Change a job's status (planned, running or done).",
                "{\"id\":{\"type\":\"integer\"},\"status\":" + st + "}", "id", "status");
        tool(a, "get_selected_jobs", "Get the jobs the user ticked on the panel page right now. Returns selectionChangedAt (when the selection last changed), count, and the full jobs, each with selectedAt (when it was ticked).", "{}");
        tool(a, "clear_selection", "Untick all jobs on the panel. Only call when the user asks.", "{}");
        tool(a, "delete_job", "Permanently delete a job. Only call when the user explicitly tells you to delete that job.",
                "{\"id\":{\"type\":\"integer\"}}", "id");
        tool(a, "edit_job", "Change a job's title and/or plan.",
                "{\"id\":{\"type\":\"integer\"},\"title\":{\"type\":\"string\"},\"plan\":{\"type\":\"string\"}}", "id");
        return r;
    }

    private ObjectNode toolsCall(JsonNode params) {
        String name = params.path("name").asText("");
        JsonNode a = params.path("arguments");
        try {
            Object out = switch (name) {
                case "list_jobs" -> {
                    var all = repo.findAllByOrderByIdDesc();
                    if (a.hasNonNull("status")) {
                        Job.Status s = Job.Status.valueOf(a.get("status").asText());
                        all = all.stream().filter(j -> j.getStatus() == s).toList();
                    }
                    yield all;
                }
                case "get_selected_jobs" -> selection.snapshot();
                case "clear_selection" -> java.util.Map.of("cleared", selection.clear());
                case "delete_job" -> {
                    Job j = find(a);
                    repo.delete(j);
                    yield java.util.Map.of("deleted", j.getId(), "title", j.getTitle());
                }
                case "create_job" -> {
                    String title = need(a, "title");
                    String plan = need(a, "plan");
                    if (title.length() > 200) throw new IllegalArgumentException("title is longer than 200 characters");
                    Job j = new Job();
                    j.setTitle(title);
                    j.setPlan(plan);
                    if (a.hasNonNull("status")) j.setStatus(Job.Status.valueOf(a.get("status").asText()));
                    yield repo.save(j);
                }
                case "update_job_status" -> {
                    Job j = find(a);
                    j.setStatus(Job.Status.valueOf(need(a, "status")));
                    yield repo.save(j);
                }
                case "edit_job" -> {
                    Job j = find(a);
                    if (a.hasNonNull("title")) {
                        String t = need(a, "title");
                        if (t.length() > 200) throw new IllegalArgumentException("title is longer than 200 characters");
                        j.setTitle(t);
                    }
                    if (a.hasNonNull("plan")) j.setPlan(need(a, "plan"));
                    yield repo.save(j);
                }
                default -> throw new IllegalArgumentException("Unknown tool: " + name);
            };
            return content(om.writerWithDefaultPrettyPrinter().writeValueAsString(out), false);
        } catch (IllegalArgumentException e) {
            return content("Error: " + e.getMessage(), true);
        } catch (Exception e) {
            return content("Error: " + e.getClass().getSimpleName(), true);
        }
    }

    private Job find(JsonNode a) {
        if (!a.hasNonNull("id")) throw new IllegalArgumentException("id is required");
        return repo.findById(a.get("id").asLong())
                .orElseThrow(() -> new IllegalArgumentException("No job with id " + a.get("id").asLong()));
    }

    private String need(JsonNode a, String k) {
        String v = a.path(k).asText("").trim();
        if (v.isEmpty()) throw new IllegalArgumentException(k + " is required");
        return v;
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
