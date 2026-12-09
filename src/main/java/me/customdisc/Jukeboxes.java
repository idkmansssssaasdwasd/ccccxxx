package me.customdisc;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Jukebox;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

final class Jukeboxes implements Listener {
    private record Pos(UUID world, int x, int y, int z) {
        static Pos of(Block b) {
            return new Pos(b.getWorld().getUID(), b.getX(), b.getY(), b.getZ());
        }
    }

    private static final class Play {
        final Track track;
        final Location loc;
        final Set<UUID> viewers = new HashSet<>();
        BukkitTask end;

        Play(Track track, Location loc) {
            this.track = track;
            this.loc = loc;
        }
    }

    private final CustomDiscPlugin plugin;
    private final Map<Pos, Play> active = new HashMap<>();
    private BukkitTask scanner;

    Jukeboxes(CustomDiscPlugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        scanner = Bukkit.getScheduler().runTaskTimer(plugin, this::scan, 20L, 20L);
    }

    void stopAll() {
        for (Pos p : new ArrayList<>(active.keySet())) stop(p);
        if (scanner != null) scanner.cancel();
    }

    private double range() {
        return plugin.getConfig().getDouble("jukebox.range", 48.0);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getHand() != EquipmentSlot.HAND) return;
        Block b = e.getClickedBlock();
        if (b == null || b.getType() != Material.JUKEBOX) return;
        Pos pos = Pos.of(b);
        if (!(b.getState() instanceof Jukebox jb)) return;

        if (jb.hasRecord()) {
            // vanilla ejects the disc, we just stop our sound
            if (active.containsKey(pos)) stop(pos);
            return;
        }
        Items.DiscInfo info = plugin.items.readDisc(e.getItem());
        if (info == null) return;
        Player p = e.getPlayer();
        if (p.isSneaking()) return;

        e.setCancelled(true);
        ItemStack one = e.getItem().asOne();
        jb.setRecord(one);
        jb.update();
        ItemStack cur = p.getInventory().getItemInMainHand();
        if (p.getGameMode() != GameMode.CREATIVE) {
            if (cur.getAmount() <= 1) p.getInventory().setItemInMainHand(null);
            else cur.setAmount(cur.getAmount() - 1);
        }
        p.swingMainHand();

        // make sure vanilla does not also start its own relic song
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (b.getState() instanceof Jukebox j2 && j2.isPlaying()) {
                j2.stopPlaying();
            }
        }, 1L);

        Location loc = b.getLocation().add(0.5, 0.5, 0.5);
        p.sendMessage(Util.info("Loading ", info.title(), "..."));
        plugin.audio.prepare(info.url()).whenComplete((track, err) -> plugin.sync(() -> {
            if (err != null) {
                plugin.sendError(p, err);
                return;
            }
            plugin.packs.ensure(track.id()).whenComplete((v, e2) -> plugin.sync(() -> begin(pos, loc, track, p)));
        }));
    }

    private void begin(Pos pos, Location loc, Track t, Player starter) {
        Block b = loc.getBlock();
        if (b.getType() != Material.JUKEBOX || !(b.getState() instanceof Jukebox jb) || !jb.hasRecord()) return;
        stop(pos);
        Play pl = new Play(t, loc);
        long ticks = (t.duration() > 0 ? t.duration() + 1 : 600) * 20L;
        pl.end = Bukkit.getScheduler().runTaskLater(plugin, () -> stop(pos), ticks);
        active.put(pos, pl);
        tune(pl);
        if (starter.isOnline()) starter.sendActionBar(Util.info("Now playing: ", t.title(), ""));
    }

    private void tune(Play pl) {
        World w = pl.loc.getWorld();
        if (w == null) return;
        double r = range();
        float vol = (float) (r / 16.0);
        for (Player v : w.getPlayers()) {
            if (pl.viewers.contains(v.getUniqueId())) continue;
            if (v.getLocation().distanceSquared(pl.loc) > r * r) continue;
            pl.viewers.add(v.getUniqueId());
            Sounds.at(v, pl.loc, pl.track.id(), vol);
        }
    }

    private void scan() {
        for (Map.Entry<Pos, Play> en : new ArrayList<>(active.entrySet())) {
            Pos pos = en.getKey();
            Play pl = en.getValue();
            World w = pl.loc.getWorld();
            if (w == null) {
                stop(pos);
                continue;
            }
            if (!w.isChunkLoaded(pl.loc.getBlockX() >> 4, pl.loc.getBlockZ() >> 4)) continue;
            Block b = pl.loc.getBlock();
            if (b.getType() != Material.JUKEBOX || !(b.getState() instanceof Jukebox jb) || !jb.hasRecord()) {
                stop(pos);
                continue;
            }
            tune(pl);
        }
    }

    private void stop(Pos pos) {
        Play pl = active.remove(pos);
        if (pl == null) return;
        if (pl.end != null) pl.end.cancel();
        for (UUID u : pl.viewers) {
            Player v = Bukkit.getPlayer(u);
            if (v != null) Sounds.stop(v, pl.track.id());
        }
    }

    @EventHandler
    public void onBreak(BlockBreakEvent e) {
        if (e.getBlock().getType() == Material.JUKEBOX) stop(Pos.of(e.getBlock()));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID u = e.getPlayer().getUniqueId();
        for (Play pl : active.values()) pl.viewers.remove(u);
    }
}
