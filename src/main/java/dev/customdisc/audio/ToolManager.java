package dev.customdisc.audio;

import dev.customdisc.CustomDiscPlugin;
import org.bukkit.configuration.file.FileConfiguration;
import org.tukaani.xz.XZInputStream;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Finds, downloads and updates yt-dlp, ffmpeg (and optionally Deno) so that nothing has to be pre-installed.
 * Everything lives in plugins/CustomDisc/tools.
 */
public final class ToolManager {
    private static final String YTDLP_BASE = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/";
    private static final String FFMPEG_BASE = "https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/";
    private static final String DENO_BASE = "https://github.com/denoland/deno/releases/latest/download/";

    private final CustomDiscPlugin plugin;
    private final Path toolsDir;
    private final Path tmpDir;
    private final Object lock = new Object();
    private final HttpClient http = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.ALWAYS)
            .connectTimeout(Duration.ofSeconds(20))
            .build();
    private volatile Path ytdlp;
    private volatile Path ffmpeg;
    private volatile boolean denoTried;
    private volatile long lastForcedUpdate;

    public ToolManager(CustomDiscPlugin plugin) {
        this.plugin = plugin;
        this.toolsDir = plugin.getDataFolder().toPath().toAbsolutePath().normalize().resolve("tools");
        this.tmpDir = toolsDir.resolve("tmp");
        try {
            Files.createDirectories(tmpDir);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot create " + tmpDir, e);
        }
    }

    public Path toolsDir() { return toolsDir; }

    /** Environment for child processes: tools dir first on PATH (so yt-dlp finds ffmpeg/deno), private TMPDIR. */
    public Map<String, String> environment() {
        Map<String, String> env = new HashMap<>();
        String old = System.getenv("PATH");
        env.put("PATH", toolsDir.toAbsolutePath() + (old == null ? "" : File.pathSeparator + old));
        env.put("TMPDIR", tmpDir.toAbsolutePath().toString());
        env.put("PYTHONIOENCODING", "utf-8");
        env.put("PYTHONUTF8", "1");
        return env;
    }

    public Path ytdlp() throws AudioException {
        ensureInstalled();
        return ytdlp;
    }

    public Path ffmpeg() throws AudioException {
        ensureInstalled();
        return ffmpeg;
    }

    public void ensureInstalled() throws AudioException {
        if (ytdlp != null && ffmpeg != null) return;
        synchronized (lock) {
            if (ytdlp == null) ytdlp = installYtDlp();
            if (ffmpeg == null) ffmpeg = installFfmpeg();
            installDenoQuietly();
        }
    }

    /** Re-downloads yt-dlp (rate limited to once per hour). Returns true if a new binary was installed. */
    public boolean forceUpdateYtDlp() {
        synchronized (lock) {
            if (!plugin.getConfig().getString("tools.ytdlp-path", "").isBlank()) return false;
            if (System.currentTimeMillis() - lastForcedUpdate < 3_600_000L) return false;
            lastForcedUpdate = System.currentTimeMillis();
            Path target = toolsDir.resolve(isWindows() ? "yt-dlp.exe" : "yt-dlp");
            try {
                plugin.getLogger().info("Updating yt-dlp...");
                download(YTDLP_BASE + ytdlpAsset(), target);
                makeExecutable(target);
                return true;
            } catch (IOException e) {
                plugin.getLogger().warning("yt-dlp update failed: " + e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return false;
        }
    }

    // ------------------------------------------------------------------ yt-dlp

    private Path installYtDlp() throws AudioException {
        FileConfiguration cfg = plugin.getConfig();
        String custom = cfg.getString("tools.ytdlp-path", "").trim();
        if (!custom.isEmpty()) {
            Path p = Path.of(custom).toAbsolutePath();
            if (!Files.isRegularFile(p)) throw new AudioException("error.tools-failed", "tools.ytdlp-path does not exist: " + custom);
            return p;
        }
        Path target = toolsDir.resolve(isWindows() ? "yt-dlp.exe" : "yt-dlp");
        try {
            if (!Files.isRegularFile(target)) {
                if (!cfg.getBoolean("tools.auto-download", true)) {
                    throw new AudioException("error.tools-failed", "yt-dlp is missing and tools.auto-download is false");
                }
                plugin.getLogger().info("Downloading yt-dlp (first run)...");
                download(YTDLP_BASE + ytdlpAsset(), target);
            } else {
                int days = cfg.getInt("tools.update-ytdlp-days", 3);
                long age = Duration.between(Files.getLastModifiedTime(target).toInstant(), Instant.now()).toDays();
                if (days > 0 && age >= days && cfg.getBoolean("tools.auto-download", true)) {
                    try {
                        plugin.getLogger().info("Updating yt-dlp (" + age + " days old)...");
                        download(YTDLP_BASE + ytdlpAsset(), target);
                    } catch (IOException e) {
                        plugin.getLogger().warning("yt-dlp update failed, keeping old copy: " + e.getMessage());
                    }
                }
            }
            makeExecutable(target);
            return target;
        } catch (IOException e) {
            throw new AudioException("error.tools-failed", "yt-dlp: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AudioException("error.timeout");
        }
    }

    private static String ytdlpAsset() {
        if (isWindows()) return "yt-dlp.exe";
        if (isMac()) return "yt-dlp_macos";
        return isArm() ? "yt-dlp_linux_aarch64" : "yt-dlp_linux";
    }

    // ------------------------------------------------------------------ ffmpeg

    private Path installFfmpeg() throws AudioException {
        FileConfiguration cfg = plugin.getConfig();
        String custom = cfg.getString("tools.ffmpeg-path", "").trim();
        if (!custom.isEmpty()) {
            Path p = Path.of(custom).toAbsolutePath();
            if (!Files.isRegularFile(p)) throw new AudioException("error.tools-failed", "tools.ffmpeg-path does not exist: " + custom);
            return p;
        }
        Path managed = toolsDir.resolve(isWindows() ? "ffmpeg.exe" : "ffmpeg");
        try {
            if (Files.isRegularFile(managed) && canEncodeVorbis(managed)) return managed;
            Path system = findOnPath("ffmpeg");
            if (system != null && canEncodeVorbis(system)) {
                plugin.getLogger().info("Using system ffmpeg at " + system);
                return system;
            }
            if (!cfg.getBoolean("tools.auto-download", true)) {
                throw new AudioException("error.tools-failed", "ffmpeg with libvorbis not found and tools.auto-download is false");
            }
            String asset = ffmpegAsset();
            if (asset == null) throw new AudioException("error.ffmpeg-unsupported");
            Path archive = tmpDir.resolve(asset);
            plugin.getLogger().info("Downloading ffmpeg (first run, ~100 MB)...");
            download(FFMPEG_BASE + asset, archive);
            plugin.getLogger().info("Extracting ffmpeg...");
            if (asset.endsWith(".zip")) {
                extractZipEntry(archive, n -> n.endsWith("/bin/ffmpeg.exe"), managed);
            } else {
                extractTarXzEntry(archive, "/bin/ffmpeg", managed);
            }
            Files.deleteIfExists(archive);
            makeExecutable(managed);
            if (!canEncodeVorbis(managed)) {
                throw new AudioException("error.tools-failed", "downloaded ffmpeg cannot encode Vorbis");
            }
            return managed;
        } catch (IOException e) {
            throw new AudioException("error.tools-failed", "ffmpeg: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AudioException("error.timeout");
        }
    }

    private static String ffmpegAsset() {
        if (isWindows()) return isArm() ? null : "ffmpeg-master-latest-win64-gpl.zip";
        if (isMac()) return null;
        return isArm() ? "ffmpeg-master-latest-linuxarm64-gpl.tar.xz" : "ffmpeg-master-latest-linux64-gpl.tar.xz";
    }

    private volatile String vorbisEncoder = "libvorbis";

    /** "libvorbis" (preferred) or ffmpeg's built-in experimental "vorbis" encoder. */
    public String vorbisEncoder() { return vorbisEncoder; }

    private boolean canEncodeVorbis(Path exe) throws InterruptedException {
        try {
            ProcessRunner.Result r = ProcessRunner.run(List.of(exe.toString(), "-hide_banner", "-encoders"), toolsDir,
                    environment(), Duration.ofSeconds(30));
            if (r.exitCode() != 0) {
                plugin.getLogger().warning("ffmpeg at " + exe + " exited with code " + r.exitCode() + ": "
                        + abbreviate(r.stderr().isBlank() ? r.stdout() : r.stderr()));
                return false;
            }
            if (r.stdout().contains("libvorbis")) {
                vorbisEncoder = "libvorbis";
                return true;
            }
            if (r.stdout().matches("(?s).*\\bvorbis\\b.*")) {
                plugin.getLogger().warning("ffmpeg at " + exe + " has no libvorbis; using the built-in (lower quality) vorbis encoder.");
                vorbisEncoder = "vorbis";
                return true;
            }
            plugin.getLogger().warning("ffmpeg at " + exe + " runs but has no Vorbis encoder.");
            return false;
        } catch (IOException e) {
            plugin.getLogger().warning("Could not run ffmpeg at " + exe + ": " + e.getMessage()
                    + " (is the plugins folder mounted noexec, or is this a musl/Alpine system or the wrong CPU architecture?"
                    + " Install ffmpeg via your package manager or set tools.ffmpeg-path.)");
            return false;
        }
    }

    private static String abbreviate(String s) {
        String t = s.trim();
        return t.length() > 300 ? t.substring(0, 300) + "..." : t;
    }

    // ------------------------------------------------------------------ Deno (JS runtime for YouTube)

    private void installDenoQuietly() {
        if (denoTried) return;
        denoTried = true;
        FileConfiguration cfg = plugin.getConfig();
        if (!cfg.getBoolean("tools.install-deno", true) || !cfg.getBoolean("tools.auto-download", true)) return;
        Path target = toolsDir.resolve(isWindows() ? "deno.exe" : "deno");
        if (Files.isRegularFile(target) || findOnPath("deno") != null) return;
        String asset = denoAsset();
        if (asset == null) return;
        try {
            Path zip = tmpDir.resolve(asset);
            plugin.getLogger().info("Downloading Deno (JavaScript runtime used by yt-dlp for YouTube)...");
            download(DENO_BASE + asset, zip);
            String want = isWindows() ? "deno.exe" : "deno";
            extractZipEntry(zip, n -> n.equals(want), target);
            Files.deleteIfExists(zip);
            makeExecutable(target);
        } catch (IOException e) {
            plugin.getLogger().warning("Could not install Deno (YouTube may still work): " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String denoAsset() {
        if (isWindows()) return isArm() ? null : "deno-x86_64-pc-windows-msvc.zip";
        if (isMac()) return isArm() ? "deno-aarch64-apple-darwin.zip" : "deno-x86_64-apple-darwin.zip";
        return isArm() ? "deno-aarch64-unknown-linux-gnu.zip" : "deno-x86_64-unknown-linux-gnu.zip";
    }

    // ------------------------------------------------------------------ helpers

    private void download(String url, Path target) throws IOException, InterruptedException {
        Files.createDirectories(target.getParent());
        Path part = target.resolveSibling(target.getFileName() + ".download");
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMinutes(15))
                .header("User-Agent", "CustomDisc/1.0")
                .GET().build();
        HttpResponse<Path> resp = http.send(req, HttpResponse.BodyHandlers.ofFile(part));
        if (resp.statusCode() / 100 != 2) {
            Files.deleteIfExists(part);
            throw new IOException("HTTP " + resp.statusCode() + " for " + url);
        }
        Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
    }

    private static void extractZipEntry(Path zip, Predicate<String> match, Path out) throws IOException {
        try (ZipInputStream zin = new ZipInputStream(new BufferedInputStream(Files.newInputStream(zip)))) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                if (!e.isDirectory() && match.test(e.getName())) {
                    Files.copy(zin, out, StandardCopyOption.REPLACE_EXISTING);
                    return;
                }
            }
        }
        throw new IOException("expected file not found inside " + zip.getFileName());
    }

    /** Minimal tar reader: pulls a single regular file whose name ends with the given suffix out of a .tar.xz. */
    private static void extractTarXzEntry(Path archive, String suffix, Path out) throws IOException {
        try (InputStream in = new XZInputStream(new BufferedInputStream(Files.newInputStream(archive), 1 << 16))) {
            byte[] header = new byte[512];
            String longName = null;
            while (true) {
                int r = in.readNBytes(header, 0, 512);
                if (r < 512) break;
                boolean zero = true;
                for (byte b : header) {
                    if (b != 0) { zero = false; break; }
                }
                if (zero) break;
                String name = cString(header, 0, 100);
                boolean ustar = "ustar".equals(cString(header, 257, 5)) && header[262] == 0;
                if (ustar) {
                    String prefix = cString(header, 345, 155);
                    if (!prefix.isEmpty()) name = prefix + "/" + name;
                }
                if (longName != null) {
                    name = longName;
                    longName = null;
                }
                String sizeStr = cString(header, 124, 12).trim();
                long size = sizeStr.isEmpty() ? 0 : Long.parseLong(sizeStr, 8);
                long padded = (size + 511) / 512 * 512;
                char type = (char) header[156];
                if (type == 'L') {
                    byte[] data = in.readNBytes((int) size);
                    longName = cString(data, 0, data.length);
                    skipFully(in, padded - size);
                    continue;
                }
                if ((type == '0' || type == 0) && name.endsWith(suffix)) {
                    try (var os = Files.newOutputStream(out)) {
                        byte[] buf = new byte[1 << 16];
                        long left = size;
                        while (left > 0) {
                            int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                            if (n < 0) throw new EOFException();
                            os.write(buf, 0, n);
                            left -= n;
                        }
                    }
                    return;
                }
                skipFully(in, padded);
            }
        }
        throw new IOException("ffmpeg binary not found in archive");
    }

    private static String cString(byte[] b, int off, int len) {
        int end = off;
        int max = Math.min(b.length, off + len);
        while (end < max && b[end] != 0) end++;
        return new String(b, off, end - off, StandardCharsets.UTF_8);
    }

    private static void skipFully(InputStream in, long n) throws IOException {
        byte[] buf = new byte[1 << 16];
        while (n > 0) {
            int r = in.read(buf, 0, (int) Math.min(buf.length, n));
            if (r < 0) throw new EOFException();
            n -= r;
        }
    }

    private static Path findOnPath(String name) {
        String path = System.getenv("PATH");
        if (path == null) return null;
        String exe = isWindows() ? name + ".exe" : name;
        for (String dir : path.split(File.pathSeparator)) {
            if (dir.isBlank()) continue;
            try {
                Path p = Path.of(dir.trim()).resolve(exe);
                if (Files.isRegularFile(p) && Files.isExecutable(p)) return p;
            } catch (InvalidPathException ignored) {
            }
        }
        return null;
    }

    private static void makeExecutable(Path p) {
        //noinspection ResultOfMethodCallIgnored
        p.toFile().setExecutable(true, false);
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private static boolean isMac() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        return os.contains("mac") || os.contains("darwin");
    }

    private static boolean isArm() {
        String a = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        return a.contains("aarch64") || a.contains("arm64");
    }
}
