package me.customdisc;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream;
import org.bukkit.configuration.file.FileConfiguration;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Predicate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Finds or downloads yt-dlp, ffmpeg and deno so nothing has to be installed on the server.
 * Downloaded copies live in plugins/customdisc/bin.
 */
public final class ToolManager {

    private static final String YTDLP_BASE = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/";
    private static final String FFMPEG_BASE = "https://github.com/yt-dlp/FFmpeg-Builds/releases/download/latest/";
    private static final String DENO_BASE = "https://github.com/denoland/deno/releases/latest/download/";

    private interface Downloader {
        void download(Path target) throws Exception;
    }

    private final CustomDiscPlugin plugin;
    private final Path binDir;
    private final ExecutorService exec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "customdisc-tools");
        t.setDaemon(true);
        return t;
    });

    private volatile Path ytDlp;
    private volatile Path ffmpeg;
    private volatile Path deno;
    private volatile boolean ytDlpBundled;
    private volatile long failedAt;
    private CompletableFuture<Void> ready;

    public ToolManager(CustomDiscPlugin plugin) {
        this.plugin = plugin;
        this.binDir = plugin.getDataFolder().toPath().resolve("bin");
    }

    public Path ytDlp() {
        return ytDlp;
    }

    public Path ffmpeg() {
        return ffmpeg;
    }

    public Path deno() {
        return deno;
    }

    public boolean ytDlpBundled() {
        return ytDlpBundled;
    }

    public String describe() {
        if (ytDlp == null || ffmpeg == null) {
            return "not set up yet (downloads automatically on first use)";
        }
        return "yt-dlp " + (ytDlpBundled ? "(bundled)" : "(" + ytDlp + ")")
                + ", ffmpeg (" + ffmpeg + ")"
                + ", deno " + (deno == null ? "off" : "ok");
    }

    /** Idempotent. Completes once the tools are ready, or fails with an AudioException message. */
    public synchronized CompletableFuture<Void> ensure() {
        if (ready != null) {
            if (!ready.isCompletedExceptionally()) {
                return ready;
            }
            if (System.currentTimeMillis() - failedAt < 30_000) {
                return ready;
            }
        }
        CompletableFuture<Void> f = new CompletableFuture<>();
        ready = f;
        exec.execute(() -> {
            try {
                setup();
                f.complete(null);
            } catch (Throwable t) {
                failedAt = System.currentTimeMillis();
                f.completeExceptionally(t);
            }
        });
        return f;
    }

    public void shutdown() {
        exec.shutdownNow();
    }

    private void setup() throws Exception {
        Files.createDirectories(binDir);
        FileConfiguration c = plugin.getConfig();

        Path y = resolve("yt-dlp", c.getString("tools.yt-dlp", "auto"), "--version", this::downloadYtDlp);
        if (y == null) {
            throw new AudioException("yt-dlp could not be downloaded or found. Check that the server can reach github.com, "
                    + "or set tools.yt-dlp in config.yml to a working path.");
        }
        Path f = resolve("ffmpeg", c.getString("tools.ffmpeg", "auto"), "-version", this::downloadFfmpeg);
        if (f == null) {
            throw new AudioException("ffmpeg could not be downloaded or found. Check that the server can reach github.com, "
                    + "or set tools.ffmpeg in config.yml to a working path.");
        }
        Path d = null;
        String denoCfg = c.getString("tools.deno", "auto");
        if (!"off".equalsIgnoreCase(denoCfg)) {
            try {
                d = resolve("deno", denoCfg, "--version", this::downloadDeno);
            } catch (Exception e) {
                plugin.getLogger().warning("deno unavailable (YouTube may still work): " + e.getMessage());
            }
        }
        ytDlp = y;
        ffmpeg = f;
        deno = d;
        ytDlpBundled = y.startsWith(binDir);
        if (ytDlpBundled) {
            maybeUpdateYtDlp();
        }
        plugin.getLogger().info("Audio tools ready: " + describe());
    }

    private Path resolve(String name, String configured, String versionArg, Downloader dl) throws AudioException {
        Path bundled = binDir.resolve(exe(name));
        if (configured == null || configured.isBlank() || configured.equalsIgnoreCase("auto")) {
            if (works(bundled.toString(), versionArg)) {
                return bundled;
            }
            plugin.getLogger().info("Downloading " + name + " (one time)...");
            try {
                dl.download(bundled);
            } catch (Exception e) {
                plugin.getLogger().warning("Could not download " + name + ": " + e.getMessage());
            }
            if (works(bundled.toString(), versionArg)) {
                return bundled;
            }
            if (works(name, versionArg)) {
                return Path.of(name);
            }
            return null;
        }
        if (works(configured, versionArg)) {
            return Path.of(configured);
        }
        throw new AudioException("tools." + name + " is set to \"" + configured
                + "\" but that program does not run. Set it to \"auto\" to let the plugin download it.");
    }

    private boolean works(String command, String arg) {
        try {
            return ProcessRunner.run(List.of(command, arg), 90, null).exit() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private void maybeUpdateYtDlp() {
        long days = plugin.getConfig().getLong("tools.update-interval-days", 3);
        if (days <= 0) {
            return;
        }
        File file = ytDlp.toFile();
        if (System.currentTimeMillis() - file.lastModified() < days * 86_400_000L) {
            return;
        }
        try {
            ProcessRunner.run(List.of(ytDlp.toString(), "-U"), 180, null);
        } catch (Exception ignored) {
            // keep the existing copy
        }
        file.setLastModified(System.currentTimeMillis());
    }

    // ---------------------------------------------------------------- downloads

    private static String os() {
        String n = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (n.contains("win")) {
            return "windows";
        }
        if (n.contains("mac") || n.contains("darwin")) {
            return "mac";
        }
        return "linux";
    }

    private static boolean arm() {
        String a = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        return a.contains("aarch64") || a.contains("arm64");
    }

    private static String exe(String name) {
        return os().equals("windows") ? name + ".exe" : name;
    }

    private void downloadYtDlp(Path target) throws Exception {
        String asset = switch (os()) {
            case "windows" -> "yt-dlp.exe";
            case "mac" -> "yt-dlp_macos";
            default -> arm() ? "yt-dlp_linux_aarch64" : "yt-dlp_linux";
        };
        download(YTDLP_BASE + asset, target);
        target.toFile().setExecutable(true, false);
    }

    private void downloadFfmpeg(Path target) throws Exception {
        String os = os();
        if (os.equals("mac")) {
            throw new IOException("no bundled ffmpeg for macOS; install ffmpeg and set tools.ffmpeg");
        }
        Path archive = binDir.resolve("ffmpeg-download.tmp");
        try {
            if (os.equals("windows")) {
                download(FFMPEG_BASE + "ffmpeg-master-latest-win64-gpl.zip", archive);
                extractZip(archive, n -> n.endsWith("/bin/ffmpeg.exe"), target);
            } else {
                String asset = arm() ? "ffmpeg-master-latest-linuxarm64-gpl.tar.xz" : "ffmpeg-master-latest-linux64-gpl.tar.xz";
                download(FFMPEG_BASE + asset, archive);
                extractTarXz(archive, n -> n.endsWith("/bin/ffmpeg"), target);
            }
        } finally {
            Files.deleteIfExists(archive);
        }
        target.toFile().setExecutable(true, false);
    }

    private void downloadDeno(Path target) throws Exception {
        String asset = switch (os()) {
            case "windows" -> "deno-x86_64-pc-windows-msvc.zip";
            case "mac" -> arm() ? "deno-aarch64-apple-darwin.zip" : "deno-x86_64-apple-darwin.zip";
            default -> arm() ? "deno-aarch64-unknown-linux-gnu.zip" : "deno-x86_64-unknown-linux-gnu.zip";
        };
        Path archive = binDir.resolve("deno-download.tmp");
        try {
            download(DENO_BASE + asset, archive);
            String wanted = exe("deno");
            extractZip(archive, n -> n.equals(wanted) || n.endsWith("/" + wanted), target);
        } finally {
            Files.deleteIfExists(archive);
        }
        target.toFile().setExecutable(true, false);
    }

    private void download(String url, Path target) throws IOException, InterruptedException {
        HttpClient client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.ALWAYS)
                .connectTimeout(Duration.ofSeconds(20))
                .build();
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .header("User-Agent", "customdisc-plugin")
                .timeout(Duration.ofMinutes(10))
                .GET()
                .build();
        Path part = target.resolveSibling(target.getFileName() + ".part");
        HttpResponse<Path> response = client.send(request, HttpResponse.BodyHandlers.ofFile(part,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING));
        if (response.statusCode() != 200) {
            Files.deleteIfExists(part);
            throw new IOException("HTTP " + response.statusCode() + " for " + url);
        }
        Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
    }

    private void extractZip(Path zip, Predicate<String> match, Path out) throws IOException {
        try (InputStream in = Files.newInputStream(zip); ZipInputStream zis = new ZipInputStream(in)) {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                if (!e.isDirectory() && match.test(e.getName())) {
                    Files.copy(zis, out, StandardCopyOption.REPLACE_EXISTING);
                    return;
                }
            }
        }
        throw new IOException("expected program not found inside " + zip.getFileName());
    }

    private void extractTarXz(Path archive, Predicate<String> match, Path out) throws IOException {
        try (InputStream in = new BufferedInputStream(Files.newInputStream(archive));
             XZCompressorInputStream xz = new XZCompressorInputStream(in);
             TarArchiveInputStream tar = new TarArchiveInputStream(xz)) {
            TarArchiveEntry e;
            while ((e = tar.getNextEntry()) != null) {
                if (!e.isDirectory() && match.test(e.getName())) {
                    Files.copy(tar, out, StandardCopyOption.REPLACE_EXISTING);
                    return;
                }
            }
        }
        throw new IOException("expected program not found inside " + archive.getFileName());
    }
}
