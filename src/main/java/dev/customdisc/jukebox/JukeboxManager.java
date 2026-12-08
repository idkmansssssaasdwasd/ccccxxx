package dev.customdisc.jukebox;

import dev.customdisc.CustomDiscPlugin;
import dev.customdisc.audio.AudioMode;
import dev.customdisc.audio.PlaybackService;
import dev.customdisc.util.Messages;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Positional playback for custom discs. Discs live in this manager (persisted in jukeboxes.yml) rather than in the
 * vanilla jukebox block entity, because vanilla jukeboxes can only play registered vanilla/datapack songs.
 * Main-thread only.
 */
public final class JukeboxManager {
    public record BlockKey(UUID world, int x, int y, int z) {
        public static BlockKey of(Block b) {
            return new BlockKey(b.getWorld().getUID(), b.getX(), b.getY(), b.getZ());
        }
    }

    private static final class Slot {
        final BlockKey key;
        final ItemStack disc;
        final String url;
        long token;
        boolean playing;
        String soundKey;
        BukkitTask endTask;

        Slot(BlockKey key, ItemStack disc, String url) {
            this.key = key;
            this.disc = disc;
            this.url = url;
        }
    }

    private final CustomDiscPlugin plugin;
    private final Map<BlockKey, Slot> slots = new HashMap<>();
    private final File dataFile;
    private long tokenCounter;
    private BukkitTask ticker;

    public JukeboxManager(CustomDiscPlugin plugin) {
        this.plugin = plugin;
        this.dataFile = new File(plugin.getDataFolder(), "jukeboxes.yml");
    }

    public void start() {
        loadData();
        ticker = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
    }

    public void shutdown() {
        if (ticker != null) ticker.cancel();
        for (Slot s : slots.values()) {
            if (s.endTask != null) s.endTask.cancel();
        }
        saveData();
    }

    public boolean has(Block block) {
        return slots.containsKey(BlockKey.of(block));
    }

    // ------------------------------------------------------------------ insert / eject

    public void insert(Player player, Block block, ItemStack disc) {
        String url = plugin.items().discUrl(disc);
        Slot slot = new Slot(BlockKey.of(block), disc, url);
        slot.token = ++tokenCounter;
        slots.put(slot.key, slot);
        saveData();
        start(slot, player);
    }

    public void eject(Block block, boolean drop) {
        Slot s = slots.get(BlockKey.of(block));
        if (s != null) ejectSlot(s, drop);
    }

    private void ejectSlot(Slot slot, boolean drop) {
        stopSlot(slot);
        slots.remove(slot.key);
        saveData();
        World w = Bukkit.getWorld(slot.key.world());
        if (drop && w != null) {
            Location l = new Location(w, slot.key.x() + 0.5, slot.key.y() + 1.0, slot.key.z() + 0.5);
            w.dropItem(l, slot.disc.clone());
        }
    }

    private void stopSlot(Slot slot) {
        slot.token = ++tokenCounter;
        slot.playing = false;
        if (slot.endTask != null) {
            slot.endTask.cancel();
            slot.endTask = null;
        }
        World w = Bukkit.getWorld(slot.key.world());
        if (slot.soundKey != null && w != null) {
            for (Player p : w.getPlayers()) p.stopSound(slot.soundKey, SoundCategory.RECORDS);
        }
        slot.soundKey = null;
    }

    public void handleChunkUnload(Chunk chunk) {
        for (Slot s : slots.values()) {
            if (s.playing && s.key.world().equals(chunk.getWorld().getUID())
                    && (s.key.x() >> 4) == chunk.getX() && (s.key.z() >> 4) == chunk.getZ()) {
                stopSlot(s);
            }
        }
    }

    // ------------------------------------------------------------------ playback

    private Location center(Slot slot) {
        World w = Bukkit.getWorld(slot.key.world());
        return w == null ? null : new Location(w, slot.key.x() + 0.5, slot.key.y() + 0.5, slot.key.z() + 0.5);
    }

    private List<Player> nearby(Location c) {
        double r = plugin.getConfig().getDouble("jukebox.radius", 80);
        List<Player> out = new ArrayList<>();
        for (Player p : c.getWorld().getPlayers()) {
            if (p.getLocation().distanceSquared(c) <= r * r) out.add(p);
        }
        return out;
    }

