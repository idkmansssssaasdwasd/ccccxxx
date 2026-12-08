package dev.customdisc.audio;

/** An error whose key maps to a message in messages.yml (e.g. "error.invalid-url"). */
public final class AudioException extends Exception {
    private final String key;
    private final String detail;

    public AudioException(String key) {
        this(key, "");
    }

    public AudioException(String key, String detail) {
        super(key + (detail == null || detail.isEmpty() ? "" : ": " + detail));
        this.key = key;
        this.detail = detail == null ? "" : detail;
    }

    public String key() { return key; }

    public String detail() { return detail; }
}
