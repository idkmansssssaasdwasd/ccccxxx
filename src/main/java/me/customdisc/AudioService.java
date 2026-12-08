package me.customdisc;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;

/** Looks up titles and downloads/converts/caches audio, always off the main thread. */
public final class AudioService {

    private final CustomDiscPlugin plugin;
    private final ToolManager tools;
    private final Path cacheDir;
    private final Path audioDir;
    private final Path indexFile;
    private final YamlConfiguration index;
    private final ConcurrentHashMap<String, CompletableFuture<Track>> inflight = new ConcurrentHashMap<>();
    private final ExecutorService exec = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "customdisc-audio");
        t.setDaemon(true);
        return t;
    });

    public AudioService(CustomDiscPlugin plugin, ToolManager tools) {
        this.plugin = plugin;
        this.tools = tools;
        this.cacheDir = plugin.getDataFolder().toPath().resolve(plugin.getConfig().getString("cache.directory", "cache"));
        this.audioDir = cacheDir.resolve("audio");
        this.indexFile = cacheDir.resolve("index.yml");
        try {
            Files.createDirectories(audioDir);
        } catch (IOException e) {
            plugin.getLogger().warning("Could not create cache folder: " + e.getMessage());
        }
        this.index = Files.exists(indexFile) ? YamlConfiguration.loadConfiguration(indexFile.toFile()) : new YamlConfiguration();
    }

    public void shutdown() {
        exec.shutdownNow();
    }

    public Path file(Track track) {
        return audioDir.resolve(track.id() + ".audio");
    }

    public int cachedCount() {
        try (Stream<Path> s = Files.list(audioDir)) {
            return (int) s.filter(p -> p.getFileName().toString().endsWith(".audio")).count();
        } catch (IOException e) {
            return 0;
        }
    }

    /** Title/uploader/duration only (fast). */
    public CompletableFuture<Track> meta(String url) {
        return submit(() -> loadMeta(url, UrlUtil.idFor(url)));
    }

    /** Metadata plus a cached, converted audio file. Concurrent calls for one link share one job. */
    public CompletableFuture<Track> prepare(String url) {
        String id = UrlUtil.idFor(url);
        CompletableFuture<Track> created = new CompletableFuture<>();
        CompletableFuture<Track> existing = inflight.putIfAbsent(id, created);
        if (existing != null) {
            return existing;
        }
        exec.execute(() -> {
            try {
                created.complete(doPrepare(url, id));
            } catch (Throwable t) {
                created.completeExceptionally(t);
            } finally {
                inflight.remove(id);
            }
        });
        return created;
    }

    private CompletableFuture<Track> submit(Callable<Track> job) {
        CompletableFuture<Track> f = new CompletableFuture<>();
        exec.execute(() -> {
            try {
                f.complete(job.call());
            } catch (Throwable t) {
                f.completeExceptionally(t);
            }
        });
        return f;
    }

    // ---------------------------------------------------------------- pipeline

    private Track doPrepare(String url, String id) throws Exception {
        Track track = loadMeta(url, id);
        Path file = file(track);
        if (Files.isRegularFile(file) && Files.size(file) > 0) {
            return track;
        }
        download(track, file);
        return track;
    }

    private Track loadMeta(String url, String id) throws Exception {
        Track cached = cached(id);
        if (cached != null) {
            return cached;
        }
        UrlUtil.checkPublicHost(url);
        ensureTools();
        ProcessRunner.Result r = runYt(List.of("-J", "--", url), 120);
        if (r.exit() != 0) {
            throw new AudioException(friendly(r.err()));
        }
        JsonObject obj;
        try {
            obj = JsonParser.parseString(r.out()).getAsJsonObject();
        } catch (Exception e) {
            throw new AudioException("The site returned data I could not understand.");
        }
        String fallbackTitle = str(obj, "title");
        if (obj.has("entries") && obj.get("entries").isJsonArray()) {
            JsonArray entries = obj.getAsJsonArray("entries");
            JsonObject first = null;
            for (JsonElement el : entries) {
                if (el != null && el.isJsonObject()) {
                    first = el.getAsJsonObject();
                    break;
                }
            }
            if (first == null) {
                throw new AudioException("That link has no playable audio.");
            }
            obj = first;
        }
        String title = str(obj, "title");
        if (title == null) {
            title = fallbackTitle != null ? fallbackTitle : "Unknown title";
        }
        if (title.length() > 100) {
            title = title.substring(0, 97) + "...";
        }
        String uploader = str(obj, "uploader");
        if (uploader == null) {
            uploader = str(obj, "channel");
        }
        if (uploader == null) {
            uploader = "";
        }
        long duration = 0;
        if (obj.has("duration") && obj.get("duration").isJsonPrimitive()) {
            try {
                duration = (long) obj.get("duration").getAsDouble();
            } catch (Exception ignored) {
                duration = 0;
            }
        }
        long max = plugin.getConfig().getLong("limits.max-duration-seconds", 0);
        if (max > 0 && duration > max) {
            throw new AudioException("That track is longer than the allowed " + UrlUtil.formatDuration(max) + ".");
        }
        Track track = new Track(id, url, title, uploader, duration);
        remember(track);
        return track;
    }

    private void download(Track track, Path finalFile) throws Exception {
        ensureTools();
        Files.createDirectories(cacheDir.resolve("tmp"));
        Path tmp = Files.createTempDirectory(cacheDir.resolve("tmp"), "dl-");
        try {
            long timeout = plugin.getConfig().getLong("limits.download-timeout-seconds", 600);
            ProcessRunner.Result r = runYt(List.of("-f", "bestaudio/best", "-o", tmp.resolve("audio.%(ext)s").toString(),
                    "--", track.url()), timeout);
            if (r.exit() != 0) {
                throw new AudioException(friendly(r.err()));
            }
            Path source = null;
            try (Stream<Path> s = Files.list(tmp)) {
                for (Path p : (Iterable<Path>) s::iterator) {
                    String n = p.getFileName().toString();
                    if (Files.isRegularFile(p) && n.startsWith("audio.") && !n.endsWith(".part") && !n.endsWith(".ytdl")) {
                        source = p;
                        break;
                    }
                }
            }
            if (source == null) {
                throw new AudioException("The download produced no audio file.");
            }
            Path out = tmp.resolve("converted.audio");
            if (!convert(source, out, "libvorbis", "ogg", "-q:a", "4")) {
                Files.deleteIfExists(out);
                if (!convert(source, out, "flac", "flac")) {
                    throw new AudioException("ffmpeg could not convert the audio.");
                }
            }
            Files.move(out, finalFile, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            deleteRecursive(tmp);
        }
    }

    /** 48 kHz mono, which is exactly what voice chat plays. */
    private boolean convert(Path in, Path out, String codec, String format, String... extra) throws Exception {
        List<String> cmd = new ArrayList<>(List.of(tools.ffmpeg().toString(), "-y", "-hide_banner", "-loglevel", "error",
                "-nostdin", "-i", in.toString(), "-vn", "-map_metadata", "-1", "-ac", "1", "-ar", "48000", "-c:a", codec));
        cmd.addAll(List.of(extra));
        cmd.addAll(List.of("-f", format, out.toString()));
        ProcessRunner.Result r = ProcessRunner.run(cmd, 900, null);
        if (r.exit() != 0) {
            plugin.getLogger().fine("ffmpeg (" + codec + ") failed: " + r.err());
            return false;
        }
        return Files.isRegularFile(out) && Files.size(out) > 0;
    }

    private void ensureTools() throws AudioException {
        try {
            tools.ensure().get();
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable c = e.getCause();
            if (c instanceof AudioException ae) {
                throw ae;
            }
            throw new AudioException("Audio tools failed to start: " + (c == null ? e.getMessage() : c.getMessage()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AudioException("Interrupted.");
        }
    }

    private List<String> jsArgs() {
        if (tools.deno() != null && tools.ytDlpBundled()) {
            return List.of("--js-runtimes", "deno:" + tools.deno(), "--remote-components", "ejs:github");
        }
        return List.of();
    }

    private ProcessRunner.Result runYt(List<String> tail, long timeoutSeconds) throws Exception {
        ProcessRunner.Result r = runYtOnce(tail, timeoutSeconds, true);
        if (r.exit() != 0 && !jsArgs().isEmpty()
                && (r.err().contains("no such option") || r.err().contains("unrecognized arguments"))) {
            r = runYtOnce(tail, timeoutSeconds, false);
        }
        return r;
    }

    private ProcessRunner.Result runYtOnce(List<String> tail, long timeoutSeconds, boolean withJs) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add(tools.ytDlp().toString());
        cmd.addAll(List.of("--ignore-config", "--no-playlist", "--playlist-items", "1", "--no-warnings", "--no-progress",
                "--socket-timeout", "30", "--retries", "3", "--ffmpeg-location", tools.ffmpeg().toString()));
        if (!plugin.getConfig().getBoolean("limits.allow-generic-urls", true)) {
            cmd.addAll(List.of("--use-extractors", "default,-generic"));
        }
        if (withJs) {
            cmd.addAll(jsArgs());
        }
        cmd.addAll(plugin.getConfig().getStringList("tools.yt-dlp-extra-args"));
        cmd.addAll(tail);
        try {
            return ProcessRunner.run(cmd, timeoutSeconds, null);
        } catch (IOException e) {
            throw new AudioException("yt-dlp failed to run: " + e.getMessage());
        }
    }

    private static String friendly(String stderr) {
        String line = null;
        String lastNonEmpty = null;
        for (String l : stderr.split("\\R")) {
            String t = l.replaceAll("\u001B\\[[;\\d]*m", "").trim();
            if (t.isEmpty()) {
                continue;
            }
            lastNonEmpty = t;
            if (t.startsWith("ERROR:")) {
                line = t;
            }
        }
        String msg = line != null ? line : lastNonEmpty;
        if (msg == null) {
            return "The download failed for an unknown reason.";
        }
        if (msg.contains("Sign in to confirm") || msg.contains("confirm you")) {
            return "YouTube is asking this server to prove it is not a bot. Try another link (SoundCloud/TikTok links work too).";
        }
        if (msg.contains("Unsupported URL")) {
            return "That site or link type is not supported.";
        }
        msg = msg.replaceFirst("^ERROR:\\s*", "").replaceFirst("^\\[[^\\]]+\\]\\s*", "");
        return msg.length() > 220 ? msg.substring(0, 217) + "..." : msg;
    }

    private static String str(JsonObject o, String key) {
        if (o.has(key) && o.get(key).isJsonPrimitive()) {
            String s = o.get(key).getAsString().trim();
            return s.isEmpty() ? null : s;
        }
        return null;
    }

    private static void deleteRecursive(Path dir) {
        try (Stream<Path> s = Files.walk(dir)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException ignored) {
            // best effort
        }
    }

    // ---------------------------------------------------------------- index

    private synchronized Track cached(String id) {
        ConfigurationSection s = index.getConfigurationSection("tracks." + id);
        if (s == null || s.getString("title") == null) {
            return null;
        }
        return new Track(id, s.getString("url", ""), s.getString("title"), s.getString("uploader", ""), s.getLong("duration", 0));
    }

    private synchronized void remember(Track t) {
        String base = "tracks." + t.id();
        index.set(base + ".url", t.url());
        index.set(base + ".title", t.title());
        index.set(base + ".uploader", t.uploader());
        index.set(base + ".duration", t.duration());
        try {
            index.save(indexFile.toFile());
        } catch (IOException e) {
            plugin.getLogger().warning("Could not save cache index: " + e.getMessage());
        }
    }
}
