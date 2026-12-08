package me.customdisc;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.function.Supplier;

/**
 * Decodes a cached audio file with ffmpeg and hands out 20 ms frames (960 samples, 48 kHz, mono,
 * 16-bit) as Simple Voice Chat expects. Returns null at the end of the track.
 */
final class PcmSource implements Supplier<short[]> {

    private static final int SAMPLES = 960;
    private static final int BYTES = SAMPLES * 2;

    private final Process process;
    private final InputStream in;
    private final float gain;
    private final byte[] buffer = new byte[BYTES];
    private volatile boolean closed;

    PcmSource(Path ffmpeg, Path file, float gain) throws IOException {
        this.gain = gain;
        ProcessBuilder pb = new ProcessBuilder(ffmpeg.toString(), "-v", "error", "-nostdin", "-i", file.toString(),
                "-vn", "-f", "s16le", "-ac", "1", "-ar", "48000", "pipe:1");
        pb.redirectError(ProcessBuilder.Redirect.DISCARD);
        this.process = pb.start();
        this.in = new BufferedInputStream(process.getInputStream(), 1 << 16);
    }

    @Override
    public short[] get() {
        if (closed) {
            return null;
        }
        try {
            int off = 0;
            while (off < BYTES) {
                int r = in.read(buffer, off, BYTES - off);
                if (r < 0) {
                    break;
                }
                off += r;
            }
            if (off == 0) {
                close();
                return null;
            }
            short[] frame = new short[SAMPLES];
            for (int i = 0; i < SAMPLES; i++) {
                int b = i * 2;
                if (b + 1 >= off) {
                    break;
                }
                int sample = (buffer[b + 1] << 8) | (buffer[b] & 0xFF);
                int scaled = Math.round(sample * gain);
                if (scaled > Short.MAX_VALUE) {
                    scaled = Short.MAX_VALUE;
                } else if (scaled < Short.MIN_VALUE) {
                    scaled = Short.MIN_VALUE;
                }
                frame[i] = (short) scaled;
            }
            return frame;
        } catch (IOException e) {
            close();
            return null;
        }
    }

    void close() {
        closed = true;
        process.destroyForcibly();
        try {
            in.close();
        } catch (IOException ignored) {
            // already closed
        }
    }
}
