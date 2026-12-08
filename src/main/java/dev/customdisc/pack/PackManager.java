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
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Builds the dynamic resource pack (static models/textures + generated sounds.json + cached .ogg files),
 * hosts it over HTTP, pushes it to players and tracks who has loaded it.
 */
public final class PackManager implements Listener {
    public static final UUID PACK_ID = UUID.nameUUIDFromBytes("customdisc:dynamic-pack".getBytes(StandardCharsets.UTF_8));
    private static final LocalDateTime FIXED_TIME = LocalDateTime.of(2020, 1, 1, 0, 0);
    private static final Pattern PACK_FILE = Pattern.compile("[0-9a-f]{40}\\.zip");
    private static final Gson GSON = new Gson();

    public record PackInfo(String sha1Hex, byte[] sha1, long size, Set<String> files) {}

    private static final class PlayerPack {
        volatile String sentHash;
        volatile String loadedHash;
        volatile String failedHash;
    }

    private final CustomDiscPlugin plugin;
    private final AudioService audio;
    private final Path packDir;
    private final Map<UUID, PlayerPack> players = new ConcurrentHashMap<>();
    private volatile PackInfo current;
    private volatile String baseUrl;
    private HttpServer http;

    public PackManager(CustomDiscPlugin plugin, AudioService audio) {
        this.plugin = plugin;
        this.audio = audio;
        this.packDir = plugin.getDataFolder().toPath().resolve("pack");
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
                rebuild();
                plugin.getLogger().info("Resource pack ready: " + current.sha1Hex() + " (" + current.files().size() + " audio files)");
            } catch (IOException e) {
                plugin.getLogger().severe("Could not build resource pack: " + e.getMessage());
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
                String detected = r.body().trim();
                baseUrl = "http://" + detected + ":" + port + "/";
                plugin.getLogger().info("Detected public pack URL: " + baseUrl + " (set pack.host to override)");
            } catch (Exception e) {
                plugin.getLogger().warning("Could not detect public IP. Set pack.host in config.yml, otherwise players cannot download the pack.");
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
            http.setExecutor(Executors.newFixedThreadPool(4, r -> {
                Thread t = new Thread(r, "CustomDisc-PackHTTP");
                t.setDaemon(true);
                return t;
            }));
            http.start();
            plugin.getLogger().info("Resource pack HTTP server listening on port " + port);
        } catch (IOException e) {
            plugin.getLogger().severe("Could not start pack HTTP server on port " + port + ": " + e.getMessage()
                    + " - change pack.port or host the files in plugins/CustomDisc/pack yourself (pack.public-url).");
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

    private record Ogg(Path path, String name, long mtime, long size) {}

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

    /** Makes sure the given cached .ogg file is part of the current pack (rebuilds if needed). Blocking. */
    public void ensureContains(String oggFileName) throws IOException {
        PackInfo cur = current;
        if (cur == null || !cur.files().contains(oggFileName)) rebuild();
    }

    public synchronized PackInfo rebuild() throws IOException {
        List<Ogg> all = new ArrayList<>();
        try (Stream<Path> s = Files.list(audio.oggDir())) {
            for (Path p : s.toList()) {
                String n = p.getFileName().toString();
                if (n.endsWith(".ogg")) all.add(new Ogg(p, n, Files.getLastModifiedTime(p).toMillis(), Files.size(p)));
            }
        }
        all.sort(Comparator.comparingLong(Ogg::mtime).reversed());
        long budget = plugin.getConfig().getLong("pack.max-size-mb", 250) * 1024L * 1024L;
        long used = 0;
        List<Ogg> chosen = new ArrayList<>();
        for (Ogg o : all) {
            if (used + o.size() > budget && !chosen.isEmpty()) continue;
            chosen.add(o);
            used += o.size();
        }
        chosen.sort(Comparator.comparing(Ogg::name));

        Path tmp = packDir.resolve("building.zip.tmp");
        try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp), 1 << 16))) {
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
            putEntry(zos, "assets/customdisc/sounds.json", soundsJson(chosen).getBytes(StandardCharsets.UTF_8));
            zos.setLevel(Deflater.NO_COMPRESSION);
            for (Ogg o : chosen) {
                ZipEntry e = new ZipEntry("assets/customdisc/sounds/tracks/" + o.name());
                e.setTimeLocal(FIXED_TIME);
                zos.putNextEntry(e);
                Files.copy(o.path(), zos);
                zos.closeEntry();
            }
        }
        byte[] sha1 = Hashes.sha1(tmp);
        String hex = Hashes.hex(sha1);
        Path target = packDir.resolve(hex + ".zip");
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        Set<String> names = new HashSet<>();
        for (Ogg o : chosen) names.add(o.name());
        PackInfo info = new PackInfo(hex, sha1, Files.size(target), names);
        current = info;
        prune(hex);
        return info;
    }

    private static void putEntry(ZipOutputStream zos, String name, byte[] data) throws IOException {
        ZipEntry e = new ZipEntry(name);
        e.setTimeLocal(FIXED_TIME);
        zos.putNextEntry(e);
        zos.write(data);
        zos.closeEntry();
    }

    private static String soundsJson(List<Ogg> files) {
        JsonObject root = new JsonObject();
        for (Ogg o : files) {
            String base = o.name().substring(0, o.name().length() - 4);
            String event = base.endsWith("_mono") ? "disc." + base.substring(0, base.length() - 5) : "track." + base;
            JsonObject sound = new JsonObject();
            sound.addProperty("name", "customdisc:tracks/" + base);
            sound.addProperty("stream", true);
            JsonArray arr = new JsonArray();
            arr.add(sound);
            JsonObject ev = new JsonObject();
            ev.add("sounds", arr);
            ev.addProperty("subtitle", "subtitles.customdisc.music");
            root.add(event, ev);
        }
        return GSON.toJson(root);
    }

    private void prune(String keepHex) {
        try (Stream<Path> s = Files.list(packDir)) {
            List<Path> zips = s.filter(p -> PACK_FILE.matcher(p.getFileName().toString()).matches()
                    && !p.getFileName().toString().startsWith(keepHex)).sorted(Comparator.comparingLong((Path p) -> {
                try {
                    return Files.getLastModifiedTime(p).toMillis();
                } catch (IOException e) {
                    return 0L;
                }
            }).reversed()).toList();
            for (int i = 2; i < zips.size(); i++) Files.deleteIfExists(zips.get(i));
        } catch (IOException ignored) {
        }
    }

    // ------------------------------------------------------------------ distribution

    public String status() {
        PackInfo c = current;
        return c == null ? "not built yet" : "sha1=" + c.sha1Hex() + ", " + (c.size() / 1024) + " KB, " + c.files().size()
                + " audio files, url=" + (baseUrl == null ? "(unknown - set pack.host)" : baseUrl + c.sha1Hex() + ".zip");
    }

    public boolean hasCurrentPack(Player p) {
        PackInfo c = current;
        PlayerPack st = players.get(p.getUniqueId());
        return c != null && st != null && c.sha1Hex().equals(st.loadedHash);
    }

    private PlayerPack state(Player p) {
        return players.computeIfAbsent(p.getUniqueId(), k -> new PlayerPack());
    }

    private void send(Player p, PackInfo info) {
        if (baseUrl == null) return;
        PlayerPack st = state(p);
        st.sentHash = info.sha1Hex();
        st.failedHash = null;
        p.setResourcePack(PACK_ID, baseUrl + info.sha1Hex() + ".zip", info.sha1(),
                plugin.messages().get("pack.prompt"), plugin.getConfig().getBoolean("pack.required", false));
    }

    /**
     * Pushes the current pack to every given player that does not have it yet and completes when they have
     * loaded it (or failed/declined/timed out). Must be called on the main thread.
     */
    public CompletableFuture<Void> ensurePlayers(Collection<? extends Player> targets) {
        CompletableFuture<Void> result = new CompletableFuture<>();
        PackInfo cur = current;
        if (cur == null || baseUrl == null) {
            result.complete(null);
            return result;
        }
        String hash = cur.sha1Hex();
        List<UUID> waiting = new ArrayList<>();
        for (Player p : targets) {
            PlayerPack st = state(p);
            if (hash.equals(st.loadedHash) || hash.equals(st.failedHash)) continue;
            if (!hash.equals(st.sentHash)) send(p, cur);
            waiting.add(p.getUniqueId());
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
                for (UUID id : waiting) {
                    Player p = Bukkit.getPlayer(id);
                    PlayerPack st = players.get(id);
                    if (p == null || st == null) continue;
                    if (hash.equals(st.loadedHash) || hash.equals(st.failedHash)) continue;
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
            PackInfo c = current;
            if (p.isOnline() && c != null) send(p, c);
        }, 40L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        players.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onStatus(PlayerResourcePackStatusEvent e) {
        if (!PACK_ID.equals(e.getID())) return;
        PlayerPack st = state(e.getPlayer());
        switch (e.getStatus()) {
            case SUCCESSFULLY_LOADED -> {
                st.loadedHash = st.sentHash;
                st.failedHash = null;
            }
            case DECLINED -> {
                st.failedHash = st.sentHash;
                plugin.messages().send(e.getPlayer(), "pack.declined");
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
