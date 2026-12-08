package dev.customdisc.util;

import dev.customdisc.audio.AudioException;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Parses and canonicalises music/video share links. */
public final class UrlUtil {
    private UrlUtil() {}

    public enum Platform {
        YOUTUBE("YouTube"), SOUNDCLOUD("SoundCloud"), TIKTOK("TikTok"), OTHER("Web");
        private final String display;
        Platform(String display) { this.display = display; }
        public String display() { return display; }
    }

    public record ParsedUrl(String canonical, Platform platform, boolean knownHost) {}

    private static final Pattern YT_ID = Pattern.compile("^[A-Za-z0-9_-]{11}$");
    private static final Pattern HAS_SCHEME = Pattern.compile("^[A-Za-z][A-Za-z0-9+.-]*://.*");
    private static final List<String> KNOWN = List.of(
            "bandcamp.com", "vimeo.com", "twitter.com", "x.com", "dailymotion.com", "dai.ly", "mixcloud.com",
            "audiomack.com", "twitch.tv", "facebook.com", "fb.watch", "instagram.com", "reddit.com", "streamable.com",
            "bilibili.com", "nicovideo.jp", "odysee.com", "rumble.com", "archive.org", "audius.co", "vk.com", "ok.ru",
            "bitchute.com", "kick.com", "jamendo.com", "hearthis.at", "radiojavan.com");

    public static ParsedUrl parse(String input, boolean allowAnyHost) throws AudioException {
        if (input == null) throw new AudioException("error.invalid-url");
        String s = input.trim();
        if (s.length() >= 2 && s.startsWith("<") && s.endsWith(">")) s = s.substring(1, s.length() - 1).trim();
        if (s.length() >= 2 && ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'")))) {
            s = s.substring(1, s.length() - 1).trim();
        }
        if (s.isEmpty() || s.length() > 600) throw new AudioException("error.invalid-url");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c)) throw new AudioException("error.invalid-url");
        }
        if (!HAS_SCHEME.matcher(s).matches()) s = "https://" + s;
        URI uri;
        try {
            uri = new URI(s);
        } catch (URISyntaxException e) {
            throw new AudioException("error.invalid-url");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) throw new AudioException("error.invalid-url");
        String host = uri.getHost();
        if (host == null || !host.contains(".")) throw new AudioException("error.invalid-url");
        host = host.toLowerCase(Locale.ROOT);
        if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        String bare = host.startsWith("www.") ? host.substring(4) : host;
        String path = uri.getRawPath() == null ? "" : uri.getRawPath();
        String rawQuery = uri.getRawQuery();

        if (isDomain(bare, "youtube.com") || isDomain(bare, "youtube-nocookie.com") || bare.equals("youtu.be")) {
            return youtube(bare, path, rawQuery);
        }
        if (isDomain(bare, "tiktok.com")) {
            if (path.isEmpty() || path.equals("/")) throw new AudioException("error.invalid-url");
            return new ParsedUrl("https://" + host + stripTrailingSlash(path), Platform.TIKTOK, true);
        }
        if (isDomain(bare, "soundcloud.com")) {
            return soundcloud(bare, path);
        }
        for (String known : KNOWN) {
            if (isDomain(bare, known)) {
                return new ParsedUrl(build(scheme, host, uri.getPort(), path, rawQuery), Platform.OTHER, true);
            }
        }
        if (!allowAnyHost) throw new AudioException("error.unsupported-host", bare);
        return new ParsedUrl(build(scheme, host, uri.getPort(), path, rawQuery), Platform.OTHER, false);
    }

    public static Platform platformOf(String url) {
        try {
            String h = new URI(url).getHost();
            if (h == null) return Platform.OTHER;
            h = h.toLowerCase(Locale.ROOT);
            if (isDomain(h, "youtube.com") || h.equals("youtu.be") || isDomain(h, "youtube-nocookie.com")) return Platform.YOUTUBE;
            if (isDomain(h, "soundcloud.com")) return Platform.SOUNDCLOUD;
            if (isDomain(h, "tiktok.com")) return Platform.TIKTOK;
        } catch (URISyntaxException ignored) {
        }
        return Platform.OTHER;
    }

    private static ParsedUrl youtube(String bare, String path, String rawQuery) throws AudioException {
        Map<String, String> q = query(rawQuery);
        String id = null;
        if (bare.equals("youtu.be")) {
            id = segment(path, 0);
        } else if (stripTrailingSlash(path).equals("/watch")) {
            id = q.get("v");
        } else {
            String first = segment(path, 0);
            if (List.of("shorts", "live", "embed", "v", "e").contains(first)) id = segment(path, 1);
        }
        if (id == null || !YT_ID.matcher(id).matches()) {
            if (q.containsKey("list") || path.startsWith("/playlist")) throw new AudioException("error.playlist");
            throw new AudioException("error.invalid-url");
        }
        return new ParsedUrl("https://www.youtube.com/watch?v=" + id, Platform.YOUTUBE, true);
    }

    private static ParsedUrl soundcloud(String bare, String path) throws AudioException {
        List<String> parts = segments(path);
        if (bare.equals("on.soundcloud.com")) {
            if (parts.size() != 1) throw new AudioException("error.invalid-url");
            return new ParsedUrl("https://on.soundcloud.com/" + parts.get(0), Platform.SOUNDCLOUD, true);
        }
        if (parts.size() < 2) throw new AudioException("error.playlist");
        if (parts.contains("sets") || List.of("likes", "reposts", "albums", "tracks", "popular-tracks", "following", "followers")
                .contains(parts.get(1))) {
            throw new AudioException("error.playlist");
        }
        return new ParsedUrl("https://soundcloud.com/" + String.join("/", parts), Platform.SOUNDCLOUD, true);
    }

    private static String build(String scheme, String host, int port, String path, String rawQuery) {
        StringBuilder sb = new StringBuilder(scheme).append("://").append(host);
        if (port != -1 && !((scheme.equals("https") && port == 443) || (scheme.equals("http") && port == 80))) {
            sb.append(':').append(port);
        }
        sb.append(path);
        if (rawQuery != null && !rawQuery.isEmpty()) sb.append('?').append(rawQuery);
        return sb.toString();
    }

    private static boolean isDomain(String host, String domain) {
        return host.equals(domain) || host.endsWith("." + domain);
    }

    private static String stripTrailingSlash(String p) {
        return p.length() > 1 && p.endsWith("/") ? p.substring(0, p.length() - 1) : p;
    }

    private static List<String> segments(String path) {
        List<String> out = new ArrayList<>();
        for (String s : path.split("/")) if (!s.isEmpty()) out.add(s);
        return out;
    }

    private static String segment(String path, int n) {
        List<String> parts = segments(path);
        return n < parts.size() ? parts.get(n) : "";
    }

    private static Map<String, String> query(String rawQuery) {
        Map<String, String> map = new HashMap<>();
        if (rawQuery == null) return map;
        for (String pair : rawQuery.split("&")) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            String k = eq < 0 ? pair : pair.substring(0, eq);
            String v = eq < 0 ? "" : pair.substring(eq + 1);
            try {
                map.putIfAbsent(URLDecoder.decode(k, StandardCharsets.UTF_8), URLDecoder.decode(v, StandardCharsets.UTF_8));
            } catch (IllegalArgumentException ignored) {
            }
        }
        return map;
    }
}
