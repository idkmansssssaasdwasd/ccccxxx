package me.customdisc;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * /customdisc [link] | play [link] | stop | status | reload.
 * Open to everybody: the command has no permission node.
 */
public final class DiscCommand implements CommandExecutor, TabCompleter {

    private static final List<String> SUBCOMMANDS = List.of("play", "stop", "status", "reload", "help");

    private final CustomDiscPlugin plugin;

    public DiscCommand(CustomDiscPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        Messages m = plugin.messages();
        if (args.length == 0) {
            m.send(sender, "usage");
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "help" -> m.send(sender, "usage");
            case "reload" -> {
                plugin.reloadAll();
                m.send(sender, "reloaded");
            }
            case "status" -> status(sender);
            case "stop" -> {
                if (sender instanceof Player p) {
                    plugin.mp3().stop(p, true);
                } else {
                    m.send(sender, "players-only");
                }
            }
            case "play" -> {
                if (!(sender instanceof Player p)) {
                    m.send(sender, "players-only");
                } else if (args.length < 2) {
                    m.send(sender, "usage");
                } else {
                    plugin.mp3().play(p, args[1]);
                }
            }
            default -> {
                if (!(sender instanceof Player p)) {
                    m.send(sender, "players-only");
                } else {
                    createDisc(p, args[0]);
                }
            }
        }
        return true;
    }

    private void createDisc(Player player, String raw) {
        Messages m = plugin.messages();
        String url;
        try {
            url = UrlUtil.normalize(raw);
        } catch (IllegalArgumentException e) {
            m.send(player, "invalid-url");
            return;
        }
        m.send(player, "fetching");
        plugin.audio().meta(url).whenComplete((track, err) ->
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    if (!player.isOnline()) {
                        return;
                    }
                    if (err != null) {
                        player.sendMessage(plugin.errorComponent(err));
                        return;
                    }
                    ItemStack disc = plugin.items().createDisc(track);
                    Map<Integer, ItemStack> leftover = player.getInventory().addItem(disc);
                    for (ItemStack rest : leftover.values()) {
                        player.getWorld().dropItemNaturally(player.getLocation(), rest);
                    }
                    m.send(player, "disc-created", Messages.text("title", track.title()));
                    // download and convert in the background so the first play is fast
                    plugin.audio().prepare(url).whenComplete((t, e) -> {
                        if (e != null) {
                            plugin.getLogger().fine("Background prepare failed for " + url + ": " + e);
                        }
                    });
                }));
    }

    private void status(CommandSender sender) {
        Messages m = plugin.messages();
        plugin.tools().ensure();
        sender.sendMessage(m.component("status-header"));
        sender.sendMessage(m.component("status-tools", Messages.text("state", plugin.tools().describe())));
        sender.sendMessage(m.component("status-voice", Messages.text("state", plugin.backend().describe())));
        sender.sendMessage(m.component("status-pack", Messages.text("url", plugin.packs().url())));
        sender.sendMessage(m.component("status-cache", Messages.text("count", String.valueOf(plugin.audio().cachedCount()))));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            for (String s : SUBCOMMANDS) {
                if (s.startsWith(prefix)) {
                    out.add(s);
                }
            }
        }
        return out;
    }
}
