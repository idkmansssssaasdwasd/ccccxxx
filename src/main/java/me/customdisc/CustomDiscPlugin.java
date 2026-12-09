package me.customdisc;

import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;

public final class CustomDiscPlugin extends JavaPlugin {
    private ExecutorService io;
    Tools tools;
    Audio audio;
    Items items;
    Packs packs;
    Jukeboxes jukeboxes;
    Mp3s mp3s;

    ExecutorService io() {
        return io;
    }

    /** Runs on the main thread (immediately if we are already on it). */
    void sync(Runnable r) {
        if (getServer().isPrimaryThread()) r.run();
        else getServer().getScheduler().runTask(this, r);
    }

    void sendError(CommandSender to, Throwable t) {
        Throwable c = t;
        while ((c instanceof CompletionException || c instanceof ExecutionException) && c.getCause() != null) {
            c = c.getCause();
        }
        if (c instanceof AudioException) {
            to.sendMessage(Util.error(c.getMessage()));
        } else {
            getLogger().log(Level.WARNING, "Unexpected error", c);
            to.sendMessage(Util.error("Something went wrong. See the server console."));
        }
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        io = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "CustomDisc-IO");
            t.setDaemon(true);
            return t;
        });
        tools = new Tools(this);
        audio = new Audio(this);
        items = new Items(this);
        packs = new Packs(this);
        jukeboxes = new Jukeboxes(this);
        mp3s = new Mp3s(this);

        PluginManager pm = getServer().getPluginManager();
        pm.registerEvents(items, this);
        pm.registerEvents(packs, this);
        pm.registerEvents(jukeboxes, this);
        pm.registerEvents(mp3s, this);

        Cmd cmd = new Cmd(this);
        PluginCommand pc = getCommand("customdisc");
        if (pc != null) {
            pc.setExecutor(cmd);
            pc.setTabCompleter(cmd);
        }

        items.registerRecipe();
        jukeboxes.start();
        mp3s.start();
        packs.start();
        tools.ensure().whenComplete((v, e) -> {
            if (e != null) getLogger().warning("Audio tools are not ready: " + Util.detail(e));
        });
    }

    @Override
    public void onDisable() {
        if (jukeboxes != null) jukeboxes.stopAll();
        if (mp3s != null) mp3s.stopAll();
        if (packs != null) packs.stop();
        if (io != null) io.shutdownNow();
    }
}