    private void start(Slot slot, Player starter) {
        final long token = ++tokenCounter;
        slot.token = token;
        Location c = center(slot);
        if (c == null) return;
        plugin.playback().prepare(slot.url, AudioMode.MONO, () -> nearby(c),
                        key -> plugin.runMain(() -> {
                            if (starter.isOnline()) starter.sendActionBar(plugin.messages().get(key));
                        }))
                .whenComplete((prepared, error) -> plugin.runMain(() -> {
                    if (slots.get(slot.key) != slot || slot.token != token) return; // removed or replaced meanwhile
                    if (error != null) {
                        plugin.reportError(starter, error);
                        ejectSlot(slot, true);
                        return;
                    }
                    play(slot, c, prepared);
                }));
    }

    private void play(Slot slot, Location c, PlaybackService.Prepared prepared) {
        slot.soundKey = prepared.soundKey();
        slot.playing = true;
        float volume = (float) plugin.getConfig().getDouble("jukebox.volume", 4.0);
        c.getWorld().playSound(c, slot.soundKey, SoundCategory.RECORDS, volume, 1f);
        var msg = plugin.messages().get("jukebox.now-playing", Messages.ph("title", prepared.info().title()));
        for (Player p : nearby(c)) p.sendActionBar(msg);
        c.getWorld().spawnParticle(Particle.NOTE, c.clone().add(0, 0.9, 0), 1, 0.3, 0.1, 0.3, 1);
        int seconds = prepared.info().durationSeconds();
        long ticks = (seconds > 0 ? seconds : 600) * 20L + 40L;
        final long token = slot.token;
        slot.endTask = Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (slot.token == token) {
                slot.playing = false;
                slot.endTask = null;
            }
        }, ticks);
    }

    /** Once a second: notes above playing jukeboxes; clean up jukeboxes that vanished by other means. */
    private void tick() {
        for (Slot s : new ArrayList<>(slots.values())) {
            World w = Bukkit.getWorld(s.key.world());
            if (w == null || !w.isChunkLoaded(s.key.x() >> 4, s.key.z() >> 4)) continue;
            Block b = w.getBlockAt(s.key.x(), s.key.y(), s.key.z());
            if (b.getType() != Material.JUKEBOX) {
                ejectSlot(s, true);
                continue;
            }
            if (s.playing) {
                w.spawnParticle(Particle.NOTE, b.getLocation().add(0.5, 1.2, 0.5), 1, 0.3, 0.1, 0.3, 1);
            }
        }
    }

    // ------------------------------------------------------------------ persistence

    private void loadData() {
        if (!dataFile.exists()) return;
        YamlConfiguration cfg = YamlConfiguration.loadConfiguration(dataFile);
        ConfigurationSection root = cfg.getConfigurationSection("jukeboxes");
        if (root == null) return;
        for (String k : root.getKeys(false)) {
            ConfigurationSection s = root.getConfigurationSection(k);
            if (s == null) continue;
            try {
                UUID world = UUID.fromString(s.getString("world", ""));
                ItemStack item = s.getItemStack("item");
                String url = plugin.items().discUrl(item);
                if (item == null || url == null) continue;
                BlockKey key = new BlockKey(world, s.getInt("x"), s.getInt("y"), s.getInt("z"));
                slots.put(key, new Slot(key, item, url));
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    private void saveData() {
        YamlConfiguration cfg = new YamlConfiguration();
        int i = 0;
        for (Slot s : slots.values()) {
            String p = "jukeboxes.j" + (i++);
            cfg.set(p + ".world", s.key.world().toString());
            cfg.set(p + ".x", s.key.x());
            cfg.set(p + ".y", s.key.y());
            cfg.set(p + ".z", s.key.z());
            cfg.set(p + ".item", s.disc);
        }
        try {
            plugin.getDataFolder().mkdirs();
            cfg.save(dataFile);
        } catch (IOException e) {
            plugin.getLogger().warning("Could not save jukeboxes.yml: " + e.getMessage());
        }
    }
}
