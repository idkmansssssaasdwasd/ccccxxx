package me.customdisc;

import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.regex.Pattern;

/** Link parsing and normalisation. */
public final class UrlUtil {

    private static final Pattern YT_ID = Pattern.compile("[A-Za-z0-9_-]{11}");
    private static final Pattern HAS_SCHEME = Pattern.compile("(?i)^[a-z][a-z0-9+.-]*://.*");

    private UrlUtil() {
    }

    /**
     * Normalises user input into a link yt-dlp can use. All YouTube forms (watch, youtu.be, shorts,
     * live, embed, music., m., with playlist/timestamp junk) become https://www.youtube.com/watch?v=ID.
     * Every other http(s) link (TikTok, SoundCloud, direct files...) is passed through unchanged.
     *
     * @throws IllegalArgumentException if the input is not a usable link
     */
    public static String normalize(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("empty");
        }
        String s = raw.trim();
        if (s.length() >= 2 && s.startsWith("<") && s.endsWith(">")) {
            s = s.substring(1, s.length() - 1).trim();
        }
        if (s.isEmpty() || s.length() > 2000 || s.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("malformed");
        }
        if (!HAS_SCHEME.matcher(s).matches()) {
            s = "https://" + s;
        }
        URI uri;
        try {
            uri = new URI(s);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("malformed");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new IllegalArgumentException("scheme");
        }
        String host = uri.getHost();
        if (host == null || !host.contains(".")) {
            throw new IllegalArgumentException("host");
        }
        host = host.toLowerCase(Locale.ROOT);
        String bare = host;
        for (String prefix : new String[]{"www.", "m.", "music.", "mobile."}) {
            if (bare.startsWith(prefix)) {
                bare = bare.substring(prefix.length());
            }
        }
        String path = uri.getPath() == null ? "" : uri.getPath();

        if (bare.equals("youtu.be")) {
            return youtube(firstSegment(path));
        }
        if (bare.equals("youtube.com") || bare.equals("youtube-nocookie.com")) {
            String lower = path.toLowerCase(Locale.ROOT);
            if (lower.equals("/watch") || lower.equals("/watch/")) {
                return youtube(queryParam(uri.getRawQuery(), "v"));
            }
            for (String p : new String[]{"/shorts/", "/live/", "/embed/", "/v/"}) {
                if (lower.startsWith(p)) {
                    return youtube(firstSegment(path.substring(p.length() - 1)));
                }
            }
            throw new IllegalArgumentException("not a single video link");
        }
        return s;
    }

    private static String youtube(String id) {
        if (id == null || !YT_ID.matcher(id).matches()) {
            throw new IllegalArgumentException("bad video id");
        }
        return "https://www.youtube.com/watch?v=" + id;
    }

    private static String firstSegment(String path) {
        for (String part : path.split("/")) {
            if (!part.isEmpty()) {
                return part;
            }
        }
        return null;
    }

    private static String queryParam(String rawQuery, String name) {
        if (rawQuery == null) {
            return null;
        }
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).equals(name)) {
                return pair.substring(eq + 1);
            }
        }
        return null;
    }

    /** Stable 12-hex-character cache id for a normalised link. */
    public static String idFor(String url) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(url.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 6; i++) {
                sb.append(String.format("%02x", d[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Refuses links that point into the server's own network (blocking call: DNS lookup). */
    public static void checkPublicHost(String url) throws AudioException {
        try {
            String host = new URI(url).getHost();
            if (host == null) {
                throw new AudioException("The link has no host name.");
            }
            String bare = host.toLowerCase(Locale.ROOT);
            if (bare.endsWith("youtube.com") || bare.equals("youtu.be")) {
                return;
            }
            for (InetAddress a : InetAddress.getAllByName(host)) {
                if (a.isLoopbackAddress() || a.isAnyLocalAddress() || a.isSiteLocalAddress()
                        || a.isLinkLocalAddress() || a.isMulticastAddress()) {
                    throw new AudioException("Links to private or local addresses are not allowed.");
                }
            }
        } catch (AudioException e) {
            throw e;
        } catch (Exception e) {
            throw new AudioException("Could not resolve that link's host name.");
        }
    }

    public static String formatDuration(long seconds) {
        if (seconds <= 0) {
            return "?";
        }
        long h = seconds / 3600;
        long m = (seconds % 3600) / 60;
        long s = seconds % 60;
        return h > 0 ? String.format("%d:%02d:%02d", h, m, s) : String.format("%d:%02d", m, s);
    }
}
