package panel.xray;

import java.util.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;
import org.springframework.web.server.ResponseStatusException;

/** Local browser API. MCP can propose changes but has no approval or undo tool. */
@RestController
@RequestMapping("/api")
@CrossOrigin(origins={"http://localhost:5173","http://127.0.0.1:5173"},
    methods={RequestMethod.GET,RequestMethod.POST})
public class JobController {
    private final JobRepository jobs;
    private final BoardState boardState;
    private final PanelService panel;

    public JobController(JobRepository jobs,BoardState boardState,PanelService panel){
        this.jobs=jobs;this.boardState=boardState;this.panel=panel;
    }

    @GetMapping("/health")
    public Map<String,Object> health(){
        return Map.of("app","xray-panel","revision",boardState.revision());
    }
    @GetMapping("/jobs")
    public List<Job> list(@RequestParam(required=false) Long projectId){
        return jobs.findByProjectIdOrderByIdDesc(boardState.resolve(projectId));
    }
    @GetMapping("/projects")
    public Map<String,Object> projects(){return panel.projectChoices();}
    @GetMapping("/overview")
    public ResponseEntity<?> overview(){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(panel.overview());
    }
    @PostMapping("/overview")
    public void manageOverview(@RequestBody com.fasterxml.jackson.databind.JsonNode input,
            @RequestHeader("Origin") String origin,@RequestHeader("X-Panel-Action") String header){
        browser(origin,header);
        panel.manageOverview(input);
    }
    @GetMapping("/board")
    public ResponseEntity<Map<String,Object>> board(@RequestParam(required=false) Long since,@RequestParam(required=false) Long projectId){
        var result=panel.board(since,projectId);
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
    public Map<String,Long> changeProject(@RequestBody ProjectInput input,@RequestHeader("Origin") String origin,
            @RequestHeader("X-Panel-Action") String header){
        browser(origin,header);
        return Map.of("projectId",panel.switchTo(input.projectId(),input.targetProjectId(),input.name()));
    }
    @PostMapping("/project/manage")
    public Map<String,Long> manageProject(@RequestBody com.fasterxml.jackson.databind.JsonNode input,
            @RequestHeader("Origin") String origin,@RequestHeader("X-Panel-Action") String header){
        browser(origin,header);
        return Map.of("projectId",panel.manageProject(input));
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

    @PostMapping("/requests/{id}/{action}")
    public Map<String,Object> decide(@PathVariable long id,@PathVariable String action,@RequestHeader("Origin") String origin,
            @RequestParam(required=false) Long projectId,
            @RequestHeader("X-Panel-Action") String header){
        browser(origin,header);
        if(!Set.of("approve","reject").contains(action))throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return panel.decide(id,"approve".equals(action),projectId);
    }

    @PostMapping("/history/{id}/undo")
    public void undo(@PathVariable long id,@RequestParam(required=false) Long projectId,@RequestHeader("Origin") String origin,
            @RequestHeader("X-Panel-Action") String header){
        browser(origin,header);
        panel.undo(id,projectId);
    }
}
