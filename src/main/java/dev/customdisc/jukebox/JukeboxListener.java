package dev.customdisc.jukebox;

import dev.customdisc.CustomDiscPlugin;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.Jukebox;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import java.util.List;

public final class JukeboxListener implements Listener {
    private final CustomDiscPlugin plugin;
    private final JukeboxManager manager;

    public JukeboxListener(CustomDiscPlugin plugin, JukeboxManager manager) {
        this.plugin = plugin;
        this.manager = manager;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getHand() != EquipmentSlot.HAND) return;
        Block block = e.getClickedBlock();
        if (block == null || block.getType() != Material.JUKEBOX) return;
        Player player = e.getPlayer();
        ItemStack hand = player.getInventory().getItemInMainHand();
        if (player.isSneaking() && !hand.getType().isAir()) return;

        if (manager.has(block)) {
            e.setCancelled(true);
            manager.eject(block, true);
            return;
        }
        if (!plugin.items().isDisc(hand)) return;
        if (block.getState() instanceof Jukebox vanilla && vanilla.hasRecord()) return;

        e.setCancelled(true);
        ItemStack single = hand.clone();
        single.setAmount(1);
        if (player.getGameMode() != GameMode.CREATIVE) hand.setAmount(hand.getAmount() - 1);
        manager.insert(player, block, single);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (manager.has(e.getBlock())) manager.eject(e.getBlock(), true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent e) {
        ejectAll(e.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) {
        ejectAll(e.blockList());
    }

    private void ejectAll(List<Block> blocks) {
        for (Block b : blocks) {
            if (b.getType() == Material.JUKEBOX && manager.has(b)) manager.eject(b, true);
        }
    }

    @EventHandler
    public void onChunkUnload(ChunkUnloadEvent e) {
        manager.handleChunkUnload(e.getChunk());
    }
}
