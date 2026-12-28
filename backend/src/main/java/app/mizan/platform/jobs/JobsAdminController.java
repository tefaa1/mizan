package app.mizan.platform.jobs;

import app.mizan.platform.web.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/jobs")
@PreAuthorize("hasAuthority('admin:settings')")
@Tag(name = "Admin: jobs", description = "Background jobs of the current workspace")
public class JobsAdminController {

    private final JobAdmin jobs;

    JobsAdminController(JobAdmin jobs) {
        this.jobs = jobs;
    }

    @GetMapping
    @Operation(summary = "List jobs, newest first (page is zero-based)")
    public PageResponse<JobDto> list(
            @RequestParam(name = "status", required = false) JobStatus status,
            @RequestParam(name = "type", required = false) String type,
            @RequestParam(name = "page", defaultValue = "0") @Min(0) int page,
            @RequestParam(name = "size", defaultValue = "50") @Min(1) @Max(200) int size) {
        return jobs.page(status, type, page, size);
    }

    @GetMapping("/stats")
    @Operation(summary = "Number of jobs per status")
    public Map<JobStatus, Long> stats() {
        return jobs.stats();
    }

    @PostMapping("/{id}/retry")
    @Operation(summary = "Give a DEAD job a fresh set of attempts")
    public JobDto retry(@PathVariable("id") UUID id) {
        return jobs.retry(id);
    }
}
