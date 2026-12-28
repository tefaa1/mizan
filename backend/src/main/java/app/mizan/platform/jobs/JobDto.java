package app.mizan.platform.jobs;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** A job as the admin API shows it. {@code lockedAt} is when the last attempt started. */
public record JobDto(
        UUID id,
        String type,
        JobStatus status,
        int attempts,
        int maxAttempts,
        Instant runAt,
        Instant lockedAt,
        String lastError,
        Instant createdAt,
        Instant updatedAt,
        Map<String, Object> payload) {
}
