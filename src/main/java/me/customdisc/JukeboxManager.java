package me.customdisc;

import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Jukebox;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Positional jukebox playback. Everything here runs on the main thread. */
public final class JukeboxManager implements Listener {

    /** The base item of a custom disc; its vanilla song is muted client-side right after insertion. */
    private static final String VANILLA_SONG = "minecraft:music_disc.relic";

    private static final class Active {
        final String key;
        final Location loc;
        final String trackId;
        VoiceBackend.Handle handle;

        Active(String key, Location loc, String trackId) {
            this.key = key;
            this.loc = loc;
            this.trackId = trackId;
        }
    }

    private final CustomDiscPlugin plugin;
    private final Map<String, Active> active = new HashMap<>();
    private final Set<String> starting = new HashSet<>();

    public JukeboxManager(CustomDiscPlugin plugin) {
        this.plugin = plugin;
    }

    public void startPoller() {
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::poll, 20L, 20L);
    }

    public void stopAll() {
        for (String k : new ArrayList<>(active.keySet())) {
            stop(k);
        }
    }

    private static String key(Block b) {
        return b.getWorld().getUID() + ":" + b.getX() + ":" + b.getY() + ":" + b.getZ();
    }

    private DiscItems.DiscInfo current(Block b) {
        if (b.getType() != Material.JUKEBOX) {
            return null;
        }
        BlockState state = b.getState();
        if (!(state instanceof Jukebox jukebox) || !jukebox.hasRecord()) {
            return null;
        }
        return plugin.items().readDisc(jukebox.getRecord());
    }

    /** Re-reads the jukebox and starts or stops audio so it matches what is inside. */
    private void refresh(Block b) {
        String k = key(b);
        DiscItems.DiscInfo info = current(b);
        Active a = active.get(k);
        if (a != null && (info == null || !info.id().equals(a.trackId))) {
            stop(k);
            a = null;
        }
        if (info != null && a == null && !starting.contains(k)) {
            begin(b, k, info);
        }
    }

    private void begin(Block b, String k, DiscItems.DiscInfo info) {
        starting.add(k);
        Location loc = b.getLocation();
        muteVanilla(loc);
        notifyNearby(loc, plugin.messages().prefixed("preparing"));
        plugin.audio().prepare(info.url()).whenComplete((track, err) ->
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    starting.remove(k);
                    if (err != null) {
                        notifyNearby(loc, plugin.errorComponent(err));
                        return;
                    }
                    DiscItems.DiscInfo now = current(b);
                    if (now == null || !now.id().equals(info.id()) || active.containsKey(k)) {
                        return;
                    }
                    Active a = new Active(k, loc, info.id());
                    float range = (float) plugin.getConfig().getDouble("jukebox.range", 48.0);
                    float gain = (float) plugin.getConfig().getDouble("jukebox.volume", 1.0);
                    try {
                        a.handle = plugin.backend().playPositional(loc, track, range, gain, () -> { });
                        active.put(k, a);
                    } catch (AudioException e) {
                        notifyNearby(loc, plugin.messages().prefixedText(e.getMessage()));
                    } catch (Throwable t) {
                        plugin.getLogger().warning("Jukebox playback failed: " + t);
                        notifyNearby(loc, plugin.messages().prefixed("error-unexpected"));
                    }
                }));
    }

    private void stop(String k) {
        Active a = active.remove(k);
        if (a != null && a.handle != null) {
            try {
                a.handle.stop();
            } catch (Throwable t) {
                plugin.getLogger().fine("Stopping jukebox audio: " + t);
            }
        }
    }

    private void muteVanilla(Location loc) {
        for (long delay = 1; delay <= 3; delay++) {
            plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
                World w = loc.getWorld();
                if (w == null) {
                    return;
                }
                for (Player p : w.getPlayers()) {
                    if (p.getLocation().distanceSquared(loc) <= 128 * 128) {
                        p.stopSound(VANILLA_SONG, SoundCategory.RECORDS);
                    }
                }
            }, delay);
        }
    }

    private void notifyNearby(Location loc, Component message) {
        World w = loc.getWorld();
        if (w == null) {
            return;
        }
        double r = plugin.getConfig().getDouble("jukebox.range", 48.0);
        for (Player p : w.getPlayers()) {
            if (p.getLocation().distanceSquared(loc) <= r * r) {
                p.sendActionBar(message);
            }
        }
    }

    private void poll() {
        for (Map.Entry<String, Active> en : new ArrayList<>(active.entrySet())) {
            Active a = en.getValue();
            World w = a.loc.getWorld();
            if (w == null || !w.isChunkLoaded(a.loc.getBlockX() >> 4, a.loc.getBlockZ() >> 4)) {
                stop(en.getKey());
                continue;
            }
            DiscItems.DiscInfo info = current(a.loc.getBlock());
            if (info == null || !info.id().equals(a.trackId)) {
                stop(en.getKey());
            }
        }
    }

    // ---------------------------------------------------------------- events

    @EventHandler(ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent e) {
        Block b = e.getClickedBlock();
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || b == null || b.getType() != Material.JUKEBOX) {
            return;
        }
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> refresh(b), 1L);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (e.getBlock().getType() == Material.JUKEBOX) {
            stop(key(e.getBlock()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent e) {
        for (Block b : e.blockList()) {
            if (b.getType() == Material.JUKEBOX) {
                stop(key(b));
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) {
        for (Block b : e.blockList()) {
            if (b.getType() == Material.JUKEBOX) {
                stop(key(b));
            }
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onHopper(InventoryMoveItemEvent e) {
        Location l = e.getDestination().getLocation();
        if (l == null || l.getWorld() == null) {
            return;
        }
        Block b = l.getBlock();
        if (b.getType() == Material.JUKEBOX) {
            plugin.getServer().getScheduler().runTaskLater(plugin, () -> refresh(b), 2L);
        }
    }
}
