package me.customdisc;

import org.bukkit.Bukkit;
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
import java.util.UUID;

final class Cmd implements CommandExecutor, TabCompleter {
    private final CustomDiscPlugin plugin;

    Cmd(CustomDiscPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (a.length == 0 || a[0].equalsIgnoreCase("help")) {
            s.sendMessage(Util.info("Usage: /customdisc <link>  (YouTube, SoundCloud, Bandcamp, direct audio...)"));
            if (s.hasPermission("customdisc.admin")) {
                s.sendMessage(Util.info("Admin: /customdisc reload | bedrock | mp3"));
            }
            return true;
        }
        String sub = a[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "reload" -> {
                if (!s.hasPermission("customdisc.admin")) return noPerm(s);
                plugin.reloadConfig();
                plugin.items.registerRecipe();
                plugin.tools.reset();
                plugin.tools.ensure();
                s.sendMessage(Util.info("Reloaded."));
                return true;
            }
            case "bedrock" -> {
                if (!s.hasPermission("customdisc.admin")) return noPerm(s);
                s.sendMessage(Util.info("Bedrock pack file: " + plugin.packs.bedrockFile().toAbsolutePath()));
                s.sendMessage(Util.info("Copy it into plugins/Geyser-Spigot/packs/ and run /geyser reload. "
                        + "Bedrock players only hear tracks that were in the file when it was exported. "
                        + "Set bedrock.geyser-packs-dir in config.yml to copy it automatically."));
                return true;
            }
            case "mp3" -> {
                if (!s.hasPermission("customdisc.admin")) return noPerm(s);
                if (!(s instanceof Player p)) return playersOnly(s);
                p.getInventory().addItem(plugin.items.createMp3())
                        .values().forEach(i -> p.getWorld().dropItemNaturally(p.getLocation(), i));
                p.sendMessage(Util.info("Here is an MP3 Player."));
                return true;
            }
            default -> {
                if (!(s instanceof Player p)) return playersOnly(s);
                if (!p.hasPermission("customdisc.use")) return noPerm(s);
                String url;
                try {
                    url = Util.normalizeUrl(a[0]);
                } catch (AudioException e) {
                    p.sendMessage(Util.error(e.getMessage()));
                    return true;
                }
                p.sendMessage(Util.info("Looking up that link..."));
                UUID u = p.getUniqueId();
                plugin.audio.prepare(url).whenComplete((t, err) -> plugin.sync(() -> {
                    Player pl = Bukkit.getPlayer(u);
                    if (pl == null) return;
                    if (err != null) {
                        plugin.sendError(pl, err);
                        return;
                    }
                    ItemStack disc = plugin.items.createDisc(url, t);
                    Map<Integer, ItemStack> left = pl.getInventory().addItem(disc);
                    left.values().forEach(i -> pl.getWorld().dropItemNaturally(pl.getLocation(), i));
                    pl.sendMessage(Util.info("You received the disc ", t.title(), "."));
                    plugin.packs.ensure(t.id());
                }));
                return true;
            }
        }
    }

    private boolean noPerm(CommandSender s) {
        s.sendMessage(Util.error("You do not have permission."));
        return true;
    }

    private boolean playersOnly(CommandSender s) {
        s.sendMessage(Util.error("Only players can use this command."));
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String label, String[] a) {
        List<String> out = new ArrayList<>();
        if (a.length == 1 && s.hasPermission("customdisc.admin")) {
            for (String x : List.of("reload", "bedrock", "mp3")) {
                if (x.startsWith(a[0].toLowerCase(Locale.ROOT))) out.add(x);
            }
        }
        return out;
    }
}
