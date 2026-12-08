package me.customdisc;

import de.maxhenkel.voicechat.api.BukkitVoicechatService;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.audiochannel.AudioChannel;
import de.maxhenkel.voicechat.api.audiochannel.AudioPlayer;
import de.maxhenkel.voicechat.api.audiochannel.LocationalAudioChannel;
import de.maxhenkel.voicechat.api.audiochannel.StaticAudioChannel;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.VoicechatServerStartedEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStoppedEvent;
import de.maxhenkel.voicechat.api.opus.OpusEncoder;
import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.util.UUID;

/**
 * Streams audio to players through the Simple Voice Chat server API. Because the audio is sent
 * live over the voice chat connection, no resource pack is needed for music, and nothing is
 * re-downloaded when a new track plays.
 */
public final class SvcBackend implements VoiceBackend, VoicechatPlugin {

    private final CustomDiscPlugin plugin;
    private volatile VoicechatServerApi api;

    public SvcBackend(CustomDiscPlugin plugin) {
        this.plugin = plugin;
        BukkitVoicechatService service = plugin.getServer().getServicesManager().load(BukkitVoicechatService.class);
        if (service == null) {
            throw new IllegalStateException("Simple Voice Chat service is not available");
        }
        service.registerPlugin(this);
    }

    @Override
    public String getPluginId() {
        return "customdisc";
    }

    @Override
    public void registerEvents(EventRegistration registration) {
        registration.registerEvent(VoicechatServerStartedEvent.class, event -> {
            api = event.getVoicechat();
            plugin.getLogger().info("Simple Voice Chat is ready; audio playback enabled.");
        });
        registration.registerEvent(VoicechatServerStoppedEvent.class, event -> api = null);
    }

    @Override
    public boolean ready() {
        return api != null;
    }

    @Override
    public String describe() {
        return api != null ? "Simple Voice Chat ready" : "Simple Voice Chat starting";
    }

    @Override
    public Handle playPositional(Location loc, Track track, float distance, float gain, Runnable onEnd) throws AudioException {
        VoicechatServerApi a = requireApi();
        if (loc.getWorld() == null) {
            throw new AudioException("The jukebox world is not loaded.");
        }
        LocationalAudioChannel channel = a.createLocationalAudioChannel(UUID.randomUUID(),
                a.fromServerLevel(loc.getWorld()),
                a.createPosition(loc.getBlockX() + 0.5, loc.getBlockY() + 0.5, loc.getBlockZ() + 0.5));
        if (channel == null) {
            throw new AudioException("Voice chat could not open an audio channel.");
        }
        channel.setDistance(distance);
        return start(a, channel, track, gain, onEnd);
    }

    @Override
    public Handle playPrivate(Player player, Track track, float gain, Runnable onEnd) throws AudioException {
        VoicechatServerApi a = requireApi();
        VoicechatConnection connection = a.getConnectionOf(player.getUniqueId());
        if (connection == null) {
            throw new AudioException("You need the Simple Voice Chat mod on your client to hear music.");
        }
        @SuppressWarnings("deprecation")
        StaticAudioChannel channel = a.createStaticAudioChannel(UUID.randomUUID(), a.fromServerLevel(player.getWorld()), connection);
        if (channel == null) {
            throw new AudioException("Voice chat could not open an audio channel for you.");
        }
        return start(a, channel, track, gain, onEnd);
    }

    private VoicechatServerApi requireApi() throws AudioException {
        VoicechatServerApi a = api;
        if (a == null) {
            throw new AudioException("Voice chat is still starting. Try again in a few seconds.");
        }
        return a;
    }

    private Handle start(VoicechatServerApi a, AudioChannel channel, Track track, float gain, Runnable onEnd) throws AudioException {
        PcmSource source;
        try {
            source = new PcmSource(plugin.tools().ffmpeg(), plugin.audio().file(track), gain);
        } catch (IOException e) {
            throw new AudioException("Could not start ffmpeg to play the audio: " + e.getMessage());
        }
        OpusEncoder encoder = a.createEncoder();
        AudioPlayer player = a.createAudioPlayer(channel, encoder, source);
        player.setOnStopped(() -> {
            source.close();
            try {
                encoder.close();
            } catch (Exception ignored) {
                // already closed
            }
            onEnd.run();
        });
        player.startPlaying();
        return player::stopPlaying;
    }
}
