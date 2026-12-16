package panel.xray;

import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SelectionService {
    private final JobRepository jobs;
    private final SelectionMetaRepository meta;

    public SelectionService(JobRepository jobs, SelectionMetaRepository meta) {
        this.jobs = jobs;
        this.meta = meta;
    }

    public List<Long> ids() {
        return jobs.findBySelectedTrueOrderByIdDesc().stream().map(Job::getId).collect(Collectors.toList());
    }

    /** Make exactly these jobs selected. Only jobs whose state really changes get a new "selected since". */
    @Transactional
    public List<Long> set(Collection<Long> input) {
        Set<Long> want = input == null ? Set.of() : input.stream().limit(1000).collect(Collectors.toSet());
        int changed;
        if (want.isEmpty()) {
            changed = jobs.clearSelection();
        } else {
            changed = jobs.deselectExcept(want) + jobs.selectNew(want, Instant.now());
        }
        if (changed > 0) touch();
        return ids();
    }

    @Transactional
    public int clear() {
        int n = jobs.clearSelection();
        if (n > 0) touch();
        return n;
    }

    /** What the chat gets: the jobs, how many, and when the selection last changed. */
    public Map<String, Object> snapshot() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("selectionChangedAt", meta.findById(1L).map(SelectionMeta::getChangedAt).orElse(null));
        List<Job> list = jobs.findBySelectedTrueOrderByIdDesc();
        m.put("count", list.size());
        m.put("jobs", list);
        return m;
    }

    private void touch() {
        SelectionMeta s = meta.findById(1L).orElseGet(SelectionMeta::new);
        s.setChangedAt(Instant.now());
        meta.save(s);
    }
}
