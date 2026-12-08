package dev.customdisc.mp3;

import dev.customdisc.CustomDiscPlugin;
import dev.customdisc.audio.AudioMode;
import dev.customdisc.audio.PlaybackService;
import dev.customdisc.util.Messages;
import dev.customdisc.util.Text;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.sound.SoundStop;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.scheduler.BukkitTask;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Private, non-positional playback sessions. Main-thread only. */
public final class Mp3Manager {
    public enum State { IDLE, LOADING, PLAYING }

    private static final class Session {
        final long token;
        final String url;
        String title = "";
        String soundKey;
        boolean loading = true;
        BukkitTask endTask;

        Session(long token, String url) {
            this.token = token;
            this.url = url;
        }
    }

    private final CustomDiscPlugin plugin;
    private final Map<UUID, Session> sessions = new HashMap<>();
    private final Map<UUID, Boolean> checkQueued = new HashMap<>();
    private long tokenCounter;
    private BukkitTask ticker;

    public Mp3Manager(CustomDiscPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        ticker = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 10L, 10L);
    }

    public void shutdown() {
        if (ticker != null) ticker.cancel();
        for (UUID id : new ArrayList<>(sessions.keySet())) stopInternal(id, Bukkit.getPlayer(id), false);
    }

    public State state(Player p) {
        Session s = sessions.get(p.getUniqueId());
        if (s == null) return State.IDLE;
        return s.loading ? State.LOADING : State.PLAYING;
    }

    public String currentTitle(Player p) {
        Session s = sessions.get(p.getUniqueId());
        return s == null ? "" : s.title;
    }

    // ------------------------------------------------------------------ inventory helpers

    /** Slot index of the player's MP3 player (held > offhand(40) > rest), or -1. */
    public int findMp3Slot(Player p) {
        PlayerInventory inv = p.getInventory();
        int held = inv.getHeldItemSlot();
        if (plugin.items().isMp3(inv.getItem(held))) return held;
        if (plugin.items().isMp3(inv.getItem(40))) return 40;
        for (int i = 0; i < 36; i++) {
            if (plugin.items().isMp3(inv.getItem(i))) return i;
        }
        return -1;
    }

    public boolean hasMp3(Player p) {
        PlayerInventory inv = p.getInventory();
        for (int i = 0; i <= 40; i++) {
            if (plugin.items().isMp3(inv.getItem(i))) return true;
        }
        return plugin.items().isMp3(p.getItemOnCursor());
    }

    // ------------------------------------------------------------------ playback

    public void play(Player player, String url) {
        UUID id = player.getUniqueId();
        stopInternal(id, player, false);
        Session session = new Session(++tokenCounter, url);
        sessions.put(id, session);
        plugin.messages().send(player, "mp3.loading");
        plugin.playback().prepare(url, AudioMode.STEREO, () -> List.of(player),
                        key -> plugin.runMain(() -> {
                            if (sessions.get(id) == session && player.isOnline()) {
                                player.sendActionBar(plugin.messages().get(key));
                            }
                        }))
                .whenComplete((prepared, error) -> plugin.runMain(() -> onPrepared(player, session, prepared, error)));
    }

    private void onPrepared(Player player, Session session, PlaybackService.Prepared prepared, Throwable error) {
        UUID id = player.getUniqueId();
        if (sessions.get(id) != session) return; // superseded or stopped
        if (error != null) {
            sessions.remove(id);
            plugin.reportError(player, error);
            return;
        }
        if (!player.isOnline() || player.isDead() || !hasMp3(player)) {
            sessions.remove(id);
            return;
        }
        if (!plugin.packs().hasLoaded(player, prepared.packFile())) plugin.messages().send(player, "mp3.pack-missing");
        session.loading = false;
        session.soundKey = prepared.soundKey();
        session.title = prepared.info().title();
        float volume = (float) plugin.getConfig().getDouble("mp3.volume", 1.0);
        // Emitter.self() makes the sound follow the player, so it is heard at constant volume (non-positional).
        player.playSound(Sound.sound(Key.key(session.soundKey), Sound.Source.MASTER, volume, 1f), Sound.Emitter.self());
        showNowPlaying(player, session.title);
        int seconds = prepared.info().durationSeconds();
        long ticks = (seconds > 0 ? seconds : 600) * 20L + 40L;
        session.endTask = Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (sessions.get(id) == session) sessions.remove(id);
        }, ticks);
    }

    /** "Now Playing" subtitle: visible for 3 s, fades out over the next second (gone at 4 s). */
    private void showNowPlaying(Player p, String title) {
        Component sub = plugin.messages().get("mp3.now-playing", Messages.ph("title", Text.shorten(title, 70)));
        p.showTitle(Title.title(Component.text(" "), sub,
                Title.Times.times(Duration.ZERO, Duration.ofSeconds(3), Duration.ofSeconds(1))));
    }

    public void stop(Player p, boolean notify) {
        stopInternal(p.getUniqueId(), p, notify);
    }

    private void stopInternal(UUID id, Player p, boolean notify) {
        Session s = sessions.remove(id);
        if (s == null) return;
        if (s.endTask != null) s.endTask.cancel();
        if (p != null && s.soundKey != null) p.stopSound(SoundStop.named(Key.key(s.soundKey)));
        if (p != null && notify) plugin.messages().send(p, "mp3.stopped");
    }

    /** Re-check ownership next tick (used after drops / inventory clicks). */
    public void checkSoon(Player p) {
        UUID id = p.getUniqueId();
        if (!sessions.containsKey(id) || checkQueued.put(id, true) != null) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            checkQueued.remove(id);
            Player online = Bukkit.getPlayer(id);
            if (online == null) return;
            if (!hasMp3(online)) stopInternal(id, online, true);
        });
    }

    private void tick() {
        for (UUID id : new ArrayList<>(sessions.keySet())) {
            Player p = Bukkit.getPlayer(id);
            if (p == null || !p.isOnline() || p.isDead() || !hasMp3(p)) {
                stopInternal(id, p, p != null && p.isOnline());
            }
        }
    }
}
