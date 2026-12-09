package me.customdisc;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.scheduler.BukkitRunnable;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class Packs implements Listener {
    static final UUID PACK_ID = UUID.nameUUIDFromBytes("customdisc-pack".getBytes(StandardCharsets.UTF_8));
    private static final long FIXED_TIME = 1577836800000L;
    private static final Gson GSON = new Gson();

    private final CustomDiscPlugin plugin;
    private final Path dir;
    private final Path bedrockDir;

    private HttpServer server;
    private volatile String host;
    private volatile String currentFile;
    private volatile String currentHash;
    private volatile byte[] currentHashBytes;
    private volatile Set<String> included = Set.of();

    private final Map<UUID, String> sentHash = new ConcurrentHashMap<>();
    private final Map<UUID, Long> sentAt = new ConcurrentHashMap<>();
    private final Map<UUID, String> loadedHash = new ConcurrentHashMap<>();
    private final Set<UUID> downloading = ConcurrentHashMap.newKeySet();

    Packs(CustomDiscPlugin plugin) {
        this.plugin = plugin;
        this.dir = plugin.getDataFolder().toPath().resolve("pack");
        this.bedrockDir = plugin.getDataFolder().toPath().resolve("bedrock");
    }

    boolean enabled() {
        return plugin.getConfig().getBoolean("pack.enabled", true);
    }

    Path bedrockFile() {
        return bedrockDir.resolve("CustomDisc-Audio.mcpack");
    }

    // ------------------------------------------------------------------ lifecycle

    void start() {
        try {
            Files.createDirectories(dir);
            Files.createDirectories(plugin.audio.cache);
        } catch (IOException e) {
            plugin.getLogger().warning("Could not create pack folders: " + e.getMessage());
        }
        if (!enabled()) return;
        int port = plugin.getConfig().getInt("pack.port", 8765);
        String bind = plugin.getConfig().getString("pack.bind-address", "0.0.0.0");
        try {
            server = HttpServer.create(new InetSocketAddress(bind, port), 0);
            server.createContext("/", ex -> {
                try {
                    String path = ex.getRequestURI().getPath();
                    String name = path.startsWith("/") ? path.substring(1) : path;
                    Path f = dir.resolve(name).normalize();
                    if (!name.matches("pack-[0-9a-f]{40}\\.zip") || !Files.isRegularFile(f)) {
                        ex.sendResponseHeaders(404, -1);
                        return;
                    }
                    long len = Files.size(f);
                    ex.getResponseHeaders().set("Content-Type", "application/zip");
                    if ("HEAD".equalsIgnoreCase(ex.getRequestMethod())) {
                        ex.sendResponseHeaders(200, -1);
                        return;
                    }
                    ex.sendResponseHeaders(200, len);
                    try (OutputStream o = ex.getResponseBody()) {
                        Files.copy(f, o);
                    }
                } catch (Exception ignored) {
                    // the client hung up
                } finally {
                    ex.close();
                }
            });
            server.setExecutor(Executors.newFixedThreadPool(2, r -> {
                Thread t = new Thread(r, "CustomDisc-Pack-HTTP");
                t.setDaemon(true);
                return t;
            }));
            server.start();
            plugin.getLogger().info("Resource pack server listening on port " + port + " (open this TCP port!).");
        } catch (IOException e) {
            plugin.getLogger().severe("Could not start the pack web server on port " + port + ": " + e.getMessage());
            server = null;
        }
        plugin.io().execute(() -> {
            resolveHost();
            try {
                rebuild();
            } catch (Exception e) {
                plugin.getLogger().warning("Could not build the pack: " + Util.detail(e));
            }
            plugin.sync(() -> {
                if (currentHash != null) sendOutdated();
            });
        });
    }

    void stop() {
        if (server != null) server.stop(0);
    }

    private void resolveHost() {
        String cfg = plugin.getConfig().getString("pack.public-host", "auto");
        if (cfg != null && !cfg.isBlank() && !cfg.equalsIgnoreCase("auto")) {
            host = cfg;
            return;
        }
        try {
            HttpClient c = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
            HttpRequest r = HttpRequest.newBuilder(URI.create("https://api.ipify.org")).timeout(Duration.ofSeconds(10)).build();
            String ip = c.send(r, HttpResponse.BodyHandlers.ofString()).body().trim();
            if (ip.matches("[0-9a-fA-F:.]+")) {
                host = ip;
                return;
            }
        } catch (Exception ignored) {
        }
        plugin.getLogger().warning("Could not detect the public IP. Set pack.public-host in config.yml.");
    }

    private String baseUrl() {
        String url = plugin.getConfig().getString("pack.public-url", "");
        if (url != null && !url.isBlank()) return url.replaceAll("/+$", "");
        if (host == null) return null;
        return "http://" + host + ":" + plugin.getConfig().getInt("pack.port", 8765);
    }

    // ------------------------------------------------------------------ building

    private static long mtime(Path p) {
        try {
            return Files.getLastModifiedTime(p).toMillis();
        } catch (IOException e) {
            return 0L;
        }
    }

    /** Rebuilds the Java pack and the Bedrock pack from the cache. Returns true if the Java pack changed. */
    synchronized boolean rebuild() throws IOException {
        Files.createDirectories(dir);
        int max = Math.max(1, plugin.getConfig().getInt("pack.max-tracks", 40));
        List<String> ids = new ArrayList<>();
        try (Stream<Path> s = Files.list(plugin.audio.cache)) {
            s.filter(p -> p.getFileName().toString().endsWith(".ogg"))
                    .sorted(Comparator.<Path>comparingLong(Packs::mtime).reversed())
                    .limit(max)
                    .forEach(p -> {
                        String n = p.getFileName().toString();
                        ids.add(n.substring(0, n.length() - 4));
                    });
        }
        ids.sort(Comparator.naturalOrder());

        byte[] zip = buildJavaZip(ids);
        byte[] hashBytes = Util.sha1(zip);
        String hash = Util.hex(hashBytes);
        boolean changed = !hash.equals(currentHash);
        if (changed) {
            String name = "pack-" + hash + ".zip";
            Files.write(dir.resolve(name), zip);
            currentFile = name;
            currentHashBytes = hashBytes;
            currentHash = hash;
            prune();
        }
        included = new HashSet<>(ids);
        if (changed && plugin.getConfig().getBoolean("bedrock.export", true)) {
            try {
                exportBedrock(ids);
            } catch (Exception e) {
                plugin.getLogger().warning("Could not export the Bedrock pack: " + Util.detail(e));
            }
        }
        return changed;
    }

    private void prune() throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            List<Path> old = s.filter(p -> p.getFileName().toString().startsWith("pack-"))
                    .sorted(Comparator.<Path>comparingLong(Packs::mtime).reversed())
                    .skip(3).toList();
            for (Path p : old) Files.deleteIfExists(p);
        }
    }

    private static ZipEntry entry(String name) {
        ZipEntry e = new ZipEntry(name);
        e.setTime(FIXED_TIME);
        return e;
    }

    private static void put(ZipOutputStream z, String name, byte[] data) throws IOException {
        z.putNextEntry(entry(name));
        z.write(data);
        z.closeEntry();
    }

    private byte[] buildJavaZip(List<String> ids) throws IOException {
        int fmt = plugin.getConfig().getInt("pack.pack-format", 75);
        int maxFmt = plugin.getConfig().getInt("pack.max-format", 1000);
        String mcmeta = "{\"pack\":{\"description\":\"CustomDisc audio and textures\",\"pack_format\":" + fmt
                + ",\"supported_formats\":{\"min_inclusive\":1,\"max_inclusive\":" + maxFmt + "}}}";

        JsonObject sounds = new JsonObject();
        for (String id : ids) {
            JsonObject ev = new JsonObject();
            JsonArray arr = new JsonArray();
            JsonObject s = new JsonObject();
            s.addProperty("name", "customdisc:" + id);
            s.addProperty("stream", true);
            arr.add(s);
            ev.add("sounds", arr);
            sounds.add(id, ev);
        }

        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(bo)) {
            put(z, "pack.mcmeta", mcmeta.getBytes(StandardCharsets.UTF_8));
            put(z, "assets/customdisc/sounds.json", GSON.toJson(sounds).getBytes(StandardCharsets.UTF_8));
            for (String item : List.of("disc", "mp3_player")) {
                put(z, "assets/customdisc/items/" + item + ".json",
                        ("{\"model\":{\"type\":\"minecraft:model\",\"model\":\"customdisc:item/" + item + "\"}}")
                                .getBytes(StandardCharsets.UTF_8));
                put(z, "assets/customdisc/models/item/" + item + ".json",
                        ("{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"customdisc:item/" + item + "\"}}")
                                .getBytes(StandardCharsets.UTF_8));
            }
            put(z, "assets/customdisc/textures/item/disc.png", discPng());
            put(z, "assets/customdisc/textures/item/mp3_player.png", mp3Png());
            for (String id : ids) {
                z.putNextEntry(entry("assets/customdisc/sounds/" + id + ".ogg"));
                Files.copy(plugin.audio.cache.resolve(id + ".ogg"), z);
                z.closeEntry();
            }
        }
        return bo.toByteArray();
    }

    private void exportBedrock(List<String> ids) throws IOException {
        Files.createDirectories(bedrockDir);
        int version = (int) (System.currentTimeMillis() / 60000L);

        JsonObject manifest = GSON.fromJson("{\"format_version\":2,"
                + "\"header\":{\"name\":\"CustomDisc Audio\",\"description\":\"Custom music for CustomDisc\","
                + "\"uuid\":\"7d2a6a40-3c1e-4b6e-9a55-2f0c9e5d1a11\",\"version\":[1,0," + version + "],"
                + "\"min_engine_version\":[1,20,0]},"
                + "\"modules\":[{\"type\":\"resources\",\"uuid\":\"b3f4c2d8-5a71-4e0f-8c3a-6d9e1b7f2a22\","
                + "\"version\":[1,0,0]}]}", JsonObject.class);

        JsonObject defs = new JsonObject();
        for (String id : ids) {
            JsonObject d = new JsonObject();
            d.addProperty("category", "record");
            JsonArray arr = new JsonArray();
            JsonObject s = new JsonObject();
            s.addProperty("name", "sounds/customdisc/" + id);
            s.addProperty("stream", true);
            s.addProperty("is3D", true);
            s.addProperty("volume", 1.0);
            arr.add(s);
            d.add("sounds", arr);
            defs.add("customdisc:" + id, d);
        }
        JsonObject root = new JsonObject();
        root.addProperty("format_version", "1.14.0");
        root.add("sound_definitions", defs);

        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(bo)) {
            put(z, "manifest.json", GSON.toJson(manifest).getBytes(StandardCharsets.UTF_8));
            put(z, "sounds/sound_definitions.json", GSON.toJson(root).getBytes(StandardCharsets.UTF_8));
            for (String id : ids) {
                z.putNextEntry(entry("sounds/customdisc/" + id + ".ogg"));
                Files.copy(plugin.audio.cache.resolve(id + ".ogg"), z);
                z.closeEntry();
            }
        }
        Files.write(bedrockFile(), bo.toByteArray());

        String gp = plugin.getConfig().getString("bedrock.geyser-packs-dir", "");
        if (gp != null && !gp.isBlank()) {
            Path target = Path.of(gp);
            Files.createDirectories(target);
            Files.copy(bedrockFile(), target.resolve("CustomDisc-Audio.mcpack"), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    // ------------------------------------------------------------------ textures

    private static byte[] png(BufferedImage im) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        ImageIO.write(im, "png", bo);
        return bo.toByteArray();
    }

    private static byte[] discPng() throws IOException {
        BufferedImage im = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                double dx = x - 7.5, dy = y - 7.5;
                double d = Math.sqrt(dx * dx + dy * dy);
                if (d > 7.6 || d < 1.6) continue;
                int c;
                if (d > 6.6) c = 0xFF0B3C49;
                else if (d < 3.2) c = 0xFFE8F9FF;
                else c = ((int) d % 2 == 0) ? 0xFF1B6E83 : 0xFF2599B4;
                im.setRGB(x, y, c);
            }
        }
        return png(im);
    }

    private static byte[] mp3Png() throws IOException {
        BufferedImage im = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 16; y++) {
            for (int x = 3; x <= 12; x++) {
                boolean edge = x == 3 || x == 12 || y == 0 || y == 15;
                im.setRGB(x, y, edge ? 0xFF55595E : 0xFFCFD3D8);
            }
        }
        for (int y = 2; y <= 5; y++) {
            for (int x = 5; x <= 10; x++) im.setRGB(x, y, 0xFF49D6F0);
        }
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                double dx = x - 7.5, dy = y - 10.5;
                double d = Math.sqrt(dx * dx + dy * dy);
                if (d <= 1.2) im.setRGB(x, y, 0xFFE8E8E8);
                else if (d <= 3.3) im.setRGB(x, y, 0xFF6B7078);
            }
        }
        return png(im);
    }

    // ------------------------------------------------------------------ sending

    void sendTo(Player p) {
        String base = baseUrl();
        if (!enabled() || base == null || currentFile == null) return;
        p.setResourcePack(PACK_ID, base + "/" + currentFile, currentHashBytes,
                Util.MM.deserialize("<aqua>CustomDisc audio<gray> - needed to hear custom discs and MP3 players."),
                plugin.getConfig().getBoolean("pack.required", false));
        sentHash.put(p.getUniqueId(), currentHash);
        sentAt.put(p.getUniqueId(), System.currentTimeMillis());
    }

    void sendOutdated() {
        if (currentHash == null) return;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!currentHash.equals(sentHash.get(p.getUniqueId()))) sendTo(p);
        }
    }

    /** Makes sure the track is inside the pack and that online players have had time to load it. */
    CompletableFuture<Void> ensure(String id) {
        CompletableFuture<Void> done = new CompletableFuture<>();
        if (!enabled()) {
            done.complete(null);
            return done;
        }
        if (included.contains(id)) {
            plugin.sync(() -> afterBuild(done));
            return done;
        }
        plugin.io().execute(() -> {
            try {
                rebuild();
            } catch (Exception e) {
                plugin.getLogger().warning("Could not rebuild the pack: " + Util.detail(e));
            }
            plugin.sync(() -> afterBuild(done));
        });
        return done;
    }

    private void afterBuild(CompletableFuture<Void> done) {
        sendOutdated();
        final long deadline = System.currentTimeMillis() + plugin.getConfig().getLong("pack.wait-seconds", 25) * 1000L;
        new BukkitRunnable() {
            @Override
            public void run() {
                long now = System.currentTimeMillis();
                boolean wait = false;
                if (now < deadline) {
                    for (Player p : Bukkit.getOnlinePlayers()) {
                        if (blocking(p, now)) {
                            wait = true;
                            break;
                        }
                    }
                }
                if (!wait) {
                    cancel();
                    done.complete(null);
                }
            }
        }.runTaskTimer(plugin, 5L, 5L);
    }

    private boolean blocking(Player p, long now) {
        UUID u = p.getUniqueId();
        if (downloading.contains(u)) return true;
        Long t = sentAt.get(u);
        return t != null && now - t < 3000 && currentHash != null && !currentHash.equals(loadedHash.get(u));
    }

    // ------------------------------------------------------------------ events

    @EventHandler
    public void onStatus(PlayerResourcePackStatusEvent e) {
        if (!PACK_ID.equals(e.getID())) return;
        Player p = e.getPlayer();
        UUID u = p.getUniqueId();
        switch (e.getStatus().name()) {
            case "ACCEPTED", "DOWNLOADED" -> downloading.add(u);
            case "SUCCESSFULLY_LOADED" -> {
                downloading.remove(u);
                loadedHash.put(u, sentHash.getOrDefault(u, ""));
            }
            case "DECLINED" -> {
                downloading.remove(u);
                sentAt.put(u, 0L);
                p.sendMessage(Util.error("You declined the CustomDisc pack, so you will not hear custom music. "
                        + "Enable server resource packs for this server."));
            }
            default -> {
                downloading.remove(u);
                sentAt.put(u, 0L);
            }
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        if (!enabled() || !plugin.getConfig().getBoolean("pack.send-on-join", true)) return;
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (p.isOnline() && currentHash != null && !currentHash.equals(sentHash.get(p.getUniqueId()))) sendTo(p);
        }, 30L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID u = e.getPlayer().getUniqueId();
        downloading.remove(u);
        sentHash.remove(u);
        sentAt.remove(u);
        loadedHash.remove(u);
    }
}
