package dev.customdisc.item;

import dev.customdisc.CustomDiscPlugin;
import org.bukkit.Keyed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;

/** Stops custom items being used as ingredients (disc fragment -> disc 5, echo shard -> recovery compass). */
public final class CraftListener implements Listener {
    private final CustomDiscPlugin plugin;

    public CraftListener(CustomDiscPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void onPrepare(PrepareItemCraftEvent e) {
        Recipe r = e.getRecipe();
        if (r instanceof Keyed k && k.getKey().equals(plugin.items().recipeKey())) return;
        for (ItemStack s : e.getInventory().getMatrix()) {
            if (plugin.items().isCustom(s)) {
                e.getInventory().setResult(null);
                return;
            }
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        e.getPlayer().discoverRecipe(plugin.items().recipeKey());
    }
}
