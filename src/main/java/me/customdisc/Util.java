package me.customdisc;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

final class Util {
    static final MiniMessage MM = MiniMessage.miniMessage();
    static final Component PREFIX = MM.deserialize("<dark_gray>[<aqua>CustomDisc<dark_gray>] ");

    record Result(int exit, String out, String err) {}

    private Util() {}

    static Component info(String text) {
        return PREFIX.append(Component.text(text, NamedTextColor.GRAY));
    }

    static Component info(String before, String highlight, String after) {
        return PREFIX.append(Component.text(before, NamedTextColor.GRAY))
                .append(Component.text(highlight, NamedTextColor.AQUA))
                .append(Component.text(after, NamedTextColor.GRAY));
    }

    static Component error(String text) {
        return PREFIX.append(Component.text(text, NamedTextColor.RED));
    }

    static byte[] sha1(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-1").digest(data);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    static String sha1Hex(String s) {
        return hex(sha1(s.getBytes(StandardCharsets.UTF_8)));
    }

    static String formatDuration(long seconds) {
        return String.format("%d:%02d", seconds / 60, seconds % 60);
    }

    static String host(String url) {
        try {
            String h = URI.create(url).getHost();
            return h == null ? url : h;
        } catch (Exception e) {
            return url;
        }
    }

    static String detail(Throwable t) {
        Throwable c = t;
        while ((c instanceof CompletionException || c instanceof ExecutionException) && c.getCause() != null) {
            c = c.getCause();
        }
        return c.getMessage() == null ? c.getClass().getSimpleName() : c.getMessage();
    }

    /** Syntax check only (no network). Canonicalises YouTube links. */
    static String normalizeUrl(String raw) throws AudioException {
        String s = raw == null ? "" : raw.trim();
        URI u;
        try {
            u = new URI(s);
        } catch (URISyntaxException e) {
            throw new AudioException("That is not a valid link. Paste a full http(s) URL.");
        }
        String scheme = u.getScheme();
        String host = u.getHost();
        if (scheme == null || host == null
                || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            throw new AudioException("That is not a valid link. Paste a full http(s) URL.");
        }
        String h = host.toLowerCase(Locale.ROOT);
        String path = u.getPath() == null ? "" : u.getPath();
        String query = u.getRawQuery() == null ? "" : u.getRawQuery();
        if (h.equals("youtu.be") && path.length() > 1) {
            String id = path.substring(1);
            int slash = id.indexOf('/');
            if (slash > 0) id = id.substring(0, slash);
            return "https://www.youtube.com/watch?v=" + id;
        }
        if (h.equals("youtube.com") || h.endsWith(".youtube.com")) {
            for (String part : query.split("&")) {
                if (part.startsWith("v=") && part.length() > 2) {
                    return "https://www.youtube.com/watch?v=" + part.substring(2);
                }
            }
        }
        return s;
    }

    /** Blocks links that point at private networks. Does DNS, so call off the main thread. */
    static void checkHost(String url) throws AudioException {
        String host = URI.create(url).getHost();
        try {
            for (InetAddress a : InetAddress.getAllByName(host)) {
                if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress()) {
                    throw new AudioException("That address points to a private network and is blocked.");
                }
            }
        } catch (UnknownHostException e) {
            throw new AudioException("Could not find that website.");
        }
    }

    static Result run(List<String> cmd, long timeoutSeconds, Path dir) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        if (dir != null) pb.directory(dir.toFile());
        Process p = pb.start();
        p.getOutputStream().close();
        StringBuilder out = new StringBuilder();
        StringBuilder err = new StringBuilder();
        Thread t1 = pump(p.getInputStream(), out);
        Thread t2 = pump(p.getErrorStream(), err);
        if (!p.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            throw new IOException("the command timed out");
        }
        t1.join(3000);
        t2.join(3000);
        return new Result(p.exitValue(), out.toString(), err.toString());
    }

    private static Thread pump(InputStream in, StringBuilder sb) {
        Thread t = new Thread(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                char[] buf = new char[8192];
                int n;
                while ((n = r.read(buf)) >= 0) {
                    if (sb.length() < 2_000_000) sb.append(buf, 0, n);
                }
            } catch (IOException ignored) {
            }
        }, "CustomDisc-pump");
        t.setDaemon(true);
        t.start();
        return t;
    }

    static void deleteTree(Path p) {
        if (!Files.exists(p)) return;
        try (Stream<Path> s = Files.walk(p)) {
            s.sorted(Comparator.reverseOrder()).forEach(x -> {
                try {
                    Files.deleteIfExists(x);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }
}
