package dev.customdisc.mp3;

import dev.customdisc.CustomDiscPlugin;
import dev.customdisc.audio.AudioException;
import dev.customdisc.util.Messages;
import dev.customdisc.util.UrlUtil;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class Mp3Listener implements Listener {
    private final CustomDiscPlugin plugin;
    private final Map<UUID, Long> pending = new ConcurrentHashMap<>();
    private long seq;

    public Mp3Listener(CustomDiscPlugin plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------ opening the GUI

    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent e) {
        Action a = e.getAction();
        if (a != Action.RIGHT_CLICK_AIR && a != Action.RIGHT_CLICK_BLOCK) return;
        if (a == Action.RIGHT_CLICK_BLOCK && e.useInteractedBlock() == Event.Result.DENY) return;
        EquipmentSlot hand = e.getHand();
        if (hand == null) return;
        Player p = e.getPlayer();
        ItemStack item = hand == EquipmentSlot.HAND ? p.getInventory().getItemInMainHand() : p.getInventory().getItemInOffHand();
        if (!plugin.items().isMp3(item)) return;
        if (e.getClickedBlock() != null && e.getClickedBlock().getType().isInteractable() && !p.isSneaking()) return;
        e.setCancelled(true);
        openGui(p);
    }

    private void openGui(Player p) {
        p.openInventory(new Mp3Gui(plugin, p).getInventory());
    }

    // ------------------------------------------------------------------ GUI clicks

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Mp3Gui) {
            e.setCancelled(true);
            if (e.getClickedInventory() != e.getView().getTopInventory()) return;
            if (e.getWhoClicked() instanceof Player p) {
                final int slot = e.getRawSlot();
                Bukkit.getScheduler().runTask(plugin, () -> button(p, slot));
            }
        } else if (e.getWhoClicked() instanceof Player p) {
            plugin.mp3().checkSoon(p);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Mp3Gui) {
            e.setCancelled(true);
        } else if (e.getWhoClicked() instanceof Player p) {
            plugin.mp3().checkSoon(p);
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent e) {
        if (e.getPlayer() instanceof Player p) plugin.mp3().checkSoon(p);
    }

    private void button(Player p, int slot) {
        switch (slot) {
            case Mp3Gui.SLOT_URL -> beginInput(p, false);
            case Mp3Gui.SLOT_PASTE -> beginInput(p, true);
            case Mp3Gui.SLOT_COPY -> copyLink(p);
            case Mp3Gui.SLOT_PLAY -> {
                int s = plugin.mp3().findMp3Slot(p);
                String url = s < 0 ? null : plugin.items().mp3Url(p.getInventory().getItem(s));
                if (url == null) {
                    plugin.messages().send(p, "mp3.no-url");
                    return;
                }
                p.closeInventory();
                plugin.mp3().play(p, url);
            }
            case Mp3Gui.SLOT_STOP -> {
                plugin.mp3().stop(p, true);
                openGui(p);
            }
            default -> {
            }
        }
    }

    private void copyLink(Player p) {
        int s = plugin.mp3().findMp3Slot(p);
        String url = s < 0 ? null : plugin.items().mp3Url(p.getInventory().getItem(s));
        p.closeInventory();
        if (url == null) {
            plugin.messages().send(p, "mp3.copy-none");
            return;
        }
        // Minecraft's chat API can only put text on the clipboard via a click event the player triggers.
        p.sendMessage(plugin.messages().prefixed("mp3.copy-link").clickEvent(ClickEvent.copyToClipboard(url)));
    }

    // ------------------------------------------------------------------ URL entry via chat

    private void beginInput(Player p, boolean paste) {
        UUID id = p.getUniqueId();
        long token = ++seq;
        pending.put(id, token);
        p.closeInventory();
        plugin.messages().send(p, paste ? "mp3.paste-prompt" : "mp3.input-prompt");
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            Long cur = pending.get(id);
            if (cur != null && cur == token) {
                pending.remove(id);
                Player online = Bukkit.getPlayer(id);
                if (online != null) plugin.messages().send(online, "mp3.input-expired");
            }
        }, 20L * 60);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncChatEvent e) {
        Player p = e.getPlayer();
        if (!pending.containsKey(p.getUniqueId())) return;
        e.setCancelled(true);
        String text = PlainTextComponentSerializer.plainText().serialize(e.message()).trim();
        plugin.runMain(() -> handleInput(p, text));
    }

    private void handleInput(Player p, String text) {
        if (pending.remove(p.getUniqueId()) == null || !p.isOnline()) return;
        if (text.equalsIgnoreCase("cancel")) {
            plugin.messages().send(p, "mp3.input-cancel");
            openGui(p);
            return;
        }
        UrlUtil.ParsedUrl parsed;
        try {
            parsed = UrlUtil.parse(text, plugin.getConfig().getBoolean("audio.allow-any-host", false));
        } catch (AudioException ex) {
            plugin.reportError(p, ex);
            openGui(p);
            return;
        }
        plugin.messages().send(p, "mp3.checking");
        plugin.audio().resolve(parsed.canonical()).whenComplete((info, error) -> plugin.runMain(() -> {
            if (!p.isOnline()) return;
            if (error != null) {
                plugin.reportError(p, error);
                openGui(p);
                return;
            }
            int slot = plugin.mp3().findMp3Slot(p);
            if (slot < 0) {
                plugin.messages().send(p, "no-mp3");
                return;
            }
            ItemStack stack = p.getInventory().getItem(slot);
            plugin.items().applyMp3Track(stack, info.url(), info.title());
            p.getInventory().setItem(slot, stack);
            plugin.messages().send(p, "mp3.url-set", Messages.ph("title", info.title()));
            openGui(p);
        }));
    }

    // ------------------------------------------------------------------ stop conditions

    @EventHandler
    public void onDrop(PlayerDropItemEvent e) {
        if (plugin.items().isMp3(e.getItemDrop().getItemStack())) plugin.mp3().checkSoon(e.getPlayer());
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        plugin.mp3().stop(e.getPlayer(), false);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        pending.remove(e.getPlayer().getUniqueId());
        plugin.mp3().stop(e.getPlayer(), false);
    }
}
