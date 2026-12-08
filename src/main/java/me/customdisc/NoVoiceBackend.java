package me.customdisc;

import org.bukkit.Location;
import org.bukkit.entity.Player;

/** Used when the Simple Voice Chat plugin is not installed. */
public final class NoVoiceBackend implements VoiceBackend {

    private static final String MESSAGE =
            "The Simple Voice Chat plugin is not installed on this server, so audio cannot be played.";

    @Override
    public boolean ready() {
        return false;
    }

    @Override
    public String describe() {
        return "Simple Voice Chat plugin missing";
    }

    @Override
    public Handle playPositional(Location loc, Track track, float distance, float gain, Runnable onEnd) throws AudioException {
        throw new AudioException(MESSAGE);
    }

    @Override
    public Handle playPrivate(Player player, Track track, float gain, Runnable onEnd) throws AudioException {
        throw new AudioException(MESSAGE);
    }
}
