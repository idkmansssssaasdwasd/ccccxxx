package dev.customdisc.pack;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.customdisc.CustomDiscPlugin;
import dev.customdisc.audio.AudioService;
import dev.customdisc.item.ItemFactory;
import dev.customdisc.util.Hashes;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.scheduler.BukkitRunnable;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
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
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Resource packs, split to keep downloads small:
 *  - one static BASE pack (textures/models/lang) that never changes between songs, and
 *  - one tiny pack PER SONG (just that song's .ogg + a one-line sounds.json).
 * A new song therefore only downloads that one small pack; everything the client already has stays cached.
 * Song packs are only sent to players who actually need to hear that song.
 */
public final class PackManager implements Listener {
    public static final UUID BASE_ID = UUID.nameUUIDFromBytes("customdisc:base-pack".getBytes(StandardCharsets.UTF_8));
    private static final LocalDateTime FIXED_TIME = LocalDateTime.of(2020, 1, 1, 0, 0);
    private static final Pattern PACK_FILE = Pattern.compile("[0-9a-f]{40}\\.zip");
    private static final String MCMETA = "{\"pack\":{\"pack_format\":42,\"description\":\"CustomDisc\"}}";
    private static final Gson GSON = new Gson();

    public record PackFile(UUID id, String sha1Hex, byte[] sha1, long size) {}

    private static final class PlayerPack {
        volatile String sentHash;
        volatile String loadedHash;
        volatile String failedHash;
    }

    private record Wait(UUID player, PackFile pack) {}

    private final CustomDiscPlugin plugin;
    private final AudioService audio;
    private final Path packDir;
    private final Map<String, PackFile> trackPacks = new ConcurrentHashMap<>();
    private final Map<UUID, PackFile> byId = new ConcurrentHashMap<>();
    private final Map<UUID, Map<UUID, PlayerPack>> players = new ConcurrentHashMap<>();
    private volatile PackFile base;
    private volatile String baseUrl;
    private HttpServer http;

    public PackManager(CustomDiscPlugin plugin, AudioService audio) {
        this.plugin = plugin;
        this.audio = audio;
        this.packDir = plugin.getDataFolder().toPath().toAbsolutePath().normalize().resolve("pack");
        try {
            Files.createDirectories(packDir);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ lifecycle

    public void start() {
        configureBaseUrl();
        startHttp();
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                buildBase();
                plugin.getLogger().info("Base resource pack ready: " + base.sha1Hex());
            } catch (IOException e) {
                plugin.getLogger().severe("Could not build base resource pack: " + e.getMessage());
            }
        });
    }

    public void stop() {
        if (http != null) http.stop(0);
    }

    private void configureBaseUrl() {
        var cfg = plugin.getConfig();
        String publicUrl = cfg.getString("pack.public-url", "").trim();
        int port = cfg.getInt("pack.port", 8765);
        if (!publicUrl.isEmpty()) {
            baseUrl = publicUrl.endsWith("/") ? publicUrl : publicUrl + "/";
            return;
        }
        String host = cfg.getString("pack.host", "").trim();
        if (!host.isEmpty()) {
            baseUrl = "http://" + host + ":" + port + "/";
            return;
        }
        String ip = Bukkit.getIp();
        if (ip != null && !ip.isBlank() && !ip.equals("0.0.0.0")) {
            baseUrl = "http://" + ip + ":" + port + "/";
            return;
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                HttpClient c = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
                HttpResponse<String> r = c.send(HttpRequest.newBuilder(URI.create("https://api.ipify.org"))
                        .timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
                baseUrl = "http://" + r.body().trim() + ":" + port + "/";
                plugin.getLogger().info("Detected public pack URL: " + baseUrl + " (set pack.host to override)");
            } catch (Exception e) {
                plugin.getLogger().warning("Could not detect public IP. Set pack.host in config.yml, otherwise players cannot download packs.");
            }
        });
    }

    private void startHttp() {
        var cfg = plugin.getConfig();
        if (!cfg.getBoolean("pack.enabled", true)) return;
        int port = cfg.getInt("pack.port", 8765);
        try {
            http = HttpServer.create(new InetSocketAddress(cfg.getString("pack.bind-address", "0.0.0.0"), port), 0);
            http.createContext("/", this::serve);
            http.setExecutor(Executors.newFixedThreadPool(2, r -> {
                Thread t = new Thread(r, "CustomDisc-PackHTTP");
                t.setDaemon(true);
                return t;
            }));
            http.start();
            plugin.getLogger().info("Resource pack HTTP server listening on port " + port);
        } catch (IOException e) {
            plugin.getLogger().severe("Could not start pack HTTP server on port " + port + ": " + e.getMessage()
                    + " - change pack.port or host plugins/CustomDisc/pack yourself (pack.public-url).");
        }
    }

    private void serve(HttpExchange ex) throws IOException {
        try {
            String path = ex.getRequestURI().getPath();
            String name = path.substring(path.lastIndexOf('/') + 1);
            Path file = PACK_FILE.matcher(name).matches() ? packDir.resolve(name) : null;
            if (file == null || !Files.isRegularFile(file)) {
                ex.sendResponseHeaders(404, -1);
                return;
            }
            if (ex.getRequestMethod().equalsIgnoreCase("HEAD")) {
                ex.sendResponseHeaders(200, -1);
                return;
            }
            ex.getResponseHeaders().set("Content-Type", "application/zip");
            ex.sendResponseHeaders(200, Files.size(file));
            try (OutputStream os = ex.getResponseBody()) {
                Files.copy(file, os);
            }
        } catch (IOException ignored) {
            // client disconnected
        } finally {
            ex.close();
        }
    }

    // ------------------------------------------------------------------ building

    private static List<String> baseFiles() {
        List<String> l = new ArrayList<>();
        l.add("pack.mcmeta");
        l.add("assets/customdisc/lang/en_us.json");
        List<String> names = new ArrayList<>(ItemFactory.DISC_MODELS);
        names.add(ItemFactory.MP3_MODEL);
        for (String n : names) {
            l.add("assets/customdisc/items/" + n + ".json");
            l.add("assets/customdisc/models/item/" + n + ".json");
            l.add("assets/customdisc/textures/item/" + n + ".png");
        }
        return l;
    }

    private synchronized void buildBase() throws IOException {
        Path tmp = packDir.resolve("base.zip.tmp");
        try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp)))) {
            zos.setLevel(Deflater.BEST_COMPRESSION);
            for (String path : baseFiles()) {
                byte[] data;
                try (InputStream in = plugin.getResource("resourcepack/" + path)) {
                    data = in == null ? null : in.readAllBytes();
                }
                if (data == null) {
                    plugin.getLogger().severe("Missing bundled resource-pack file: " + path);
                    continue;
                }
                putEntry(zos, path, data);
            }
        }
        base = finish(tmp, BASE_ID);
    }

    /** Makes sure the small per-song pack for this cached .ogg exists. Blocking; call off the main thread. */
    public synchronized void ensureTrackPack(String oggFileName) throws IOException {
        PackFile existing = trackPacks.get(oggFileName);
        if (existing != null && Files.isRegularFile(packDir.resolve(existing.sha1Hex() + ".zip"))) return;
        Path ogg = audio.oggDir().resolve(oggFileName);
        String name = oggFileName.substring(0, oggFileName.length() - 4);
        String event = name.endsWith("_mono") ? "disc." + name.substring(0, name.length() - 5) : "track." + name;

        JsonObject sound = new JsonObject();
        sound.addProperty("name", "customdisc:tracks/" + name);
        sound.addProperty("stream", true);
        JsonArray arr = new JsonArray();
        arr.add(sound);
        JsonObject ev = new JsonObject();
        ev.add("sounds", arr);
        ev.addProperty("subtitle", "subtitles.customdisc.music");
        JsonObject root = new JsonObject();
        root.add(event, ev);

        Path tmp = packDir.resolve("track.zip.tmp");
        try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp), 1 << 16))) {
            zos.setLevel(Deflater.BEST_COMPRESSION);
            putEntry(zos, "pack.mcmeta", MCMETA.getBytes(StandardCharsets.UTF_8));
            putEntry(zos, "assets/customdisc/sounds.json", GSON.toJson(root).getBytes(StandardCharsets.UTF_8));
            zos.setLevel(Deflater.NO_COMPRESSION);
            ZipEntry e = new ZipEntry("assets/customdisc/sounds/tracks/" + oggFileName);
            e.setTimeLocal(FIXED_TIME);
            zos.putNextEntry(e);
            Files.copy(ogg, zos);
            zos.closeEntry();
        }
        UUID id = UUID.nameUUIDFromBytes(("customdisc:track:" + oggFileName).getBytes(StandardCharsets.UTF_8));
        trackPacks.put(oggFileName, finish(tmp, id));
    }

    private PackFile finish(Path tmp, UUID id) throws IOException {
        byte[] sha1 = Hashes.sha1(tmp);
        String hex = Hashes.hex(sha1);
        Path target = packDir.resolve(hex + ".zip");
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        PackFile pf = new PackFile(id, hex, sha1, Files.size(target));
        byId.put(id, pf);
        return pf;
    }

    private static void putEntry(ZipOutputStream zos, String name, byte[] data) throws IOException {
        ZipEntry e = new ZipEntry(name);
        e.setTimeLocal(FIXED_TIME);
        zos.putNextEntry(e);
        zos.write(data);
        zos.closeEntry();
    }

    // ------------------------------------------------------------------ distribution

    public String status() {
        PackFile b = base;
        return (b == null ? "base pack not built yet" : "base " + b.sha1Hex() + " (" + b.size() / 1024 + " KB)")
                + ", " + trackPacks.size() + " song packs, url="
                + (baseUrl == null ? "(unknown - set pack.host)" : baseUrl + (b == null ? "" : b.sha1Hex() + ".zip"));
    }

    private PlayerPack state(Player p, UUID packId) {
        return players.computeIfAbsent(p.getUniqueId(), k -> new ConcurrentHashMap<>())
                .computeIfAbsent(packId, k -> new PlayerPack());
    }

    /** True if this player has the song pack for the given cached .ogg loaded. */
    public boolean hasLoaded(Player p, String oggFileName) {
        PackFile pf = trackPacks.get(oggFileName);
        if (pf == null) return false;
        Map<UUID, PlayerPack> m = players.get(p.getUniqueId());
        PlayerPack st = m == null ? null : m.get(pf.id());
        return st != null && pf.sha1Hex().equals(st.loadedHash);
    }

    private void send(Player p, PackFile pf) {
        if (baseUrl == null) return;
        PlayerPack st = state(p, pf.id());
        st.sentHash = pf.sha1Hex();
        st.failedHash = null;
        boolean isBase = pf.id().equals(BASE_ID);
        p.setResourcePack(pf.id(), baseUrl + pf.sha1Hex() + ".zip", pf.sha1(),
                isBase ? plugin.messages().get("pack.prompt") : null,
                isBase && plugin.getConfig().getBoolean("pack.required", false));
    }

    /**
     * Sends the base pack and the song pack to every given player that lacks them, and completes when they have
     * loaded (or failed/declined/timed out). Main thread only.
     */
    public CompletableFuture<Void> ensurePlayers(Collection<? extends Player> targets, String oggFileName) {
        CompletableFuture<Void> result = new CompletableFuture<>();
        List<PackFile> needed = new ArrayList<>();
        if (base != null) needed.add(base);
        PackFile tp = oggFileName == null ? null : trackPacks.get(oggFileName);
        if (tp != null) needed.add(tp);
        if (baseUrl == null || needed.isEmpty()) {
            result.complete(null);
            return result;
        }
        List<Wait> waiting = new ArrayList<>();
        for (Player p : targets) {
            for (PackFile pf : needed) {
                PlayerPack st = state(p, pf.id());
                if (pf.sha1Hex().equals(st.loadedHash) || pf.sha1Hex().equals(st.failedHash)) continue;
                if (!pf.sha1Hex().equals(st.sentHash)) send(p, pf);
                waiting.add(new Wait(p.getUniqueId(), pf));
            }
        }
        if (waiting.isEmpty()) {
            result.complete(null);
            return result;
        }
        long deadline = System.currentTimeMillis() + plugin.getConfig().getLong("pack.wait-timeout-seconds", 45) * 1000L;
        new BukkitRunnable() {
            @Override
            public void run() {
                boolean done = true;
                for (Wait w : waiting) {
                    if (Bukkit.getPlayer(w.player()) == null) continue;
                    Map<UUID, PlayerPack> m = players.get(w.player());
                    PlayerPack st = m == null ? null : m.get(w.pack().id());
                    if (st == null) continue;
                    String h = w.pack().sha1Hex();
                    if (h.equals(st.loadedHash) || h.equals(st.failedHash)) continue;
                    done = false;
                    break;
                }
                if (done || System.currentTimeMillis() > deadline) {
                    cancel();
                    result.complete(null);
                }
            }
        }.runTaskTimer(plugin, 5L, 5L);
        return result;
    }

    // ------------------------------------------------------------------ events

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        players.remove(p.getUniqueId());
        if (!plugin.getConfig().getBoolean("pack.send-on-join", true)) return;
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            PackFile b = base;
            if (p.isOnline() && b != null) send(p, b);
        }, 40L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        players.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onStatus(PlayerResourcePackStatusEvent e) {
        UUID id = e.getID();
        if (!byId.containsKey(id)) return;
        PlayerPack st = state(e.getPlayer(), id);
        switch (e.getStatus()) {
            case SUCCESSFULLY_LOADED -> {
                st.loadedHash = st.sentHash;
                st.failedHash = null;
            }
            case DECLINED -> {
                st.failedHash = st.sentHash;
                if (BASE_ID.equals(id)) plugin.messages().send(e.getPlayer(), "pack.declined");
            }
            case FAILED_DOWNLOAD, FAILED_RELOAD, INVALID_URL, DISCARDED -> {
                st.failedHash = st.sentHash;
                st.loadedHash = null;
            }
            default -> {
            }
        }
    }
}
