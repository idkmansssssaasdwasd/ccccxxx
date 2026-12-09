package me.customdisc;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.scheduler.BukkitTask;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

final class Mp3s implements Listener {
    private static final class Session {
        final Track track;
        final int percent;
        final Set<UUID> viewers = new HashSet<>();
        BukkitTask end;

        Session(Track track, int percent) {
            this.track = track;
            this.percent = percent;
        }
    }

    private static final class GuiHolder implements InventoryHolder {
        Inventory inv;

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    private final CustomDiscPlugin plugin;
    private final Map<UUID, Session> sessions = new HashMap<>();
    private final Set<UUID> awaitingLink = ConcurrentHashMap.newKeySet();
    private BukkitTask scanner;

    Mp3s(CustomDiscPlugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        scanner = Bukkit.getScheduler().runTaskTimer(plugin, this::scan, 20L, 20L);
    }

    void stopAll() {
        for (UUID u : new ArrayList<>(sessions.keySet())) stop(u, false);
        if (scanner != null) scanner.cancel();
    }

    private double range() {
        return plugin.getConfig().getDouble("mp3.range", 16.0);
    }

    // ------------------------------------------------------------------ GUI

    private static ItemStack button(Material m, String name, NamedTextColor color, String... lore) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(Component.text(name, color).decoration(TextDecoration.ITALIC, false));
        if (lore.length > 0) {
            List<Component> l = new ArrayList<>();
            for (String s : lore) l.add(Component.text(s, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false));
            meta.lore(l);
        }
        it.setItemMeta(meta);
        return it;
    }

    private void openGui(Player p) {
        GuiHolder h = new GuiHolder();
        Inventory inv = Bukkit.createInventory(h, 27, Component.text("MP3 Player", NamedTextColor.DARK_AQUA));
        h.inv = inv;
        render(inv, p);
        p.openInventory(inv);
    }

