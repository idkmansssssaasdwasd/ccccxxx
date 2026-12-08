package me.customdisc;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.TooltipDisplay;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.List;

/** Creates and recognises the custom disc and MP3 player items, and owns the crafting recipe. */
public final class DiscItems {

    public record DiscInfo(String id, String url, String title) {
    }

    public static final int DISC_VARIANTS = 16;

    private final CustomDiscPlugin plugin;
    private final NamespacedKey idKey;
    private final NamespacedKey urlKey;
    private final NamespacedKey titleKey;
    private final NamespacedKey mp3Key;
    private final NamespacedKey recipeKey;

    public DiscItems(CustomDiscPlugin plugin) {
        this.plugin = plugin;
        this.idKey = new NamespacedKey(plugin, "disc_id");
        this.urlKey = new NamespacedKey(plugin, "disc_url");
        this.titleKey = new NamespacedKey(plugin, "disc_title");
        this.mp3Key = new NamespacedKey(plugin, "mp3_player");
        this.recipeKey = new NamespacedKey(plugin, "mp3_player");
    }

    /** The base item is a vanilla Relic disc so a jukebox accepts it. Its look comes from item_model. */
    public ItemStack createDisc(Track track) {
        ItemStack item = new ItemStack(Material.MUSIC_DISC_RELIC);
        ItemMeta meta = item.getItemMeta();
        int variant = Integer.parseInt(track.id().substring(0, 2), 16) % DISC_VARIANTS;
        meta.setItemModel(new NamespacedKey("customdisc", String.format("disc_%02d", variant)));
        meta.displayName(Component.text(track.title()).decoration(TextDecoration.ITALIC, false));
        Messages m = plugin.messages();
        List<Component> lore = new ArrayList<>();
        lore.add(m.component("disc-lore-type").decoration(TextDecoration.ITALIC, false));
        if (!track.uploader().isEmpty()) {
            lore.add(m.component("disc-lore-uploader", Messages.text("uploader", track.uploader()))
                    .decoration(TextDecoration.ITALIC, false));
        }
        if (track.duration() > 0) {
            lore.add(m.component("disc-lore-duration", Messages.text("duration", UrlUtil.formatDuration(track.duration())))
                    .decoration(TextDecoration.ITALIC, false));
        }
        meta.lore(lore);
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        pdc.set(idKey, PersistentDataType.STRING, track.id());
        pdc.set(urlKey, PersistentDataType.STRING, track.url());
        pdc.set(titleKey, PersistentDataType.STRING, track.title());
        item.setItemMeta(meta);
        // hide the vanilla "Relic" song line from the tooltip
        item.setData(DataComponentTypes.TOOLTIP_DISPLAY,
                TooltipDisplay.tooltipDisplay().addHiddenComponents(DataComponentTypes.JUKEBOX_PLAYABLE).build());
        return item;
    }

    public ItemStack createMp3() {
        ItemStack item = new ItemStack(Material.FLINT);
        ItemMeta meta = item.getItemMeta();
        meta.setItemModel(new NamespacedKey("customdisc", "mp3_player"));
        meta.itemName(Component.translatable("item.customdisc.mp3_player", plugin.messages().raw("mp3-name")));
        meta.lore(List.of(
                plugin.messages().component("mp3-lore-1").decoration(TextDecoration.ITALIC, false),
                plugin.messages().component("mp3-lore-2").decoration(TextDecoration.ITALIC, false)));
        meta.setMaxStackSize(1);
        meta.getPersistentDataContainer().set(mp3Key, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    public DiscInfo readDisc(ItemStack item) {
        if (item == null || !item.hasItemMeta()) {
            return null;
        }
        PersistentDataContainer pdc = item.getItemMeta().getPersistentDataContainer();
        String id = pdc.get(idKey, PersistentDataType.STRING);
        String url = pdc.get(urlKey, PersistentDataType.STRING);
        if (id == null || url == null) {
            return null;
        }
        return new DiscInfo(id, url, pdc.getOrDefault(titleKey, PersistentDataType.STRING, "Custom Disc"));
    }

    public boolean isMp3(ItemStack item) {
        return item != null && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(mp3Key, PersistentDataType.BYTE);
    }

    /** True if the MP3 player is anywhere in the player's inventory (hotbar, main, armor, offhand). */
    public boolean hasMp3(Player player) {
        for (ItemStack it : player.getInventory().getContents()) {
            if (isMp3(it)) {
                return true;
            }
        }
        return false;
    }

    public NamespacedKey recipeKey() {
        return recipeKey;
    }

    public void registerRecipe() {
        plugin.getServer().removeRecipe(recipeKey);
        if (!plugin.getConfig().getBoolean("recipe.enabled", true)) {
            return;
        }
        Material center = Material.matchMaterial(plugin.getConfig().getString("recipe.center-material", "JUKEBOX"));
        if (center == null || !center.isItem()) {
            plugin.getLogger().warning("recipe.center-material is not a valid item; using JUKEBOX.");
            center = Material.JUKEBOX;
        }
        ShapedRecipe recipe = new ShapedRecipe(recipeKey, createMp3());
        recipe.shape("I I", "IJI", "IRI");
        recipe.setIngredient('I', Material.IRON_INGOT);
        recipe.setIngredient('J', center);
        recipe.setIngredient('R', Material.REDSTONE);
        plugin.getServer().addRecipe(recipe);
    }
}
