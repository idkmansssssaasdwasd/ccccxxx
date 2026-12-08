package dev.customdisc.audio;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.customdisc.CustomDiscPlugin;
import dev.customdisc.util.Hashes;
import dev.customdisc.util.UrlUtil;
import org.bukkit.configuration.file.FileConfiguration;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/** Resolves track metadata with yt-dlp, downloads audio, converts it to Ogg Vorbis, and caches everything. */
public final class AudioService {
    private static final Gson GSON = new Gson();

    private final CustomDiscPlugin plugin;
    private final ToolManager tools;
    private final ExecutorService executor;
    private final Path metaDir;
    private final Path srcDir;
    private final Path oggDir;
    private final ConcurrentHashMap<String, CompletableFuture<TrackInfo>> metaFlights = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CompletableFuture<Path>> oggFlights = new ConcurrentHashMap<>();

    public AudioService(CustomDiscPlugin plugin, ToolManager tools) {
        this.plugin = plugin;
        this.tools = tools;
        Path cache = plugin.getDataFolder().toPath().toAbsolutePath().normalize().resolve("cache");
        this.metaDir = cache.resolve("meta");
        this.srcDir = cache.resolve("source");
        this.oggDir = cache.resolve("ogg");
        try {
            Files.createDirectories(metaDir);
            Files.createDirectories(srcDir);
            Files.createDirectories(oggDir);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        int threads = Math.max(1, plugin.getConfig().getInt("audio.threads", 2));
        AtomicInteger n = new AtomicInteger();
        this.executor = Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r, "CustomDisc-Audio-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }

    public ExecutorService executor() { return executor; }

    public Path oggDir() { return oggDir; }

    public void shutdown() { executor.shutdownNow(); }

    // ------------------------------------------------------------------ public API

    /** Resolves title/duration/track id for a canonical URL (cached on disk). */
    public CompletableFuture<TrackInfo> resolve(String url) {
        return flight(metaFlights, url, () -> resolveBlocking(url));
    }

    /** Ensures the .ogg for this track/mode exists in the cache and returns its path. */
    public CompletableFuture<Path> ensureOgg(TrackInfo info, AudioMode mode) {
        String fileName = mode.fileName(info.trackId());
        return flight(oggFlights, fileName, () -> {
            Path out = oggDir.resolve(fileName);
            if (Files.isRegularFile(out) && Files.size(out) > 0) {
                Files.setLastModifiedTime(out, FileTime.from(Instant.now()));
                return out;
            }
            Path src = findSource(info.trackId());
            if (src == null) src = download(info);
            convert(src, out, mode);
            return out;
        });
    }

    /** Removes old downloaded source files (the converted .ogg files are kept). */
    public void cleanup() {
        int days = plugin.getConfig().getInt("audio.source-retention-days", 7);
        if (days <= 0) return;
        Instant limit = Instant.now().minus(Duration.ofDays(days));
        try (Stream<Path> s = Files.list(srcDir)) {
            for (Path p : s.toList()) {
                try {
                    if (Files.getLastModifiedTime(p).toInstant().isBefore(limit)) Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            }
        } catch (IOException ignored) {
        }
    }

    // ------------------------------------------------------------------ metadata

    private TrackInfo resolveBlocking(String url) throws AudioException {
        Path metaFile = metaDir.resolve(Hashes.sha1Hex(url).substring(0, 24) + ".json");
        TrackInfo cached = readMeta(metaFile, url);
        if (cached != null) return cached;

        checkHost(url);
        ProcessRunner.Result r = runYtDlp(Duration.ofSeconds(90), url, List.of("--dump-single-json"));
        if (r.exitCode() != 0 && shouldRetryAfterUpdate(r.stderr()) && tools.forceUpdateYtDlp()) {
            r = runYtDlp(Duration.ofSeconds(90), url, List.of("--dump-single-json"));
        }
        if (r.exitCode() != 0) throw mapYtDlpError(r.stderr());

        JsonObject o;
        try {
            o = JsonParser.parseString(r.stdout().trim()).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new AudioException("error.extract-failed", "unreadable yt-dlp output");
        }
        if (bool(o, "is_live")) throw new AudioException("error.live");
        int duration = 0;
        if (o.has("duration") && !o.get("duration").isJsonNull()) {
            try {
                duration = (int) Math.ceil(o.get("duration").getAsDouble());
            } catch (RuntimeException ignored) {
            }
        }
        int max = plugin.getConfig().getInt("audio.max-duration-seconds", 900);
        if (max > 0 && duration > max) throw new AudioException("error.too-long", String.valueOf(Math.max(1, max / 60)));

        String extractor = str(o, "extractor_key", str(o, "extractor", "web"));
        String videoId = str(o, "id", url);
        String trackId = Hashes.sha1Hex(extractor.toLowerCase(Locale.ROOT) + ":" + videoId).substring(0, 16);
        String title = str(o, "title", "Unknown title").replaceAll("\\s+", " ").trim();
        if (title.length() > 100) title = title.substring(0, 99) + "…";
        String uploader = str(o, "artist", str(o, "uploader", str(o, "channel", "")));
        UrlUtil.Platform platform = UrlUtil.platformOf(url);
        String platformName = platform == UrlUtil.Platform.OTHER ? extractor : platform.display();

        TrackInfo info = new TrackInfo(url, trackId, title, uploader, duration, platformName);
        writeMeta(metaFile, info);
        return info;
    }

    private TrackInfo readMeta(Path file, String url) {
        if (!Files.isRegularFile(file)) return null;
        try {
            JsonObject o = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            if (!o.has("trackId")) return null;
            return new TrackInfo(url, o.get("trackId").getAsString(), str(o, "title", "Unknown title"),
                    str(o, "uploader", ""), o.has("duration") ? o.get("duration").getAsInt() : 0, str(o, "platform", "Web"));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private void writeMeta(Path file, TrackInfo info) {
        JsonObject o = new JsonObject();
        o.addProperty("url", info.url());
        o.addProperty("trackId", info.trackId());
        o.addProperty("title", info.title());
        o.addProperty("uploader", info.uploader());
        o.addProperty("duration", info.durationSeconds());
        o.addProperty("platform", info.platform());
        try {
            Files.writeString(file, GSON.toJson(o), StandardCharsets.UTF_8);
        } catch (IOException e) {
            plugin.getLogger().warning("Could not write metadata cache: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ download + convert

    private Path download(TrackInfo info) throws AudioException {
        checkHost(info.url());
        int maxMb = plugin.getConfig().getInt("audio.max-download-mb", 150);
        String template = srcDir.resolve(info.trackId() + ".%(ext)s").toString();
        List<String> extra = new ArrayList<>(List.of("-f", "bestaudio/best", "--no-part", "--no-mtime",
                "--max-filesize", maxMb + "M", "-o", template));
        ProcessRunner.Result r = runYtDlp(Duration.ofMinutes(10), info.url(), extra);
        if (r.exitCode() != 0 && shouldRetryAfterUpdate(r.stderr()) && tools.forceUpdateYtDlp()) {
            r = runYtDlp(Duration.ofMinutes(10), info.url(), extra);
        }
        if (r.exitCode() != 0) throw mapYtDlpError(r.stderr());
        Path src = findSource(info.trackId());
        if (src == null) throw new AudioException("error.download-failed", "no file was produced (file too large?)");
        return src;
    }

    private Path findSource(String trackId) {
        try (Stream<Path> s = Files.list(srcDir)) {
            return s.filter(p -> {
                String n = p.getFileName().toString();
                return n.startsWith(trackId + ".") && !n.endsWith(".part") && !n.endsWith(".ytdl") && !n.endsWith(".temp");
            }).findFirst().orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    private void convert(Path src, Path out, AudioMode mode) throws AudioException {
        FileConfiguration cfg = plugin.getConfig();
        Path tmp = out.resolveSibling(out.getFileName() + ".tmp");
        List<String> cmd = new ArrayList<>(List.of(tools.ffmpeg().toString(), "-y", "-nostdin", "-hide_banner",
                "-loglevel", "error", "-i", src.toString(), "-vn", "-map", "0:a:0", "-map_metadata", "-1", "-threads", "1"));
        int max = cfg.getInt("audio.max-duration-seconds", 900);
        if (max > 0) {
            cmd.add("-t");
            cmd.add(String.valueOf(max + 5));
        }
        if (cfg.getBoolean("audio.normalize", false)) {
            cmd.add("-af");
            cmd.add("loudnorm=I=-16:TP=-1.5:LRA=11");
        }
        cmd.addAll(List.of("-ac", mode == AudioMode.MONO ? "1" : "2", "-ar", "44100"));
        if (tools.vorbisEncoder().equals("libvorbis")) {
            cmd.addAll(List.of("-c:a", "libvorbis", "-q:a", String.valueOf(cfg.getDouble("audio.quality", 4.0))));
        } else {
            cmd.addAll(List.of("-c:a", "vorbis", "-strict", "-2", "-b:a", "128k"));
        }
        cmd.addAll(List.of("-f", "ogg", tmp.toString()));
        try {
            ProcessRunner.Result r = ProcessRunner.run(cmd, tools.toolsDir(), tools.environment(),
                    Duration.ofSeconds(cfg.getInt("audio.convert-timeout-seconds", 600)));
            if (r.exitCode() != 0 || !Files.isRegularFile(tmp) || Files.size(tmp) == 0) {
                Files.deleteIfExists(tmp);
                String err = r.stderr().toLowerCase(Locale.ROOT);
                if (err.contains("matches no streams") || err.contains("does not contain any stream")) {
                    throw new AudioException("error.no-audio");
                }
                plugin.getLogger().warning("ffmpeg failed: " + r.stderr());
                throw new AudioException("error.convert-failed", lastLine(r.stderr()));
            }
            Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING);
            Files.setLastModifiedTime(out, FileTime.from(Instant.now()));
        } catch (IOException e) {
            throw new AudioException("error.convert-failed", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AudioException("error.timeout");
        }
    }

    // ------------------------------------------------------------------ yt-dlp plumbing

    private ProcessRunner.Result runYtDlp(Duration timeout, String url, List<String> extra) throws AudioException {
        try {
            List<String> cmd = new ArrayList<>(List.of(tools.ytdlp().toString(), "--ignore-config", "--no-warnings",
                    "--no-colors", "--no-progress", "--no-playlist", "--socket-timeout", "20",
                    "--cache-dir", tools.toolsDir().resolve("ytdlp-cache").toString()));
            String cookies = plugin.getConfig().getString("audio.cookies-file", "").trim();
            if (!cookies.isEmpty()) {
                Path p = Path.of(cookies);
                if (!p.isAbsolute()) p = plugin.getDataFolder().toPath().toAbsolutePath().normalize().resolve(cookies);
                p = p.toAbsolutePath();
                cmd.add("--cookies");
                cmd.add(p.toString());
            }
            cmd.addAll(plugin.getConfig().getStringList("audio.extra-ytdlp-args"));
            cmd.addAll(extra);
            cmd.add("--");
            cmd.add(url);
            return ProcessRunner.run(cmd, tools.toolsDir(), tools.environment(), timeout);
        } catch (IOException e) {
            throw new AudioException("error.extract-failed", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AudioException("error.timeout");
        }
    }

    private static boolean shouldRetryAfterUpdate(String stderr) {
        String s = stderr.toLowerCase(Locale.ROOT);
        return s.contains("unable to extract") || s.contains("nsig") || s.contains("signature")
                || s.contains("http error 403") || s.contains("requested format is not available");
    }

    private AudioException mapYtDlpError(String stderr) {
        plugin.getLogger().warning("yt-dlp error: " + stderr.trim());
        String s = stderr.toLowerCase(Locale.ROOT);
        if (s.contains("sign in to confirm") || s.contains("not a bot")) return new AudioException("error.bot-check");
        if (s.contains("confirm your age") || s.contains("age-restricted") || s.contains("age restricted")) return new AudioException("error.age");
        if (s.contains("private video") || s.contains("video unavailable") || s.contains("is not available")
                || s.contains("has been removed") || s.contains("members-only") || s.contains("this video is private")) {
            if (s.contains("country") || s.contains("geo")) return new AudioException("error.geo");
            return new AudioException("error.unavailable");
        }
        if (s.contains("unsupported url")) return new AudioException("error.unsupported-url");
        if (s.contains("geo") && s.contains("restrict")) return new AudioException("error.geo");
        return new AudioException("error.extract-failed", lastLine(stderr));
    }

    private static String lastLine(String s) {
        String[] lines = s.trim().split("\\R");
        String l = lines.length == 0 ? "" : lines[lines.length - 1].trim();
        return l.length() > 200 ? l.substring(0, 200) : l;
    }

    // ------------------------------------------------------------------ safety

    /** Blocks hosts that resolve to loopback/private addresses (SSRF protection for non-allow-listed sites). */
    private void checkHost(String url) throws AudioException {
        UrlUtil.ParsedUrl parsed = UrlUtil.parse(url, true);
        if (parsed.knownHost()) return;
        String host = URI.create(parsed.canonical()).getHost();
        try {
            for (InetAddress a : InetAddress.getAllByName(host)) {
                if (isPrivate(a)) throw new AudioException("error.private-host");
            }
        } catch (UnknownHostException e) {
            throw new AudioException("error.invalid-url");
        }
    }

    private static boolean isPrivate(InetAddress a) {
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress()
                || a.isMulticastAddress()) return true;
        byte[] b = a.getAddress();
        if (a instanceof Inet6Address) return (b[0] & 0xfe) == 0xfc;
        if (a instanceof Inet4Address) return (b[0] & 0xff) == 100 && (b[1] & 0xc0) == 0x40;
        return false;
    }

    // ------------------------------------------------------------------ misc

    private <T> CompletableFuture<T> flight(ConcurrentHashMap<String, CompletableFuture<T>> map, String key, Callable<T> work) {
        CompletableFuture<T> existing = map.get(key);
        if (existing != null) return existing;
        CompletableFuture<T> created = new CompletableFuture<>();
        existing = map.putIfAbsent(key, created);
        if (existing != null) return existing;
        try {
            executor.execute(() -> {
                try {
                    created.complete(work.call());
                } catch (Throwable t) {
                    created.completeExceptionally(t);
                } finally {
                    map.remove(key, created);
                }
            });
        } catch (RejectedExecutionException e) {
            map.remove(key, created);
            created.completeExceptionally(e);
        }
        return created;
    }

    private static String str(JsonObject o, String key, String def) {
        JsonElement e = o.get(key);
        if (e == null || e.isJsonNull()) return def;
        try {
            String s = e.getAsString();
            return s.isBlank() ? def : s;
        } catch (RuntimeException ex) {
            return def;
        }
    }

    private static boolean bool(JsonObject o, String key) {
        JsonElement e = o.get(key);
        try {
            return e != null && !e.isJsonNull() && e.getAsBoolean();
        } catch (RuntimeException ex) {
            return false;
        }
    }
}
