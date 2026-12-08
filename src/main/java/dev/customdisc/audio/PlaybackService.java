package dev.customdisc.audio;

import dev.customdisc.CustomDiscPlugin;
import dev.customdisc.pack.PackManager;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.util.Collection;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Glue: URL -> metadata -> .ogg -> resource pack -> players ready to hear it. */
public final class PlaybackService {
    public record Prepared(TrackInfo info, String soundKey, String packFile) {}

    private final CustomDiscPlugin plugin;
    private final AudioService audio;
    private final PackManager packs;

    public PlaybackService(CustomDiscPlugin plugin, AudioService audio, PackManager packs) {
        this.plugin = plugin;
        this.audio = audio;
        this.packs = packs;
    }

    /**
     * @param audience evaluated on the main thread once the audio is ready; these players get the pack pushed
     * @param progress receives message keys ("progress.*"); may be called from any thread
     */
    public CompletableFuture<Prepared> prepare(String url, AudioMode mode,
                                               Supplier<Collection<? extends Player>> audience,
                                               Consumer<String> progress) {
        progress.accept("progress.fetching");
        return audio.resolve(url)
                .thenCompose(info -> {
                    progress.accept("progress.downloading");
                    return audio.ensureOgg(info, mode).thenApplyAsync(path -> {
                        String file = path.getFileName().toString();
                        try {
                            packs.ensureTrackPack(file);
                        } catch (IOException e) {
                            throw new CompletionException(new AudioException("error.pack-failed", e.getMessage()));
                        }
                        return new Prepared(info, mode.soundKey(info.trackId()), file);
                    }, audio.executor());
                })
                .thenCompose(prepared -> {
                    CompletableFuture<Prepared> done = new CompletableFuture<>();
                    plugin.runMain(() -> {
                        try {
                            progress.accept("progress.pack");
                            packs.ensurePlayers(audience.get(), prepared.packFile()).whenComplete((v, err) -> done.complete(prepared));
                        } catch (Throwable ex) {
                            done.completeExceptionally(ex);
                        }
                    });
                    return done;
                });
    }
}