    private void render(Inventory inv, Player p) {
        ItemStack mp3 = p.getInventory().getItemInMainHand();
        String url = plugin.items.mp3Url(mp3);
        int pct = plugin.items.mp3Volume(mp3);
        ItemStack pane = button(Material.BLACK_STAINED_GLASS_PANE, " ", NamedTextColor.BLACK);
        for (int i = 0; i < 27; i++) inv.setItem(i, pane);
        inv.setItem(10, button(Material.PAPER, "Set link", NamedTextColor.AQUA,
                url == null ? "No link set yet." : Util.host(url), "Click, then type the link in chat."));
        inv.setItem(12, button(Material.LIME_DYE, "Play", NamedTextColor.GREEN, "Plays for everyone near you."));
        inv.setItem(13, button(Material.RED_DYE, "Stop", NamedTextColor.RED));
        inv.setItem(14, button(Material.RED_STAINED_GLASS_PANE, "Volume -", NamedTextColor.RED, "-10%"));
        inv.setItem(15, button(Material.NOTE_BLOCK, "Volume: " + pct + "%", NamedTextColor.GOLD,
                "Applies the next time you press Play.",
                "Your Jukebox/Note Blocks slider also applies."));
        inv.setItem(16, button(Material.LIME_STAINED_GLASS_PANE, "Volume +", NamedTextColor.GREEN, "+10%"));
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        if (!plugin.items.isMp3(e.getItem())) return;
        e.setCancelled(true);
        openGui(e.getPlayer());
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof GuiHolder)) return;
        e.setCancelled(true);
        if (e.getClickedInventory() == null || e.getClickedInventory() != e.getView().getTopInventory()) return;
        if (!(e.getWhoClicked() instanceof Player p)) return;
        ItemStack mp3 = p.getInventory().getItemInMainHand();
        if (!plugin.items.isMp3(mp3)) {
            p.closeInventory();
            return;
        }
        switch (e.getRawSlot()) {
            case 10 -> {
                p.closeInventory();
                awaitingLink.add(p.getUniqueId());
                p.sendMessage(Util.info("Type the music link in chat now. Type cancel to abort."));
            }
            case 12 -> {
                p.closeInventory();
                play(p, mp3);
            }
            case 13 -> {
                stop(p.getUniqueId(), true);
                p.closeInventory();
            }
            case 14 -> changeVolume(p, mp3, -10, e.getView().getTopInventory());
            case 16 -> changeVolume(p, mp3, 10, e.getView().getTopInventory());
            default -> {
            }
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof GuiHolder) e.setCancelled(true);
    }

    private void changeVolume(Player p, ItemStack mp3, int delta, Inventory inv) {
        int v = Math.max(10, Math.min(100, plugin.items.mp3Volume(mp3) + delta));
        plugin.items.setMp3Volume(mp3, v);
        p.getInventory().setItemInMainHand(mp3);
        render(inv, p);
    }

    // ------------------------------------------------------------------ link prompt

    @EventHandler
    public void onChat(AsyncChatEvent e) {
        UUID u = e.getPlayer().getUniqueId();
        if (!awaitingLink.remove(u)) return;
        e.setCancelled(true);
        String text = PlainTextComponentSerializer.plainText().serialize(e.message()).trim();
        plugin.sync(() -> applyLink(u, text));
    }

    private void applyLink(UUID u, String text) {
        Player p = Bukkit.getPlayer(u);
        if (p == null) return;
        if (text.equalsIgnoreCase("cancel")) {
            p.sendMessage(Util.info("Cancelled."));
            return;
        }
        String url;
        try {
            url = Util.normalizeUrl(text);
        } catch (AudioException ex) {
            p.sendMessage(Util.error(ex.getMessage()));
            return;
        }
        ItemStack hand = p.getInventory().getItemInMainHand();
        if (!plugin.items.isMp3(hand)) {
            p.sendMessage(Util.error("Hold your MP3 Player in your main hand and try again."));
            return;
        }
        plugin.items.setMp3Url(hand, url);
        p.getInventory().setItemInMainHand(hand);
        p.sendMessage(Util.info("Link saved. Checking it..."));
        plugin.audio.prepare(url).whenComplete((t, err) -> plugin.sync(() -> {
            Player pl = Bukkit.getPlayer(u);
            if (pl == null) return;
            if (err != null) plugin.sendError(pl, err);
            else pl.sendMessage(Util.info("Ready: ", t.title(), ". Open the player and press Play."));
        }));
    }

    // ------------------------------------------------------------------ playback

    private void play(Player p, ItemStack mp3) {
        String url = plugin.items.mp3Url(mp3);
        if (url == null) {
            p.sendMessage(Util.error("No link set. Click the Set link button first."));
            return;
        }
        int pct = plugin.items.mp3Volume(mp3);
        UUID u = p.getUniqueId();
        stop(u, false);
        p.sendMessage(Util.info("Loading your track..."));
        plugin.audio.prepare(url).whenComplete((track, err) -> plugin.sync(() -> {
            Player pl = Bukkit.getPlayer(u);
            if (pl == null) return;
            if (err != null) {
                plugin.sendError(pl, err);
                return;
            }
            plugin.packs.ensure(track.id()).whenComplete((v, e2) -> plugin.sync(() -> begin(u, track, pct)));
        }));
    }

    private void begin(UUID u, Track t, int pct) {
        Player p = Bukkit.getPlayer(u);
        if (p == null || !plugin.items.hasMp3(p)) return;
        stop(u, false);
        Session s = new Session(t, pct);
        long ticks = (t.duration() > 0 ? t.duration() + 1 : 600) * 20L;
        s.end = Bukkit.getScheduler().runTaskLater(plugin, () -> stop(u, false), ticks);
        sessions.put(u, s);
        tune(p, s);
        p.showTitle(Title.title(Component.empty(),
                Component.text("Now playing: " + t.title(), NamedTextColor.GOLD),
                Title.Times.times(Duration.ZERO, Duration.ofSeconds(3), Duration.ofSeconds(1))));
    }

    private void tune(Player holder, Session s) {
        double r = range();
        float vol = (float) (s.percent / 100.0 * r / 16.0);
        Location hl = holder.getLocation();
        double keep = (r + 16) * (r + 16);
        for (Player v : holder.getWorld().getPlayers()) {
            UUID id = v.getUniqueId();
            double d2 = v.getLocation().distanceSquared(hl);
            if (s.viewers.contains(id)) {
                if (d2 > keep) {
                    s.viewers.remove(id);
                    Sounds.stop(v, s.track.id());
                }
            } else if (d2 <= r * r) {
                s.viewers.add(id);
                Sounds.follow(v, holder, s.track.id(), vol);
            }
        }
        s.viewers.removeIf(id -> {
            Player v = Bukkit.getPlayer(id);
            if (v == null) return true;
            if (!v.getWorld().equals(holder.getWorld())) {
                Sounds.stop(v, s.track.id());
                return true;
            }
            return false;
        });
    }

    private void scan() {
        for (UUID u : new ArrayList<>(sessions.keySet())) {
            Player p = Bukkit.getPlayer(u);
            Session s = sessions.get(u);
            if (p == null || s == null || !plugin.items.hasMp3(p)) {
                stop(u, false);
                continue;
            }
            tune(p, s);
        }
    }

    void stop(UUID u, boolean notify) {
        Session s = sessions.remove(u);
        if (s == null) return;
        if (s.end != null) s.end.cancel();
        for (UUID id : s.viewers) {
            Player v = Bukkit.getPlayer(id);
            if (v != null) Sounds.stop(v, s.track.id());
        }
        Player p = Bukkit.getPlayer(u);
        if (notify && p != null) p.sendMessage(Util.info("MP3 Player stopped."));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID u = e.getPlayer().getUniqueId();
        awaitingLink.remove(u);
        stop(u, false);
        for (Session s : sessions.values()) s.viewers.remove(u);
    }
}
