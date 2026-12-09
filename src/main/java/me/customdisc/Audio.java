package me.customdisc;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

record Track(String id, String url, String title, String uploader, long duration) {}

final class Audio {
    private static final Gson GSON = new Gson();
    private static final Pattern DURATION = Pattern.compile("Duration:\\s*(\\d+):(\\d+):(\\d+)");

    private final CustomDiscPlugin plugin;
    final Path cache;
    private final Map<String, CompletableFuture<Track>> inflight = new HashMap<>();

    Audio(CustomDiscPlugin plugin) {
        this.plugin = plugin;
        this.cache = plugin.getDataFolder().toPath().resolve("cache");
        try {
            Files.createDirectories(cache);
        } catch (IOException e) {
            plugin.getLogger().warning("Could not create the cache folder: " + e.getMessage());
        }
    }

    CompletableFuture<Track> prepare(String raw) {
        final String url;
        try {
            url = Util.normalizeUrl(raw);
        } catch (AudioException e) {
            return CompletableFuture.failedFuture(e);
        }
        final String id = "t_" + Util.sha1Hex(url).substring(0, 16);
        CompletableFuture<Track> f;
        synchronized (inflight) {
            f = inflight.get(id);
            if (f != null) return f;
            f = CompletableFuture.supplyAsync(() -> {
                try {
                    return doPrepare(id, url);
                } catch (AudioException e) {
                    throw new CompletionException(e);
                }
            }, plugin.io());
            inflight.put(id, f);
        }
        f.whenComplete((r, e) -> {
            synchronized (inflight) {
                inflight.remove(id);
            }
        });
        return f;
    }

