package dev.customdisc.command;

import dev.customdisc.CustomDiscPlugin;
import dev.customdisc.audio.AudioException;
import dev.customdisc.audio.AudioMode;
import dev.customdisc.audio.TrackInfo;
import dev.customdisc.util.Messages;
import dev.customdisc.util.UrlUtil;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.io.IOException;
import java.util.List;

/** /customdisc <URL> - available to everyone (no permission node on purpose). */
public final class CustomDiscCommand implements CommandExecutor, TabCompleter {
    private final CustomDiscPlugin plugin;

    public CustomDiscCommand(CustomDiscPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            plugin.messages().send(sender, "player-only");
            return true;
        }
        if (args.length < 1) {
            plugin.messages().send(sender, "usage");
            return true;
        }
        UrlUtil.ParsedUrl parsed;
        try {
            parsed = UrlUtil.parse(args[0], plugin.getConfig().getBoolean("audio.allow-any-host", false));
        } catch (AudioException e) {
            plugin.reportError(player, e);
            return true;
        }
        plugin.messages().send(player, "cmd.fetching");
        plugin.audio().resolve(parsed.canonical()).whenComplete((info, error) -> plugin.runMain(() -> {
            if (error != null) {
                plugin.reportError(player, error);
                return;
            }
            give(player, info);
            prefetch(player, info);
        }));
        return true;
    }

    private void give(Player player, TrackInfo info) {
        if (!player.isOnline()) return;
        ItemStack disc = plugin.items().createDisc(info);
        for (ItemStack left : player.getInventory().addItem(disc).values()) {
            player.getWorld().dropItem(player.getLocation(), left);
        }
        plugin.messages().send(player, "cmd.given", Messages.ph("title", info.title()));
    }

    /** Download + convert in the background so the first jukebox play is (almost) instant. */
    private void prefetch(Player player, TrackInfo info) {
        plugin.audio().ensureOgg(info, AudioMode.MONO)
                .thenRunAsync(() -> {
                    try {
                        plugin.packs().ensureTrackPack(AudioMode.MONO.fileName(info.trackId()));
                    } catch (IOException e) {
                        throw new java.util.concurrent.CompletionException(e);
                    }
                }, plugin.audio().executor())
                .whenComplete((v, error) -> plugin.runMain(() -> {
                    if (error != null) plugin.reportError(player, error);
                    else if (player.isOnline()) plugin.messages().send(player, "cmd.ready", Messages.ph("title", info.title()));
                }));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return List.of();
    }
}
