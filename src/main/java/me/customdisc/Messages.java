package me.customdisc;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** Language file access (plugins/customdisc/lang/*.yml, MiniMessage format). */
public final class Messages {

    private static final MiniMessage MM = MiniMessage.miniMessage();

    private final CustomDiscPlugin plugin;
    private YamlConfiguration lang = new YamlConfiguration();
    private YamlConfiguration fallback = new YamlConfiguration();

    public Messages(CustomDiscPlugin plugin) {
        this.plugin = plugin;
        reload();
    }

    public void reload() {
        fallback = new YamlConfiguration();
        try (InputStream in = plugin.getResource("lang/en_us.yml")) {
            if (in != null) {
                fallback.load(new InputStreamReader(in, StandardCharsets.UTF_8));
            }
        } catch (IOException | InvalidConfigurationException e) {
            plugin.getLogger().warning("Could not read the built-in language file: " + e.getMessage());
        }
        String code = plugin.getConfig().getString("language", "en_us").toLowerCase();
        File file = new File(plugin.getDataFolder(), "lang/" + code + ".yml");
        lang = file.isFile() ? YamlConfiguration.loadConfiguration(file) : fallback;
    }

    public String raw(String key) {
        String v = lang.getString(key);
        if (v == null) {
            v = fallback.getString(key, key);
        }
        return v;
    }

    public Component component(String key, TagResolver... resolvers) {
        return MM.deserialize(raw(key), resolvers);
    }

    public Component prefixed(String key, TagResolver... resolvers) {
        return MM.deserialize(raw("prefix") + raw(key), resolvers);
    }

    public Component prefixedText(String text) {
        return MM.deserialize(raw("prefix")).append(Component.text(text));
    }

    public void send(CommandSender to, String key, TagResolver... resolvers) {
        to.sendMessage(prefixed(key, resolvers));
    }

    public static TagResolver text(String name, String value) {
        return Placeholder.unparsed(name, value == null ? "" : value);
    }
}
