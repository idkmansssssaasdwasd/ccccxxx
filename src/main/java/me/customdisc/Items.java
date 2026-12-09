package me.customdisc;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.TooltipDisplay;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.List;

final class Items implements Listener {
    record DiscInfo(String url, String title) {}

    private final CustomDiscPlugin plugin;
    private final NamespacedKey keyDiscUrl;
    private final NamespacedKey keyDiscTitle;
    private final NamespacedKey keyMp3;
    private final NamespacedKey keyMp3Url;
    private final NamespacedKey keyMp3Vol;
    final NamespacedKey recipeKey;

    Items(CustomDiscPlugin plugin) {
        this.plugin = plugin;
        keyDiscUrl = new NamespacedKey(plugin, "disc_url");
        keyDiscTitle = new NamespacedKey(plugin, "disc_title");
        keyMp3 = new NamespacedKey(plugin, "mp3_player");
        keyMp3Url = new NamespacedKey(plugin, "mp3_url");
        keyMp3Vol = new NamespacedKey(plugin, "mp3_volume");
        recipeKey = new NamespacedKey(plugin, "mp3_player_recipe");
    }

    private static Component text(String s, NamedTextColor color) {
        return Component.text(s, color).decoration(TextDecoration.ITALIC, false);
    }

    // ------------------------------------------------------------------ discs

    ItemStack createDisc(String url, Track t) {
        ItemStack it = new ItemStack(Material.MUSIC_DISC_RELIC);
        ItemMeta m = it.getItemMeta();
        m.setItemModel(NamespacedKey.fromString("customdisc:disc"));
        m.displayName(text(t.title(), NamedTextColor.AQUA));
        List<Component> lore = new ArrayList<>();
        lore.add(text("Custom disc", NamedTextColor.GRAY));
        if (t.uploader() != null && !t.uploader().isBlank()) lore.add(text(t.uploader(), NamedTextColor.DARK_GRAY));
        if (t.duration() > 0) lore.add(text(Util.formatDuration(t.duration()), NamedTextColor.DARK_GRAY));
        m.lore(lore);
        PersistentDataContainer pdc = m.getPersistentDataContainer();
        pdc.set(keyDiscUrl, PersistentDataType.STRING, url);
        pdc.set(keyDiscTitle, PersistentDataType.STRING, t.title());
        it.setItemMeta(m);
        it.setData(DataComponentTypes.TOOLTIP_DISPLAY,
                TooltipDisplay.tooltipDisplay().addHiddenComponents(DataComponentTypes.JUKEBOX_PLAYABLE).build());
        return it;
    }

    DiscInfo readDisc(ItemStack it) {
        if (it == null || it.getType() != Material.MUSIC_DISC_RELIC || !it.hasItemMeta()) return null;
        PersistentDataContainer pdc = it.getItemMeta().getPersistentDataContainer();
        String url = pdc.get(keyDiscUrl, PersistentDataType.STRING);
        if (url == null) return null;
        return new DiscInfo(url, pdc.getOrDefault(keyDiscTitle, PersistentDataType.STRING, "Custom Disc"));
    }

    // ------------------------------------------------------------------ MP3 player

    ItemStack createMp3() {
        ItemStack it = new ItemStack(Material.FLINT);
        ItemMeta m = it.getItemMeta();
        m.setItemModel(NamespacedKey.fromString("customdisc:mp3_player"));
        m.displayName(text("MP3 Player", NamedTextColor.GOLD));
        m.setMaxStackSize(1);
        m.getPersistentDataContainer().set(keyMp3, PersistentDataType.BYTE, (byte) 1);
        m.getPersistentDataContainer().set(keyMp3Vol, PersistentDataType.INTEGER,
                plugin.getConfig().getInt("mp3.default-volume", 100));
        refreshLore(m);
        it.setItemMeta(m);
        return it;
    }

    boolean isMp3(ItemStack it) {
        return it != null && it.getType() == Material.FLINT && it.hasItemMeta()
                && it.getItemMeta().getPersistentDataContainer().has(keyMp3, PersistentDataType.BYTE);
    }

    boolean hasMp3(Player p) {
        for (ItemStack it : p.getInventory().getContents()) {
            if (isMp3(it)) return true;
        }
        return false;
    }

    String mp3Url(ItemStack it) {
        if (!isMp3(it)) return null;
        return it.getItemMeta().getPersistentDataContainer().get(keyMp3Url, PersistentDataType.STRING);
    }

    int mp3Volume(ItemStack it) {
        if (!isMp3(it)) return 100;
        Integer v = it.getItemMeta().getPersistentDataContainer().get(keyMp3Vol, PersistentDataType.INTEGER);
        int def = plugin.getConfig().getInt("mp3.default-volume", 100);
        return Math.max(10, Math.min(100, v == null ? def : v));
    }

    void setMp3Url(ItemStack it, String url) {
        ItemMeta m = it.getItemMeta();
        m.getPersistentDataContainer().set(keyMp3Url, PersistentDataType.STRING, url);
        refreshLore(m);
        it.setItemMeta(m);
    }

    void setMp3Volume(ItemStack it, int percent) {
        ItemMeta m = it.getItemMeta();
        m.getPersistentDataContainer().set(keyMp3Vol, PersistentDataType.INTEGER, Math.max(10, Math.min(100, percent)));
        refreshLore(m);
        it.setItemMeta(m);
    }

    private void refreshLore(ItemMeta m) {
        PersistentDataContainer pdc = m.getPersistentDataContainer();
        String url = pdc.get(keyMp3Url, PersistentDataType.STRING);
        Integer vol = pdc.get(keyMp3Vol, PersistentDataType.INTEGER);
        List<Component> lore = new ArrayList<>();
        lore.add(text("Right-click to open", NamedTextColor.GRAY));
        lore.add(text("Link: " + (url == null ? "not set" : Util.host(url)), NamedTextColor.DARK_GRAY));
        lore.add(text("Volume: " + (vol == null ? 100 : vol) + "%", NamedTextColor.DARK_GRAY));
        m.lore(lore);
    }

    // ------------------------------------------------------------------ recipe

    void registerRecipe() {
        Bukkit.removeRecipe(recipeKey);
        if (!plugin.getConfig().getBoolean("recipe.enabled", true)) return;
        ShapedRecipe r = new ShapedRecipe(recipeKey, createMp3());
        r.shape("IGI", "IJI", "IRI");
        r.setIngredient('I', Material.IRON_INGOT);
        r.setIngredient('G', Material.GLASS_PANE);
        r.setIngredient('J', Material.JUKEBOX);
        r.setIngredient('R', Material.REDSTONE);
        Bukkit.addRecipe(r);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        if (plugin.getConfig().getBoolean("recipe.enabled", true)) e.getPlayer().discoverRecipe(recipeKey);
    }
}
