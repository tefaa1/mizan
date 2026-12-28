package app.mizan.ai.metering;

import java.time.LocalDate;

/** The honest label of an answer (r3.md 3.4). */
public final class AiBadges {

    private AiBadges() {
    }

    /** Null when no answer was used ({@code FALLBACK_PATH}). {@code provenance} and {@code effort} in lower case. */
    public static String of(String provenance, String outcome, String model, String effort, LocalDate recordedOn) {
        if ("FALLBACK_PATH".equals(outcome)) {
            return null;
        }
        return switch (provenance) {
            case "live" -> "Live · " + model + " · effort " + effort;
            case "recorded" -> "AI replay · " + model + (recordedOn == null ? "" : " · " + recordedOn);
            case "authored" -> "Hand-authored fixture";
            default -> "Offline baseline";
        };
    }
}
