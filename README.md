# CustomDisc (Paper 26.3)

Custom music discs and a craftable MP3 player that play audio from YouTube, TikTok, SoundCloud and any other site yt-dlp supports.

* **No yt-dlp / ffmpeg install.** The plugin downloads them itself into `plugins/customdisc/bin` on first start (GitHub releases), and self-updates yt-dlp.
* **No resource pack for music.** Audio is streamed live through the **Simple Voice Chat** plugin, so nothing is downloaded or "accepted" when a track plays. The small texture pack (item models only) is optional and never changes, so it is downloaded once.
* **No cookies needed.**
* **No permissions.** The command has no permission node: every player can use everything.

## Requirements

| Where | What |
| --- | --- |
| Server | Paper 26.3, Java 25, the **Simple Voice Chat** plugin (Hangar/Modrinth), outbound access to github.com |
| Players | The **Simple Voice Chat** mod (needed to hear music). The texture pack is optional |

Simple Voice Chat also needs its own UDP port (default 24454) open on the server. See its documentation.

## Install

1. Put `customdisc-1.0.0.jar` and the Simple Voice Chat plugin in `plugins/`.
2. Start the server. The log shows `Audio tools ready: ...` after the one-time tool download.
3. Open TCP port `8765` (config `pack.port`) if you want players to get the texture pack automatically. Or set `pack.enabled: false`, take `plugins/customdisc/CustomDisc-Textures.zip`, and host it yourself (for example in `server.properties` as `resource-pack=`).

## Commands (everyone)

* `/customdisc <link>` makes a disc named after the video title. Put it in a jukebox: positional audio for everybody nearby; it stops when the disc is removed or the jukebox is broken.
* `/customdisc play <link>` plays on your MP3 player. `/customdisc stop` stops it.
* `/customdisc status` shows tool, voice chat and cache status. `/customdisc reload` reloads config and language.

Accepted links: all YouTube forms (watch, youtu.be, shorts, live, embed, music., m., playlist/timestamp junk is stripped), TikTok share links (vm.tiktok.com, vt.tiktok.com, tiktok.com/t/...), SoundCloud share links (on.soundcloud.com, soundcloud.com/...), and other http(s) links yt-dlp can read.

## MP3 player

Recipe (`I` = iron ingot, `J` = jukebox, `R` = redstone):

```
I .  I
I J  I
I R  I
```

To use a Note Block in the middle instead, set `recipe.center-material: NOTE_BLOCK` in `config.yml` and run `/customdisc reload`.

Right-click opens a dialog with a link field and **Paste**, **Copy Link**, **Play**, **Stop / Pause** buttons. Playback continues while the player has the MP3 player anywhere in their inventory, and stops when it is removed or dropped, on stop, death or logout. "Now Playing: title" is shown for 3 seconds and fades out by 4.

## Build

```
./gradlew build
```

The plugin JAR is `build/libs/customdisc-1.0.0.jar`. Textures are regenerated with `python3 tools/generate_textures.py` (needs Pillow).

## GitHub

1. Create a repository on github.com (New repository, name `customdisc`).
2. Upload this folder (`git init`, `git add .`, `git commit -m init`, `git remote add origin <url>`, `git push -u origin main`), or drag the files into the web uploader. Keep `gradlew`, `gradle/` and `.github/`.
3. The **Actions** tab runs *Build CustomDisc* on every push. To run it by hand: Actions, *Build CustomDisc*, *Run workflow*.
4. Open the finished run and download the `customdisc-plugin` artifact under *Artifacts* (a zip containing the JAR; no sources JAR).

## Limitations and alternatives

* **Voice chat is required for audio.** A vanilla client cannot stream arbitrary audio without a resource pack that reloads for every new track. Streaming through Simple Voice Chat is the way to avoid that. Without the mod a player hears nothing; the plugin tells them. Alternative: a dynamic per-track resource pack (not included, because of the reload/accept prompts).
* **Pause is stop.** Voice-chat streams cannot seek, so Stop / Pause ends the track.
* **Paste button.** Servers cannot read a player's clipboard. Paste refills the box with your last link; to paste from the clipboard, click the box and press Ctrl+V.
* **Discs are Relic discs underneath.** A jukebox only accepts discs with a jukebox song, so the item is a Relic disc with a custom model. The vanilla Relic song is muted for nearby players for a moment after insertion. Comparator output follows the vanilla Relic length. Vanilla discs are untouched.
* **YouTube may refuse server IPs** ("confirm you're not a bot"). The plugin uses deno and the latest yt-dlp to reduce this, but cannot guarantee it. SoundCloud and TikTok links are unaffected. As a last resort, `tools.yt-dlp-extra-args` accepts any yt-dlp option (for example a proxy).
* **First play of a new link takes a while** (download and convert); after that it is cached in `plugins/customdisc/cache` and replays instantly.
* **macOS servers:** no ffmpeg is downloaded automatically; install ffmpeg and set `tools.ffmpeg`.
* **Not compiled here.** The sandbox this was written in could not reach the Paper and voice-chat Maven repositories, so the code was checked for syntax but not compiled against them. GitHub Actions does the real compile; if the voice-chat API version `2.5.0` or a Paper API call fails, the error names the exact line.

## In-game testing checklist

1. Start the server: log shows the tool download and `Simple Voice Chat is ready`.
2. `/customdisc status`: tools and voice chat read OK.
3. `/customdisc https://youtu.be/dQw4w9WgXcQ` gives a disc with the video title and a custom look. Also try a youtube.com/shorts link, a TikTok share link and a SoundCloud share link.
4. A garbage link (`/customdisc hello`) shows a friendly error, no console crash.
5. Insert the disc into a jukebox: audio starts (after the first-time download), a second player nearby hears it getting louder as they approach.
6. Take the disc out / break the jukebox: audio stops.
7. Craft the MP3 player with the recipe. Right-click it: dialog opens.
8. Paste a link, press Play: private audio only for you, "Now Playing: ..." for 3 seconds fading by 4.
9. Move the MP3 player to another slot: keeps playing. Drop it: stops. Pick it up and play again, then die: stops. Play again and log out: stops.
10. Replay the same link: starts instantly from the cache.
11. A player without the voice chat mod presses Play: gets the "need the Simple Voice Chat mod" message.
