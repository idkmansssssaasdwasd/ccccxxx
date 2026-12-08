package dev.customdisc;

import dev.customdisc.audio.AudioException;
import dev.customdisc.audio.AudioService;
import dev.customdisc.audio.PlaybackService;
import dev.customdisc.audio.ToolManager;
import dev.customdisc.command.AdminCommand;
import dev.customdisc.command.CustomDiscCommand;
import dev.customdisc.item.CraftListener;
import dev.customdisc.item.ItemFactory;
import dev.customdisc.jukebox.JukeboxListener;
import dev.customdisc.jukebox.JukeboxManager;
import dev.customdisc.mp3.Mp3Listener;
import dev.customdisc.mp3.Mp3Manager;
import dev.customdisc.pack.PackManager;
import dev.customdisc.util.Messages;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

public final class CustomDiscPlugin extends JavaPlugin {
    private Messages messages;
    private ItemFactory items;
    private ToolManager tools;
    private AudioService audio;
    private PackManager packs;
    private PlaybackService playback;
    private JukeboxManager jukeboxes;
    private Mp3Manager mp3;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        messages = new Messages(this);
        messages.load();
        items = new ItemFactory(this);
        tools = new ToolManager(this);
        audio = new AudioService(this, tools);
        packs = new PackManager(this, audio);
        playback = new PlaybackService(this, audio, packs);
        jukeboxes = new JukeboxManager(this);
        mp3 = new Mp3Manager(this);

        items.registerRecipe();
        packs.start();
        jukeboxes.start();
        mp3.start();

        var pm = Bukkit.getPluginManager();
        pm.registerEvents(packs, this);
        pm.registerEvents(new JukeboxListener(this, jukeboxes), this);
        pm.registerEvents(new Mp3Listener(this), this);
        pm.registerEvents(new CraftListener(this), this);

        PluginCommand cd = getCommand("customdisc");
        if (cd != null) {
            CustomDiscCommand exec = new CustomDiscCommand(this);
            cd.setExecutor(exec);
            cd.setTabCompleter(exec);
        }
        PluginCommand admin = getCommand("customdiscadmin");
        if (admin != null) {
            AdminCommand exec = new AdminCommand(this);
            admin.setExecutor(exec);
            admin.setTabCompleter(exec);
        }

        // Prepare yt-dlp / ffmpeg in the background so the first /customdisc is fast.
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            try {
                tools.ensureInstalled();
                getLogger().info("Audio tools ready.");
            } catch (AudioException e) {
                getLogger().warning("Audio tools are not ready yet: " + e.getMessage());
            }
            audio.cleanup();
        });
    }

    @Override
    public void onDisable() {
        if (mp3 != null) mp3.shutdown();
        if (jukeboxes != null) jukeboxes.shutdown();
        if (packs != null) packs.stop();
        if (audio != null) audio.shutdown();
    }

    public void reloadAll() {
        reloadConfig();
        messages.load();
        items.registerRecipe();
    }

    /** Runs on the main thread (immediately if already there). */
    public void runMain(Runnable r) {
        if (Bukkit.isPrimaryThread()) {
            r.run();
        } else if (isEnabled()) {
            Bukkit.getScheduler().runTask(this, r);
        }
    }

    public void reportError(CommandSender to, Throwable t) {
        Throwable root = t;
        while ((root instanceof CompletionException || root instanceof ExecutionException) && root.getCause() != null) {
            root = root.getCause();
        }
        if (root instanceof AudioException ae) {
            to.sendMessage(messages.prefixed(ae.key(), Messages.ph("detail", ae.detail())));
        } else {
            getLogger().log(java.util.logging.Level.SEVERE, "Unexpected error", root);
            messages.send(to, "error.unexpected");
        }
    }

    public Messages messages() { return messages; }
    public ItemFactory items() { return items; }
    public AudioService audio() { return audio; }
    public PackManager packs() { return packs; }
    public PlaybackService playback() { return playback; }
    public Mp3Manager mp3() { return mp3; }
    public JukeboxManager jukeboxes() { return jukeboxes; }
}
