package dev.customdisc.mp3;

import dev.customdisc.CustomDiscPlugin;
import dev.customdisc.item.ItemFactory;
import dev.customdisc.util.Messages;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;

public final class Mp3Gui implements InventoryHolder {
    public static final int SLOT_INFO = 4;
    public static final int SLOT_URL = 10;
    public static final int SLOT_PASTE = 11;
    public static final int SLOT_COPY = 12;
    public static final int SLOT_PLAY = 14;
    public static final int SLOT_STOP = 15;

    private final Inventory inventory;

    public Mp3Gui(CustomDiscPlugin plugin, Player player) {
        Messages m = plugin.messages();
        inventory = Bukkit.createInventory(this, 27, m.get("gui.title"));

        ItemStack filler = icon(Material.GRAY_STAINED_GLASS_PANE, Component.text(" "), List.of());
        for (int i = 0; i < 27; i++) inventory.setItem(i, filler);

        int mp3Slot = plugin.mp3().findMp3Slot(player);
        ItemStack mp3 = mp3Slot >= 0 ? player.getInventory().getItem(mp3Slot) : null;
        String url = mp3 == null ? null : plugin.items().mp3Url(mp3);
        String title = mp3 == null ? null : plugin.items().mp3Title(mp3);

        Mp3Manager.State st = plugin.mp3().state(player);
        List<Component> info = new ArrayList<>();
        info.add(m.get(switch (st) {
            case IDLE -> "gui.status-idle";
            case LOADING -> "gui.status-loading";
            case PLAYING -> "gui.status-playing";
        }));
        if (title != null) info.add(m.get("gui.track", Messages.ph("title", title)));
        inventory.setItem(SLOT_INFO, icon(Material.JUKEBOX, m.get("gui.info-name"), info));

        List<Component> urlLore = new ArrayList<>();
        urlLore.add(url == null ? m.get("gui.url-empty") : Component.text(url, net.kyori.adventure.text.format.NamedTextColor.WHITE));
        if (title != null) urlLore.add(m.get("gui.track", Messages.ph("title", title)));
        urlLore.addAll(m.list("gui.url-lore"));
        inventory.setItem(SLOT_URL, icon(Material.NAME_TAG, m.get("gui.url-name"), urlLore));
        inventory.setItem(SLOT_PASTE, icon(Material.WRITABLE_BOOK, m.get("gui.paste-name"), m.list("gui.paste-lore")));
        inventory.setItem(SLOT_COPY, icon(Material.PAPER, m.get("gui.copy-name"), m.list("gui.copy-lore")));
        inventory.setItem(SLOT_PLAY, icon(Material.EMERALD, m.get("gui.play-name"), m.list("gui.play-lore")));
        inventory.setItem(SLOT_STOP, icon(Material.REDSTONE_BLOCK, m.get("gui.stop-name"), m.list("gui.stop-lore")));
    }

    private static ItemStack icon(Material mat, Component name, List<Component> lore) {
        ItemStack s = new ItemStack(mat);
        ItemMeta meta = s.getItemMeta();
        meta.displayName(ItemFactory.noItalic(name));
        List<Component> l = new ArrayList<>();
        for (Component c : lore) l.add(ItemFactory.noItalic(c));
        meta.lore(l);
        s.setItemMeta(meta);
        return s;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}
