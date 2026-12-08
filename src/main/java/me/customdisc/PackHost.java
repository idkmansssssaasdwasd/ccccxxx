package me.customdisc;

import com.sun.net.httpserver.HttpServer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Hosts the small, never-changing texture pack (disc and MP3 player models). Music does not use it.
 * Because the file never changes, a player's client downloads it once and caches it.
 */
public final class PackHost implements Listener {

    private static final UUID PACK_ID = UUID.fromString("5e0d8b8e-6a2f-4c6e-9d5c-2f4b1d7a9c01");

    private final CustomDiscPlugin plugin;
    private volatile byte[] zip;
    private volatile byte[] sha1;
    private volatile String sha1Hex;
    private volatile String host;
    private HttpServer server;

    public PackHost(CustomDiscPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        if (!plugin.getConfig().getBoolean("pack.enabled", true)) {
            return;
        }
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                buildZip();
                Files.write(plugin.getDataFolder().toPath().resolve("CustomDisc-Textures.zip"), zip);
                startHttp();
                resolveHost();
                plugin.getLogger().info("Texture pack available at " + url());
            } catch (Exception e) {
                plugin.getLogger().warning("Texture pack web server could not start (music still works): " + e.getMessage());
            }
        });
    }

    public void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    public String url() {
        if (zip == null || sha1Hex == null) {
            return "(not ready)";
        }
        String base = plugin.getConfig().getString("pack.public-url", "").trim();
        if (base.isEmpty()) {
            base = "http://" + host + ":" + plugin.getConfig().getInt("pack.port", 8765);
        } else if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/pack.zip?v=" + sha1Hex.substring(0, 12);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        player.discoverRecipe(plugin.items().recipeKey());
        if (!plugin.getConfig().getBoolean("pack.enabled", true) || !plugin.getConfig().getBoolean("pack.send-on-join", true)) {
            return;
        }
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            if (player.isOnline() && zip != null && host != null) {
                player.setResourcePack(PACK_ID, url(), sha1, plugin.messages().component("pack-prompt"), false);
            }
        }, 40L);
    }

    // ---------------------------------------------------------------- internals

    private static List<String> entries() {
        List<String> l = new ArrayList<>();
        l.add("pack.mcmeta");
        l.add("assets/customdisc/lang/en_us.json");
        l.add("assets/customdisc/items/mp3_player.json");
        l.add("assets/customdisc/models/item/mp3_player.json");
        l.add("assets/customdisc/textures/item/mp3_player.png");
        for (int i = 0; i < DiscItems.DISC_VARIANTS; i++) {
            String n = String.format("disc_%02d", i);
            l.add("assets/customdisc/items/" + n + ".json");
            l.add("assets/customdisc/models/item/" + n + ".json");
            l.add("assets/customdisc/textures/item/" + n + ".png");
        }
        return l;
    }

    private void buildZip() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(bytes)) {
            for (String entry : entries()) {
                try (InputStream in = plugin.getResource("pack/" + entry)) {
                    if (in == null) {
                        throw new IOException("missing resource pack/" + entry);
                    }
                    ZipEntry ze = new ZipEntry(entry);
                    ze.setTime(0L); // keep the zip (and its hash) identical on every start
                    out.putNextEntry(ze);
                    in.transferTo(out);
                    out.closeEntry();
                }
            }
        }
        byte[] data = bytes.toByteArray();
        byte[] hash = MessageDigest.getInstance("SHA-1").digest(data);
        StringBuilder hex = new StringBuilder();
        for (byte b : hash) {
            hex.append(String.format("%02x", b));
        }
        this.sha1 = hash;
        this.sha1Hex = hex.toString();
        this.zip = data;
    }

    private void startHttp() throws IOException {
        String bind = plugin.getConfig().getString("pack.bind-address", "0.0.0.0");
        int port = plugin.getConfig().getInt("pack.port", 8765);
        HttpServer s = HttpServer.create(new InetSocketAddress(bind, port), 0);
        s.createContext("/pack.zip", exchange -> {
            try {
                byte[] data = zip;
                exchange.getResponseHeaders().add("Content-Type", "application/zip");
                if ("HEAD".equalsIgnoreCase(exchange.getRequestMethod())) {
                    exchange.sendResponseHeaders(200, -1);
                } else {
                    exchange.sendResponseHeaders(200, data.length);
                    try (OutputStream o = exchange.getResponseBody()) {
                        o.write(data);
                    }
                }
            } finally {
                exchange.close();
            }
        });
        s.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "customdisc-pack-http");
            t.setDaemon(true);
            return t;
        }));
        s.start();
        this.server = s;
    }

    private void resolveHost() {
        String configured = plugin.getConfig().getString("pack.public-host", "auto").trim();
        if (!configured.isEmpty() && !configured.equalsIgnoreCase("auto")) {
            host = configured;
            return;
        }
        try {
            HttpURLConnection c = (HttpURLConnection) URI.create("https://api.ipify.org").toURL().openConnection();
            c.setConnectTimeout(5000);
            c.setReadTimeout(5000);
            try (InputStream in = c.getInputStream()) {
                String ip = new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
                if (!ip.isEmpty()) {
                    host = ip;
                    return;
                }
            }
        } catch (Exception ignored) {
            // fall through to the configured server ip
        }
        String ip = plugin.getServer().getIp();
        host = ip == null || ip.isBlank() ? "127.0.0.1" : ip;
    }

    /** Path of the generated zip for server owners who prefer to host it themselves. */
    public Path zipPath() {
        return plugin.getDataFolder().toPath().resolve("CustomDisc-Textures.zip");
    }
}