    private Track doPrepare(String id, String url) throws AudioException {
        Path ogg = cache.resolve(id + ".ogg");
        Path meta = cache.resolve(id + ".json");
        if (Files.isRegularFile(ogg) && Files.isRegularFile(meta)) {
            try {
                JsonObject o = JsonParser.parseString(Files.readString(meta)).getAsJsonObject();
                Files.setLastModifiedTime(ogg, FileTime.fromMillis(System.currentTimeMillis()));
                return new Track(id, url, str(o, "title", "Custom Disc"), str(o, "uploader", ""), (long) num(o, "duration"));
            } catch (Exception ignored) {
                // cache entry is broken, rebuild it
            }
        }

        Util.checkHost(url);
        try {
            plugin.tools.ensure().get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AudioException("The operation was interrupted.");
        } catch (ExecutionException e) {
            throw new AudioException("Audio tools could not be prepared: " + Util.detail(e));
        }

        long timeout = plugin.getConfig().getLong("limits.download-timeout-seconds", 600);
        Path tmp = cache.resolve("tmp-" + id);
        try {
            // 1) info
            List<String> cmd = plugin.tools.ytdlpBase();
            cmd.add("--skip-download");
            cmd.add("--dump-single-json");
            cmd.add(url);
            Util.Result r = Util.run(cmd, 120, null);
            if (r.exit() != 0) throw new AudioException(classify(r.err()));
            String[] lines = r.out().trim().split("\\R");
            JsonObject info = JsonParser.parseString(lines[lines.length - 1]).getAsJsonObject();
            if ("playlist".equals(str(info, "_type", ""))) {
                throw new AudioException("Playlists are not supported. Use a link to a single track or video.");
            }
            JsonElement live = info.get("is_live");
            if (live != null && !live.isJsonNull() && live.getAsBoolean()) {
                throw new AudioException("Live streams cannot be used.");
            }
            String title = str(info, "title", "Custom Disc");
            String uploader = str(info, "uploader", "");
            long duration = (long) num(info, "duration");
            long max = plugin.getConfig().getLong("limits.max-duration-seconds", 0);
            if (max > 0 && duration > max) {
                throw new AudioException("That track is too long (limit " + (max / 60) + " minutes).");
            }

            // 2) download
            Util.deleteTree(tmp);
            Files.createDirectories(tmp);
            List<String> dl = plugin.tools.ytdlpBase();
            dl.add("-f");
            dl.add("bestaudio/best");
            dl.add("-o");
            dl.add(tmp.resolve("in.%(ext)s").toString());
            dl.add(url);
            Util.Result d = Util.run(dl, timeout, null);
            if (d.exit() != 0) throw new AudioException(classify(d.err()));
            Path in;
            try (Stream<Path> s = Files.list(tmp)) {
                in = s.filter(p -> {
                    String n = p.getFileName().toString();
                    return n.startsWith("in.") && !n.endsWith(".part") && !n.endsWith(".ytdl");
                }).findFirst().orElse(null);
            }
            if (in == null) throw new AudioException("That link contains no audio.");

            // 3) convert to mono ogg (mono is required for positional sound in Minecraft)
            Path out = tmp.resolve("out.ogg");
            List<String> ff = new ArrayList<>(List.of(plugin.tools.ffmpeg, "-y", "-hide_banner", "-loglevel", "error",
                    "-i", in.toString(), "-vn", "-map_metadata", "-1", "-ac", "1", "-ar", "44100",
                    "-c:a", plugin.tools.vorbis));
            if (!"libvorbis".equals(plugin.tools.vorbis)) {
                ff.add("-strict");
                ff.add("-2");
            }
            ff.add("-b:a");
            ff.add("80k");
            ff.add(out.toString());
            Util.Result c = Util.run(ff, timeout, null);
            if (c.exit() != 0 || !Files.isRegularFile(out)) {
                throw new AudioException("Audio conversion failed: " + tail(c.err()));
            }

            if (duration <= 0) {
                Util.Result pr = Util.run(List.of(plugin.tools.ffmpeg, "-hide_banner", "-i", out.toString()), 30, null);
                Matcher m = DURATION.matcher(pr.err());
                if (m.find()) {
                    duration = Long.parseLong(m.group(1)) * 3600 + Long.parseLong(m.group(2)) * 60 + Long.parseLong(m.group(3));
                }
            }

            Files.move(out, ogg, StandardCopyOption.REPLACE_EXISTING);
            JsonObject mo = new JsonObject();
            mo.addProperty("url", url);
            mo.addProperty("title", title);
            mo.addProperty("uploader", uploader);
            mo.addProperty("duration", duration);
            Files.writeString(meta, GSON.toJson(mo));
            return new Track(id, url, title, uploader, duration);
        } catch (IOException e) {
            throw new AudioException("Could not process that link: " + Util.detail(e));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AudioException("The operation was interrupted.");
        } catch (RuntimeException e) {
            throw new AudioException("Could not read that link: " + Util.detail(e));
        } finally {
            Util.deleteTree(tmp);
        }
    }

    private static String classify(String err) {
        String l = err.toLowerCase();
        if (l.contains("sign in to confirm") || l.contains("not a bot")) {
            return "YouTube blocked the server with a bot check. The admin needs to set tools.cookies-file "
                    + "(or a proxy) in config.yml.";
        }
        if (l.contains("private video") || l.contains("video unavailable") || l.contains("has been removed")
                || l.contains("this video is not available")) {
            return "That video/track is private, removed, or unavailable.";
        }
        if (l.contains("age-restricted") || l.contains("confirm your age")) {
            return "That content is age-restricted and needs a cookies file from the admin.";
        }
        if (l.contains("not available in your country") || l.contains("geo")) {
            return "That content is not available in the server's country.";
        }
        if (l.contains("unsupported url")) return "No extractor supports that link.";
        String last = "";
        for (String line : err.split("\\R")) {
            if (line.startsWith("ERROR:")) last = line;
        }
        if (last.isEmpty()) last = tail(err);
        return "Could not read that link: " + (last.length() > 220 ? last.substring(0, 220) : last);
    }

    private static String tail(String s) {
        String[] lines = s.trim().split("\\R");
        String last = lines[lines.length - 1];
        return last.length() > 220 ? last.substring(0, 220) : last;
    }

    private static String str(JsonObject o, String k, String def) {
        JsonElement e = o.get(k);
        return e == null || e.isJsonNull() ? def : e.getAsString();
    }

    private static double num(JsonObject o, String k) {
        JsonElement e = o.get(k);
        return e == null || e.isJsonNull() ? 0 : e.getAsDouble();
    }
}
