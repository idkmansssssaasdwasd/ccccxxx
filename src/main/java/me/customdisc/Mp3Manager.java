package me.customdisc;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Private (non-positional) MP3 player playback. Everything here runs on the main thread. */
public final class Mp3Manager implements Listener {

    public static final class Session {
        public final Track track;
        VoiceBackend.Handle handle;

        Session(Track track) {
            this.track = track;
        }
    }

    private final CustomDiscPlugin plugin;
    private final Map<UUID, Session> sessions = new HashMap<>();
    private final Map<UUID, Object> preparing = new HashMap<>();
    private final Map<UUID, String> lastUrl = new HashMap<>();

    public Mp3Manager(CustomDiscPlugin plugin) {
        this.plugin = plugin;
    }

    public void startPoller() {
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::poll, 10L, 10L);
    }

    public Session session(Player p) {
        return sessions.get(p.getUniqueId());
    }

    public String lastUrl(Player p) {
        return lastUrl.get(p.getUniqueId());
    }

    public void stopAll() {
        for (UUID id : new ArrayList<>(sessions.keySet())) {
            end(id);
        }
        preparing.clear();
    }

    /** Starts playing a link for the player. Needs the MP3 player in the inventory. */
    public void play(Player p, String raw) {
        UUID id = p.getUniqueId();
        if (!plugin.items().hasMp3(p)) {
            plugin.messages().send(p, "no-mp3");
            return;
        }
        String url;
        try {
            url = UrlUtil.normalize(raw);
        } catch (IllegalArgumentException e) {
            plugin.messages().send(p, "invalid-url");
            return;
        }
        end(id);
        Object token = new Object();
        preparing.put(id, token);
        lastUrl.put(id, url);
        plugin.messages().send(p, "preparing");
        plugin.audio().prepare(url).whenComplete((track, err) ->
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    if (preparing.get(id) != token) {
                        return; // stopped or replaced while preparing
                    }
                    preparing.remove(id);
                    Player player = plugin.getServer().getPlayer(id);
                    if (player == null) {
                        return;
                    }
                    if (err != null) {
                        player.sendMessage(plugin.errorComponent(err));
                        return;
                    }
                    if (!plugin.items().hasMp3(player)) {
                        plugin.messages().send(player, "no-mp3");
                        return;
                    }
                    begin(player, track);
                }));
    }

    private void begin(Player player, Track track) {
        UUID id = player.getUniqueId();
        Session s = new Session(track);
        float gain = (float) plugin.getConfig().getDouble("mp3.volume", 1.0);
        try {
            s.handle = plugin.backend().playPrivate(player, track, gain, () ->
                    plugin.getServer().getScheduler().runTask(plugin, () -> {
                        if (sessions.get(id) == s) {
                            sessions.remove(id);
                        }
                    }));
        } catch (AudioException e) {
            player.sendMessage(plugin.messages().prefixedText(e.getMessage()));
            return;
        } catch (Throwable t) {
            plugin.getLogger().warning("MP3 playback failed: " + t);
            plugin.messages().send(player, "error-unexpected");
            return;
        }
        sessions.put(id, s);
        // shown for 3 seconds, then fades out over 1 second (gone by 4 seconds)
        player.showTitle(Title.title(Component.empty(),
                plugin.messages().component("now-playing", Messages.text("title", track.title())),
                Title.Times.times(Duration.ZERO, Duration.ofSeconds(3), Duration.ofSeconds(1))));
    }

    /** Stops playback (and any pending preparation). Returns true if something was stopped. */
    public boolean stop(Player p, boolean notify) {
        boolean did = end(p.getUniqueId());
        if (notify) {
            plugin.messages().send(p, did ? "stopped" : "nothing-playing");
        }
        return did;
    }

    private boolean end(UUID id) {
        boolean did = preparing.remove(id) != null;
        Session s = sessions.remove(id);
        if (s != null) {
            did = true;
            if (s.handle != null) {
                try {
                    s.handle.stop();
                } catch (Throwable t) {
                    plugin.getLogger().fine("Stopping MP3 audio: " + t);
                }
            }
        }
        return did;
    }

    private void poll() {
        for (UUID id : new ArrayList<>(sessions.keySet())) {
            Player p = plugin.getServer().getPlayer(id);
            if (p == null) {
                end(id);
            } else if (!plugin.items().hasMp3(p)) {
                end(id);
                plugin.messages().send(p, "mp3-removed");
            }
        }
    }

    // ---------------------------------------------------------------- events

    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        ItemStack item = e.getItem();
        if (!plugin.items().isMp3(item)) {
            return;
        }
        e.setCancelled(true);
        if (e.getHand() == EquipmentSlot.HAND || !plugin.items().isMp3(e.getPlayer().getInventory().getItemInMainHand())) {
            plugin.gui().open(e.getPlayer());
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent e) {
        if (!plugin.items().isMp3(e.getItemDrop().getItemStack())) {
            return;
        }
        Player p = e.getPlayer();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (sessions.containsKey(p.getUniqueId()) && !plugin.items().hasMp3(p)) {
                end(p.getUniqueId());
                plugin.messages().send(p, "mp3-removed");
            }
        });
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        end(e.getEntity().getUniqueId());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        end(e.getPlayer().getUniqueId());
    }
}
