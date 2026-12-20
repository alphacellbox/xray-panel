package panel.xray;

import java.util.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;
import org.springframework.web.server.ResponseStatusException;

/** Local browser API. MCP can propose changes but has no approval or undo tool. */
@RestController
@RequestMapping("/api")
@CrossOrigin(origins={"http://localhost:5173","http://127.0.0.1:5173"},
    methods={RequestMethod.GET,RequestMethod.PUT,RequestMethod.POST})
public class JobController {
    public record SelectionInput(List<Long> ids,Long version,Long projectId) {}
    private final JobRepository jobs;
    private final SelectionService selection;
    private final PanelService panel;

    public JobController(JobRepository jobs,SelectionService selection,PanelService panel){
        this.jobs=jobs;this.selection=selection;this.panel=panel;
    }

    @GetMapping("/health")
    public Map<String,Object> health(){
        return Map.of("app","xray-panel","revision",selection.revision());
    }
    @GetMapping("/jobs")
    public List<Job> list(){return jobs.findByProjectIdOrderByIdDesc(selection.active());}
    @GetMapping("/selection")
    public List<Long> selection(){return selection.ids(selection.active());}
    @GetMapping("/board")
    public ResponseEntity<Map<String,Object>> board(@RequestParam(required=false) Long since){
        var result=panel.board(since);
        return result==null?ResponseEntity.noContent().build():ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }
    @GetMapping("/alerts")
    public ResponseEntity<List<Map<String,Object>>> alerts(@RequestParam long after){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(panel.alerts(after));
    }
    @GetMapping("/history")
    public List<Map<String,Object>> history(@RequestParam(required=false) Long before,@RequestParam(required=false) Long projectId){
        return panel.history(before,projectId);
    }
    @GetMapping("/jobs/{id}/activity")
    public ResponseEntity<?> activity(@PathVariable long id,@RequestParam long projectId,@RequestParam(required=false) Long before){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(panel.activity(projectId,id,before,true));
    }

    private void browser(String origin,String header){
        if(!Set.of("http://localhost:5173","http://127.0.0.1:5173").contains(origin)||!"panel".equals(header))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    public record ProjectInput(Long projectId,Long targetProjectId,String name,String text){}
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Void> invalid(){return ResponseEntity.badRequest().build();}

    @org.springframework.beans.factory.annotation.Autowired private Governance governance;
    @PostMapping("/gaps")
    public void gapAction(@RequestBody com.fasterxml.jackson.databind.JsonNode input,
            @RequestHeader("Origin") String origin,@RequestHeader("X-Panel-Action") String header){
        browser(origin,header);
        panel.gapAction(input);
    }
    @PostMapping("/governance")
    public void governance(@RequestBody com.fasterxml.jackson.databind.JsonNode input,
                           @RequestHeader("Origin") String origin,@RequestHeader("X-Panel-Action") String header){
        browser(origin,header);
        governance.save(input);
    }

    public record PermissionInput(Long projectId,Long permissionRevision,List<String> actions,Boolean autoMode){}
    @PostMapping("/ai-permissions")
    public void permissions(@RequestBody PermissionInput input,@RequestHeader("Origin") String origin,
            @RequestHeader("X-Panel-Action") String header){
        browser(origin,header);
        if(input.projectId()==null || input.permissionRevision()==null)throw new IllegalArgumentException();
        panel.permissions(input.projectId(),input.permissionRevision(),input.actions(),input.autoMode());
    }

    @PostMapping("/project")
    public void changeProject(@RequestBody ProjectInput input,@RequestHeader("Origin") String origin,
            @RequestHeader("X-Panel-Action") String header){
        browser(origin,header);
        panel.switchTo(input.projectId(),input.targetProjectId(),input.name());
    }
    @PostMapping("/project/manage")
    public void manageProject(@RequestBody com.fasterxml.jackson.databind.JsonNode input,
            @RequestHeader("Origin") String origin,@RequestHeader("X-Panel-Action") String header){
        browser(origin,header);
        panel.manageProject(input);
    }
    @PostMapping("/project/folder")
    public void manageFolder(@RequestBody com.fasterxml.jackson.databind.JsonNode input,
            @RequestHeader("Origin") String origin,@RequestHeader("X-Panel-Action") String header){
        browser(origin,header);
        panel.manageFolder(input);
    }
    @PostMapping("/backlog")
    public void addBacklog(@RequestBody com.fasterxml.jackson.databind.JsonNode input,
            @RequestHeader("Origin") String origin,@RequestHeader("X-Panel-Action") String header){
        browser(origin,header);
        panel.addBacklog(PanelService.number(input,"projectId"),input);
    }

    @PostMapping("/ideas")
    public void addIdea(@RequestBody ProjectInput input,@RequestHeader("Origin") String origin,
            @RequestHeader("X-Panel-Action") String header){
        browser(origin,header);
        panel.addIdea(input.projectId(),input.text());
    }
    @PostMapping("/ideas/{id}/action")
    public void ideaAction(@PathVariable long id,@RequestBody com.fasterxml.jackson.databind.JsonNode input,
            @RequestHeader("Origin") String origin,@RequestHeader("X-Panel-Action") String header){
        browser(origin,header);
        panel.ownerIdea(PanelService.number(input,"projectId"),id,PanelService.number(input,"revision"),input.path("action").asText(),input);
    }
    @PostMapping("/jobs/{id}/action")
    public void ownerAction(@PathVariable long id,@RequestBody com.fasterxml.jackson.databind.JsonNode input,
            @RequestHeader("Origin") String origin,@RequestHeader("X-Panel-Action") String header){
        browser(origin,header);
        var revision=input.path("revision");
        if(!revision.isIntegralNumber()||!revision.canConvertToLong())throw new IllegalArgumentException();
        panel.ownerAction(PanelService.number(input,"projectId"),id,revision.asLong(),input.path("action").asText(),input);
    }

    @PutMapping("/selection")
    public Map<String,Object> setSelection(@RequestBody SelectionInput input,@RequestHeader("Origin") String origin,
            @RequestHeader("X-Panel-Action") String header){
        browser(origin,header);
        return selection.set(input.projectId(),input.ids(),input.version());
    }

    @PostMapping("/requests/{id}/{action}")
    public Map<String,Object> decide(@PathVariable long id,@PathVariable String action,@RequestHeader("Origin") String origin,
            @RequestParam(required=false) Long projectId,
            @RequestHeader("X-Panel-Action") String header){
        browser(origin,header);
        if(!Set.of("approve","reject").contains(action))throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return panel.decide(id,"approve".equals(action),projectId);
    }

    @PostMapping("/history/{id}/undo")
    public void undo(@PathVariable long id,@RequestHeader("Origin") String origin,
            @RequestHeader("X-Panel-Action") String header){
        browser(origin,header);
        panel.undo(id);
    }
}
