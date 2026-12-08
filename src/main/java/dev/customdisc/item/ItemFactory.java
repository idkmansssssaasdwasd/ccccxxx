package dev.customdisc.item;

import dev.customdisc.CustomDiscPlugin;
import dev.customdisc.audio.TrackInfo;
import dev.customdisc.util.Messages;
import dev.customdisc.util.Text;
import dev.customdisc.util.UrlUtil;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.List;

/** Creates and recognises custom discs and the MP3 player. */
public final class ItemFactory {
    public static final List<String> DISC_MODELS = List.of("disc_youtube", "disc_soundcloud", "disc_tiktok",
            "disc_generic_0", "disc_generic_1", "disc_generic_2", "disc_generic_3");
    public static final String MP3_MODEL = "mp3_player";

    /** Base items: non-playable materials, so the vanilla jukebox never touches them. */
    private static final Material DISC_BASE = Material.DISC_FRAGMENT_5;
    private static final Material MP3_BASE = Material.ECHO_SHARD;

    private final CustomDiscPlugin plugin;
    private final NamespacedKey keyDiscUrl, keyDiscTitle, keyDiscTrack, keyMp3, keyMp3Url, keyMp3Title, recipeKey;

    public ItemFactory(CustomDiscPlugin plugin) {
        this.plugin = plugin;
        keyDiscUrl = new NamespacedKey(plugin, "disc_url");
        keyDiscTitle = new NamespacedKey(plugin, "disc_title");
        keyDiscTrack = new NamespacedKey(plugin, "disc_track");
        keyMp3 = new NamespacedKey(plugin, "mp3_player");
        keyMp3Url = new NamespacedKey(plugin, "mp3_url");
        keyMp3Title = new NamespacedKey(plugin, "mp3_title");
        recipeKey = new NamespacedKey(plugin, "mp3_player");
    }

    public NamespacedKey recipeKey() { return recipeKey; }

    // ------------------------------------------------------------------ recipe

    public void registerRecipe() {
        Bukkit.removeRecipe(recipeKey);
        ShapedRecipe r = new ShapedRecipe(recipeKey, createMp3Player());
        r.shape("IGI", "IJI", "IRI");
        r.setIngredient('I', Material.IRON_INGOT);
        r.setIngredient('G', Material.GLASS_PANE);
        r.setIngredient('J', Material.JUKEBOX);
        r.setIngredient('R', Material.REDSTONE);
        Bukkit.addRecipe(r);
    }

    // ------------------------------------------------------------------ discs

    public ItemStack createDisc(TrackInfo info) {
        Messages m = plugin.messages();
        ItemStack stack = new ItemStack(DISC_BASE);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(noItalic(m.get("item.disc-name", Messages.ph("title", info.title()))));
        List<Component> lore = new ArrayList<>();
        for (Component c : m.list("item.disc-lore",
                Messages.ph("uploader", info.uploader().isBlank() ? "Unknown artist" : info.uploader()),
                Messages.ph("length", Text.formatDuration(info.durationSeconds())),
                Messages.ph("platform", info.platform()),
                Messages.ph("url", Text.shorten(info.url(), 46)))) {
            lore.add(noItalic(c));
        }
        meta.lore(lore);
        meta.setItemModel(new NamespacedKey(plugin, variantFor(info.url())));
        meta.setMaxStackSize(1);
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        pdc.set(keyDiscUrl, PersistentDataType.STRING, info.url());
        pdc.set(keyDiscTitle, PersistentDataType.STRING, info.title());
        pdc.set(keyDiscTrack, PersistentDataType.STRING, info.trackId());
        stack.setItemMeta(meta);
        return stack;
    }

    public static String variantFor(String url) {
        return switch (UrlUtil.platformOf(url)) {
            case YOUTUBE -> "disc_youtube";
            case SOUNDCLOUD -> "disc_soundcloud";
            case TIKTOK -> "disc_tiktok";
            default -> "disc_generic_" + Math.floorMod(url.hashCode(), 4);
        };
    }

    public boolean isDisc(ItemStack s) {
        return s != null && s.getType() == DISC_BASE && s.hasItemMeta()
                && s.getItemMeta().getPersistentDataContainer().has(keyDiscUrl, PersistentDataType.STRING);
    }

    public String discUrl(ItemStack s) {
        return isDisc(s) ? s.getItemMeta().getPersistentDataContainer().get(keyDiscUrl, PersistentDataType.STRING) : null;
    }

    public String discTitle(ItemStack s) {
        return isDisc(s) ? s.getItemMeta().getPersistentDataContainer().get(keyDiscTitle, PersistentDataType.STRING) : null;
    }

    // ------------------------------------------------------------------ MP3 player

    public ItemStack createMp3Player() {
        ItemStack stack = new ItemStack(MP3_BASE);
        ItemMeta meta = stack.getItemMeta();
        meta.setItemModel(new NamespacedKey(plugin, MP3_MODEL));
        meta.setMaxStackSize(1);
        meta.getPersistentDataContainer().set(keyMp3, PersistentDataType.BYTE, (byte) 1);
        applyMp3Meta(meta, null, null);
        stack.setItemMeta(meta);
        return stack;
    }

    public boolean isMp3(ItemStack s) {
        return s != null && s.getType() == MP3_BASE && s.hasItemMeta()
                && s.getItemMeta().getPersistentDataContainer().has(keyMp3, PersistentDataType.BYTE);
    }

    public boolean isCustom(ItemStack s) {
        return isDisc(s) || isMp3(s);
    }

    public String mp3Url(ItemStack s) {
        return isMp3(s) ? s.getItemMeta().getPersistentDataContainer().get(keyMp3Url, PersistentDataType.STRING) : null;
    }

    public String mp3Title(ItemStack s) {
        return isMp3(s) ? s.getItemMeta().getPersistentDataContainer().get(keyMp3Title, PersistentDataType.STRING) : null;
    }

    public void applyMp3Track(ItemStack stack, String url, String title) {
        ItemMeta meta = stack.getItemMeta();
        meta.getPersistentDataContainer().set(keyMp3Url, PersistentDataType.STRING, url);
        meta.getPersistentDataContainer().set(keyMp3Title, PersistentDataType.STRING, title);
        applyMp3Meta(meta, url, title);
        stack.setItemMeta(meta);
    }

    private void applyMp3Meta(ItemMeta meta, String url, String title) {
        Messages m = plugin.messages();
        meta.displayName(noItalic(m.get("item.mp3-name")));
        List<Component> lore = new ArrayList<>();
        for (Component c : m.list("item.mp3-lore")) lore.add(noItalic(c));
        if (url != null) {
            for (Component c : m.list("item.mp3-track-lore", Messages.ph("title", title),
                    Messages.ph("url", Text.shorten(url, 46)))) {
                lore.add(noItalic(c));
            }
        }
        meta.lore(lore);
    }

    public static Component noItalic(Component c) {
        return c.decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }
}
