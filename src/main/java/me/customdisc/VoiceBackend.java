package me.customdisc;

import org.bukkit.Location;
import org.bukkit.entity.Player;

/** Where the audio actually goes. The real implementation streams through Simple Voice Chat. */
public interface VoiceBackend {

    /** A running stream. */
    interface Handle {
        void stop();
    }

    /** True when audio can be played right now. */
    boolean ready();

    String describe();

    /**
     * Positional audio heard by everybody near {@code loc} (jukebox).
     *
     * @param onEnd called when the track finishes or is stopped (may run on another thread)
     */
    Handle playPositional(Location loc, Track track, float distance, float gain, Runnable onEnd) throws AudioException;

    /**
     * Private, non-positional audio heard only by {@code player} (MP3 player).
     *
     * @param onEnd called when the track finishes or is stopped (may run on another thread)
     */
    Handle playPrivate(Player player, Track track, float gain, Runnable onEnd) throws AudioException;
}
