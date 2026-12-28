package app.mizan.ledger.internal;

/**
 * A business reason an event (or a command's journal) cannot post: the event becomes FAILED with {@code code: message}
 * (docs/spec/ledger.md 16). Never carries SQL text.
 */
class PostingException extends RuntimeException {

    private final String code;

    PostingException(String code, String message) {
        super(message);
        this.code = code;
    }

    String code() {
        return code;
    }

    /** The sanitized {@code last_error}: {@code code: message}, at most 500 characters. */
    String lastError() {
        String text = code + ": " + getMessage();
        return text.length() <= 500 ? text : text.substring(0, 497) + "...";
    }
}
