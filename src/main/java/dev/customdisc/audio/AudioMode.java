package dev.customdisc.audio;

/** STEREO = private MP3 player playback; MONO = positional (3D) jukebox playback. */
public enum AudioMode {
    STEREO("track", ""),
    MONO("disc", "_mono");

    private final String eventPrefix;
    private final String fileSuffix;

    AudioMode(String eventPrefix, String fileSuffix) {
        this.eventPrefix = eventPrefix;
        this.fileSuffix = fileSuffix;
    }

    public String fileName(String trackId) { return trackId + fileSuffix + ".ogg"; }

    public String eventName(String trackId) { return eventPrefix + "." + trackId; }

    /** Full sound event key as used with playSound. */
    public String soundKey(String trackId) { return "customdisc:" + eventName(trackId); }
}
