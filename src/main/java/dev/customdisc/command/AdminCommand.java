package dev.customdisc.command;

import dev.customdisc.CustomDiscPlugin;
import dev.customdisc.util.Messages;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class AdminCommand implements CommandExecutor, TabCompleter {
    private final CustomDiscPlugin plugin;

    public AdminCommand(CustomDiscPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "reload" -> {
                plugin.reloadAll();
                plugin.messages().send(sender, "admin.reloaded");
            }
            case "give" -> {
                Player target = args.length > 1 ? Bukkit.getPlayerExact(args[1]) : sender instanceof Player p ? p : null;
                if (target == null) {
                    plugin.messages().send(sender, "admin.unknown-player");
                    return true;
                }
                for (var left : target.getInventory().addItem(plugin.items().createMp3Player()).values()) {
                    target.getWorld().dropItem(target.getLocation(), left);
                }
                plugin.messages().send(sender, "admin.given", Messages.ph("player", target.getName()));
            }
            case "pack" -> sender.sendMessage(Component.text("Pack: " + plugin.packs().status()));
            default -> plugin.messages().send(sender, "admin.usage");
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            for (String s : List.of("reload", "give", "pack")) if (s.startsWith(args[0].toLowerCase(Locale.ROOT))) out.add(s);
        } else if (args.length == 2 && args[0].equalsIgnoreCase("give")) {
            for (Player p : Bukkit.getOnlinePlayers()) out.add(p.getName());
        }
        return out;
    }
}
