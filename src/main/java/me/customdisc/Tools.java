package me.customdisc;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

final class Tools {
    private static final String YT = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/";
    private static final String BTBN = "https://github.com/BtbN/FFmpeg-Builds/releases/latest/download/";
    private static final String DENO = "https://github.com/denoland/deno/releases/latest/download/";

    private final CustomDiscPlugin plugin;
    private final Path bin;
    private CompletableFuture<Void> ready;

    volatile String ytdlp;
    volatile String ffmpeg;
    volatile String deno;
    volatile String vorbis = "libvorbis";

    Tools(CustomDiscPlugin plugin) {
        this.plugin = plugin;
        this.bin = plugin.getDataFolder().toPath().resolve("bin");
    }

    synchronized CompletableFuture<Void> ensure() {
        if (ready == null || (ready.isDone() && ready.isCompletedExceptionally())) {
            ready = CompletableFuture.runAsync(() -> {
                try {
                    setup();
                } catch (Exception e) {
                    throw new CompletionException(e);
                }
            }, plugin.io());
        }
        return ready;
    }

    synchronized void reset() {
        ready = null;
    }

    private void setup() throws Exception {
        Files.createDirectories(bin);
        ytdlp = resolveYtdlp();
        ffmpeg = resolveFfmpeg();
        vorbis = detectVorbis();
        try {
            deno = resolveDeno();
        } catch (Exception e) {
            deno = null;
            plugin.getLogger().warning("deno is unavailable, some YouTube videos may fail: " + e.getMessage());
        }
        plugin.getLogger().info("Audio tools ready (yt-dlp, ffmpeg" + (deno != null ? ", deno" : "") + ").");
    }

    /** Base yt-dlp command with all the anti-bot-check options. Returns a fresh mutable list. */
    List<String> ytdlpBase() {
        List<String> c = new ArrayList<>();
        c.add(ytdlp);
        c.addAll(List.of("--ignore-config", "--no-playlist", "--no-warnings", "--no-progress",
                "--socket-timeout", "20", "--retries", "3"));
        if (ffmpeg != null && Path.of(ffmpeg).isAbsolute()) {
            c.add("--ffmpeg-location");
            c.add(ffmpeg);
        }
        if (deno != null) {
            c.add("--js-runtimes");
            c.add("deno:" + deno);
            c.add("--remote-components");
            c.add("ejs:github");
        }
        String cookies = plugin.getConfig().getString("tools.cookies-file", "");
        if (cookies != null && !cookies.isBlank() && Files.isRegularFile(Path.of(cookies))) {
            c.add("--cookies");
            c.add(cookies);
        }
        c.addAll(plugin.getConfig().getStringList("tools.extra-args"));
        return c;
    }

    // ---------------------------------------------------------------- platform

    private static boolean win() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    private static boolean mac() {
        return System.getProperty("os.name", "").toLowerCase().contains("mac");
    }

    private static boolean arm() {
        String a = System.getProperty("os.arch", "").toLowerCase();
        return a.contains("aarch64") || a.contains("arm64");
    }

    private static String exe(String name) {
        return win() ? name + ".exe" : name;
    }

