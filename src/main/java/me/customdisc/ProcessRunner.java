package me.customdisc;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Runs an external program without a shell and captures its output. */
public final class ProcessRunner {

    public record Result(int exit, String out, String err) {
    }

    private ProcessRunner() {
    }

    public static Result run(List<String> command, long timeoutSeconds, Path workDir)
            throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(command);
        if (workDir != null) {
            pb.directory(workDir.toFile());
        }
        Process p = pb.start();
        p.getOutputStream().close();
        byte[][] bufs = new byte[2][];
        Thread outReader = reader(p.getInputStream(), bufs, 0);
        Thread errReader = reader(p.getErrorStream(), bufs, 1);
        boolean finished = p.waitFor(timeoutSeconds, TimeUnit.SECONDS);
        if (!finished) {
            p.destroyForcibly();
            throw new IOException("timed out after " + timeoutSeconds + "s");
        }
        outReader.join(5000);
        errReader.join(5000);
        String out = bufs[0] == null ? "" : new String(bufs[0], StandardCharsets.UTF_8);
        String err = bufs[1] == null ? "" : new String(bufs[1], StandardCharsets.UTF_8);
        return new Result(p.exitValue(), out, err);
    }

    private static Thread reader(InputStream in, byte[][] target, int slot) {
        Thread t = new Thread(() -> {
            try (in) {
                target[slot] = in.readAllBytes();
            } catch (IOException ignored) {
                target[slot] = new byte[0];
            }
        }, "customdisc-proc-reader");
        t.setDaemon(true);
        t.start();
        return t;
    }
}
