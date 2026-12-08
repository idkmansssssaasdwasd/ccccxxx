package me.customdisc;

/** An expected failure whose message is safe to show to players. */
public final class AudioException extends Exception {

    public AudioException(String message) {
        super(message);
    }

    public AudioException(String message, Throwable cause) {
        super(message, cause);
    }
}
