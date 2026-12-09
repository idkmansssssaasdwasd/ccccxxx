package me.customdisc;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.sound.SoundStop;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

final class Sounds {
    private Sounds() {}

    static Key key(String id) {
        return Key.key("customdisc", id);
    }

    static void at(Player viewer, Location loc, String id, float volume) {
        viewer.playSound(Sound.sound(key(id), Sound.Source.RECORD, volume, 1f), loc.getX(), loc.getY(), loc.getZ());
    }

    static void follow(Player viewer, Entity emitter, String id, float volume) {
        viewer.playSound(Sound.sound(key(id), Sound.Source.RECORD, volume, 1f), emitter);
    }

    static void stop(Player viewer, String id) {
        viewer.stopSound(SoundStop.namedOnSource(key(id), Sound.Source.RECORD));
    }
}
