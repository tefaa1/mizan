package app.mizan.platform.jobs;

/** Lifecycle of a job: READY -> RUNNING -> DONE, or back to READY (retry with backoff), DEAD after max attempts. */
public enum JobStatus {
    READY,
    RUNNING,
    DONE,
    DEAD
}
