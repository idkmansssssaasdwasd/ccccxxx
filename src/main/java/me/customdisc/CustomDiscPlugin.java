package me.customdisc;

import net.kyori.adventure.text.Component;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

public final class CustomDiscPlugin extends JavaPlugin {

    private Messages messages;
    private ToolManager tools;
    private AudioService audio;
    private VoiceBackend backend;
    private PackHost packs;
    private DiscItems items;
    private JukeboxManager jukebox;
    private Mp3Manager mp3;
    private Mp3Gui gui;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        if (!new File(getDataFolder(), "lang/en_us.yml").exists()) {
            saveResource("lang/en_us.yml", false);
        }
        messages = new Messages(this);
        tools = new ToolManager(this);
        audio = new AudioService(this, tools);
        items = new DiscItems(this);
        packs = new PackHost(this);
        jukebox = new JukeboxManager(this);
        mp3 = new Mp3Manager(this);
        gui = new Mp3Gui(this);
        backend = createBackend();

        getServer().getPluginManager().registerEvents(jukebox, this);
        getServer().getPluginManager().registerEvents(mp3, this);
        getServer().getPluginManager().registerEvents(packs, this);

        DiscCommand command = new DiscCommand(this);
        PluginCommand pc = getCommand("customdisc");
        if (pc != null) {
            pc.setExecutor(command);
            pc.setTabCompleter(command);
        }

        items.registerRecipe();
        jukebox.startPoller();
        mp3.startPoller();
        packs.start();

        // download yt-dlp / ffmpeg now so the first play is fast
        tools.ensure().whenComplete((v, err) -> {
            if (err != null) {
                getLogger().warning("Audio tools are not ready yet: " + describe(err));
            }
        });
    }

    @Override
    public void onDisable() {
        if (mp3 != null) {
            mp3.stopAll();
        }
        if (jukebox != null) {
            jukebox.stopAll();
        }
        if (packs != null) {
            packs.stop();
        }
        if (audio != null) {
            audio.shutdown();
        }
        if (tools != null) {
            tools.shutdown();
        }
    }

    private VoiceBackend createBackend() {
        if (getServer().getPluginManager().getPlugin("voicechat") == null) {
            getLogger().warning("Simple Voice Chat is not installed. Discs and the MP3 player need it to play audio. "
                    + "Install the 'Simple Voice Chat' plugin on the server.");
            return new NoVoiceBackend();
        }
        try {
            return new SvcBackend(this);
        } catch (Throwable t) {
            getLogger().warning("Could not hook into Simple Voice Chat: " + t);
            return new NoVoiceBackend();
        }
    }

    public void reloadAll() {
        reloadConfig();
        messages.reload();
        items.registerRecipe();
    }

    /** Turns any failure into a message that is safe to show a player. */
    public Component errorComponent(Throwable error) {
        Throwable t = error;
        while ((t instanceof CompletionException || t instanceof ExecutionException) && t.getCause() != null) {
            t = t.getCause();
        }
        if (t instanceof AudioException ae) {
            return messages.prefixed("error-reason", Messages.text("reason", ae.getMessage()));
        }
        getLogger().warning("Unexpected error: " + t);
        return messages.prefixed("error-unexpected");
    }

    private static String describe(Throwable error) {
        Throwable t = error;
        while ((t instanceof CompletionException || t instanceof ExecutionException) && t.getCause() != null) {
            t = t.getCause();
        }
        return t.getMessage() == null ? t.toString() : t.getMessage();
    }

    public Messages messages() {
        return messages;
    }

    public ToolManager tools() {
        return tools;
    }

    public AudioService audio() {
        return audio;
    }

    public VoiceBackend backend() {
        return backend;
    }

    public PackHost packs() {
        return packs;
    }

    public DiscItems items() {
        return items;
    }

    public Mp3Manager mp3() {
        return mp3;
    }

    public Mp3Gui gui() {
        return gui;
    }
}