    private static boolean works(String cmd) {
        try {
            return Util.run(List.of(cmd, "--version"), 20, null).exit() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    // ---------------------------------------------------------------- yt-dlp

    private String resolveYtdlp() throws Exception {
        String cfg = plugin.getConfig().getString("tools.yt-dlp", "auto");
        if (!cfg.equalsIgnoreCase("auto")) return cfg;
        Path p = bin.resolve(exe("yt-dlp"));
        if (!Files.exists(p)) {
            String asset = win() ? "yt-dlp.exe" : mac() ? "yt-dlp_macos" : arm() ? "yt-dlp_linux_aarch64" : "yt-dlp_linux";
            try {
                download(YT + asset, p);
                p.toFile().setExecutable(true);
            } catch (Exception e) {
                if (works("yt-dlp")) return "yt-dlp";
                throw new AudioException("Could not download yt-dlp: " + Util.detail(e));
            }
        } else {
            int days = plugin.getConfig().getInt("tools.update-interval-days", 1);
            long age = System.currentTimeMillis() - Files.getLastModifiedTime(p).toMillis();
            if (days > 0 && age > days * 86_400_000L) {
                try {
                    Util.run(List.of(p.toString(), "-U"), 180, null);
                } catch (Exception ignored) {
                }
                Files.setLastModifiedTime(p, FileTime.fromMillis(System.currentTimeMillis()));
            }
        }
        return p.toString();
    }

    // ---------------------------------------------------------------- ffmpeg

    private String resolveFfmpeg() throws Exception {
        String cfg = plugin.getConfig().getString("tools.ffmpeg", "auto");
        if (!cfg.equalsIgnoreCase("auto")) return cfg;
        Path p = bin.resolve(exe("ffmpeg"));
        if (Files.exists(p)) return p.toString();
        if (works("ffmpeg")) return "ffmpeg";
        if (mac()) throw new AudioException("Install ffmpeg (brew install ffmpeg) and restart.");
        String asset = win() ? "ffmpeg-master-latest-win64-gpl.zip"
                : arm() ? "ffmpeg-master-latest-linuxarm64-gpl.tar.xz"
                : "ffmpeg-master-latest-linux64-gpl.tar.xz";
        plugin.getLogger().info("Downloading ffmpeg (one time, about 100 MB)...");
        fetchFromArchive(BTBN + asset, asset, "ffmpeg", p);
        return p.toString();
    }

    private String detectVorbis() throws Exception {
        Util.Result r = Util.run(List.of(ffmpeg, "-hide_banner", "-encoders"), 30, null);
        return r.out().contains("libvorbis") ? "libvorbis" : "vorbis";
    }

    // ---------------------------------------------------------------- deno

    private String resolveDeno() throws Exception {
        String cfg = plugin.getConfig().getString("tools.deno", "auto");
        if (cfg.equalsIgnoreCase("off")) return null;
        if (!cfg.equalsIgnoreCase("auto")) return cfg;
        Path p = bin.resolve(exe("deno"));
        if (Files.exists(p)) return p.toString();
        if (works("deno")) return "deno";
        String asset = win() ? "deno-x86_64-pc-windows-msvc.zip"
                : mac() ? (arm() ? "deno-aarch64-apple-darwin.zip" : "deno-x86_64-apple-darwin.zip")
                : arm() ? "deno-aarch64-unknown-linux-gnu.zip" : "deno-x86_64-unknown-linux-gnu.zip";
        fetchFromArchive(DENO + asset, asset, "deno", p);
        return p.toString();
    }

    // ---------------------------------------------------------------- helpers

    private void fetchFromArchive(String url, String asset, String exeName, Path dest) throws Exception {
        Path arc = bin.resolve(asset);
        Path tmp = bin.resolve("extract-" + exeName);
        try {
            Util.deleteTree(tmp);
            Files.createDirectories(tmp);
            download(url, arc);
            if (asset.endsWith(".zip")) {
                unzip(arc, tmp);
            } else {
                Util.Result r = Util.run(List.of("tar", "-xJf", arc.toString(), "-C", tmp.toString()), 900, null);
                if (r.exit() != 0) {
                    throw new AudioException("Could not unpack " + asset + " (the server needs 'tar' and 'xz'). "
                            + "Install ffmpeg manually instead (apt install ffmpeg). " + r.err().trim());
                }
            }
            Path found;
            try (Stream<Path> s = Files.walk(tmp)) {
                found = s.filter(f -> Files.isRegularFile(f) && f.getFileName().toString().equals(exe(exeName)))
                        .findFirst().orElse(null);
            }
            if (found == null) throw new AudioException(exeName + " was not found inside " + asset);
            Files.move(found, dest, StandardCopyOption.REPLACE_EXISTING);
            dest.toFile().setExecutable(true);
        } finally {
            Util.deleteTree(tmp);
            Files.deleteIfExists(arc);
        }
    }

    private static void unzip(Path zip, Path target) throws IOException {
        Path root = target.toAbsolutePath().normalize();
        try (InputStream in = Files.newInputStream(zip); ZipInputStream z = new ZipInputStream(in)) {
            ZipEntry e;
            while ((e = z.getNextEntry()) != null) {
                Path out = root.resolve(e.getName()).normalize();
                if (!out.startsWith(root)) continue;
                if (e.isDirectory()) {
                    Files.createDirectories(out);
                } else {
                    Files.createDirectories(out.getParent());
                    Files.copy(z, out, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private static void download(String url, Path dest) throws Exception {
        HttpClient client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.ALWAYS)
                .connectTimeout(Duration.ofSeconds(20))
                .build();
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMinutes(15))
                .header("User-Agent", "CustomDisc")
                .GET().build();
        Path part = dest.resolveSibling(dest.getFileName() + ".part");
        HttpResponse<Path> resp = client.send(req, HttpResponse.BodyHandlers.ofFile(part));
        if (resp.statusCode() / 100 != 2) {
            Files.deleteIfExists(part);
            throw new IOException("HTTP " + resp.statusCode() + " from " + url);
        }
        Files.move(part, dest, StandardCopyOption.REPLACE_EXISTING);
    }
}
