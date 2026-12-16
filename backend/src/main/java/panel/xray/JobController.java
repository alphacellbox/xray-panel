package panel.xray;

import java.util.List;
import org.springframework.web.bind.annotation.*;

/**
 * Web API used by the panel page. It is read-only for jobs: jobs can only be created,
 * changed or deleted through MCP. The page may only save which jobs are selected.
 */
@RestController
@RequestMapping("/api")
@CrossOrigin(origins = {"http://localhost:5173", "http://127.0.0.1:5173"}, methods = {RequestMethod.GET, RequestMethod.PUT})
public class JobController {

    public record SelectionInput(List<Long> ids) {}

    private final JobRepository repo;
    private final SelectionService selection;

    public JobController(JobRepository repo, SelectionService selection) {
        this.repo = repo;
        this.selection = selection;
    }

    @GetMapping("/jobs")
    public List<Job> list() { return repo.findAllByOrderByIdDesc(); }

    @GetMapping("/selection")
    public List<Long> selection() { return selection.ids(); }

    @PutMapping("/selection")
    public List<Long> setSelection(@RequestBody SelectionInput in) { return selection.set(in.ids()); }
}
