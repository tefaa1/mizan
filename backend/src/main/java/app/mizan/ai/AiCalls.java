package app.mizan.ai;

import java.util.UUID;

/** The feature reports Java's verdict on a call. */
public interface AiCalls {

    void recordVerdict(UUID callId, AiOutcome outcome, int proposals, int accepted, String detail);
}
