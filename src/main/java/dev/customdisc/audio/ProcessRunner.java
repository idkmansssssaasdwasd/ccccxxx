package dev.customdisc.audio;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

final class ProcessRunner {
    private static final ExecutorService IO = Executors.newVirtualThreadPerTaskExecutor();

    record Result(int exitCode, String stdout, String stderr) {}

    private ProcessRunner() {}

    static Result run(List<String> command, Path workingDir, Map<String, String> env, Duration timeout)
            throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(command);
        if (workingDir != null) pb.directory(workingDir.toFile());
        if (env != null) pb.environment().putAll(env);
        Process process = pb.start();
        process.getOutputStream().close();
        Future<byte[]> out = IO.submit(() -> readAll(process.getInputStream()));
        Future<byte[]> err = IO.submit(() -> readAll(process.getErrorStream()));
        boolean finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
        if (!finished) {
            process.destroyForcibly();
            throw new IOException("process timed out after " + timeout.toSeconds() + "s");
        }
        try {
            return new Result(process.exitValue(),
                    new String(out.get(15, TimeUnit.SECONDS), StandardCharsets.UTF_8),
                    new String(err.get(15, TimeUnit.SECONDS), StandardCharsets.UTF_8));
        } catch (ExecutionException | TimeoutException e) {
            throw new IOException(e);
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try (in) {
            return in.readAllBytes();
        }
    }
}
