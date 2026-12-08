# CustomDisc (Paper 1.21.3)

Custom music discs (`/customdisc <URL>`) and a craftable, private MP3 Player, fed by YouTube, TikTok, SoundCloud,
Bandcamp, Vimeo and other sites supported by [yt-dlp](https://github.com/yt-dlp/yt-dlp).

## How it works (read this first)
Minecraft cannot stream audio from a URL. Every sound must be an Ogg Vorbis file inside a **resource pack** the
client has loaded. So CustomDisc does this automatically:

1. Resolves the title/duration with **yt-dlp**, downloads the audio, converts it to `.ogg` with **ffmpeg** (async, cached).
2. Wraps each song in its own tiny resource pack (plus one fixed base pack), served by a built-in HTTP server.
3. Pushes the new pack to the players who need to hear it, waits until they have loaded it, then plays it.

yt-dlp, ffmpeg and Deno (a JS runtime yt-dlp needs for YouTube) are **downloaded and updated automatically** into
`plugins/CustomDisc/tools/`. You do not need to install anything on the machine (macOS: install `ffmpeg` yourself,
e.g. `brew install ffmpeg` — no static build is auto-downloaded for macOS).

## Requirements
* Paper 1.21.3, Java 21
* Outbound internet (GitHub, Maven Central, the music sites)
* **One inbound TCP port** (default `8765`) reachable by players — the resource-pack download port
* Clients on 1.21.3 (pack format 42)

## Install
1. Download `CustomDisc-1.0.0.jar` (GitHub Actions artifact) into `plugins/`.
2. Start the server once. Paper downloads the `xz` library (plugin.yml `libraries:`); CustomDisc downloads yt-dlp/ffmpeg (~100 MB, once).
3. Open `plugins/CustomDisc/config.yml`:
   * set `pack.host` to your server's public IP or domain (empty = auto-detect via api.ipify.org)
   * open/forward TCP `pack.port` in your firewall/router/hosting panel
4. Restart or `/customdiscadmin reload`. Join: accept the server resource pack when prompted.

Hosting without an open extra port: set `pack.public-url` to a URL you control (e.g. behind a reverse proxy to the
plugin's HTTP port, or a web server whose root is `plugins/CustomDisc/pack/`). Files are named `<sha1>.zip`.

## Usage
* `/customdisc <url>` — everyone, no permission, no cooldown. You get a disc named after the video. Right-click a jukebox with it.
  Right-click the jukebox again (empty hand) or break it to get the disc back and stop the music.
* **MP3 Player** — craft:
  ```
  I G I        I = Iron Ingot, G = Glass Pane (the screen)
  I J I        J = Jukebox
  I R I        R = Redstone
  ```
  Right-click → GUI: URL field, Paste, Copy Link, Play, Stop/Pause. Plays only for you; stops when you no longer carry
  it (dropped, moved to a chest…), manually, on death, on logout. "Now Playing: <title>" shows 3 s and fades out by 4 s.
* `/customdiscadmin reload | give [player] | pack` (permission `customdisc.admin`, default op).

## Limitations (honest list)
* **Resource pack required.** Players who decline/fail the pack hear nothing. Each *new* track makes the pack change, so
  affected players briefly reload resources (screen flash) the first time they need that track. Cached tracks play instantly.
* **No pause/seek.** Minecraft can't pause a sound or start it mid-way. "Stop/Pause" = stop; Play restarts from 0:00.
* **Paste / Copy Link:** servers can't read or write a player's clipboard. *Paste* opens chat input — press Ctrl+V and Enter.
  *Copy Link* sends a clickable chat message that copies the link. There is no text field in vanilla chest GUIs, so the URL "field" is chat input.
* **Jukebox:** vanilla jukeboxes can only play registered songs, so custom discs are held by the plugin (stored in `jukeboxes.yml`),
  not by the vanilla block entity (no redstone comparator signal). Players who walk into range *after* the song started don't hear it
  (sounds are one-shot packets, ~64 blocks). Two jukeboxes playing the same track stop each other's sound on stop.
  Jukebox audio is converted to **mono** so it is truly 3D/directional; MP3 audio is stereo.
* **Not supported:** Spotify / Apple Music / Deezer (DRM — yt-dlp can't download them), playlists, livestreams, tracks over
  `audio.max-duration-seconds` (default 15 min).
* **YouTube** changes constantly and often blocks datacenter IPs ("Sign in to confirm you're not a bot"). The plugin keeps yt-dlp
  updated and retries after updating, but you may need a `cookies.txt` (`audio.cookies-file`).
* Only the first-listed hosts + `audio.allow-any-host: true` (any public host; private IPs are always blocked) are accepted.
* Downloading content may violate the sites' terms of service / copyright law in your jurisdiction. Server owners are responsible.
* The vanilla discs are untouched. Custom discs use a *Disc Fragment 5* base item (so vanilla jukeboxes ignore them) with a custom `item_model`.
  Using custom items as crafting ingredients is blocked.

## Build
```
gradle wrapper --gradle-version 8.10.2   # once, generates gradlew + wrapper jar
./gradlew build                          # -> build/libs/CustomDisc-1.0.0.jar
```
Textures: `python3 tools/generate_textures.py` regenerates all 16×16 PNGs, models and item definitions (stdlib only).

## Project layout
See the repository tree: `src/main/java/dev/customdisc/{audio,pack,item,jukebox,mp3,command,util}`,
`src/main/resources/{plugin.yml,config.yml,messages.yml}`, `resourcepack/` (base pack embedded in the jar).

## GitHub
1. github.com → **New repository** (empty, no README). 
2. In the project folder: `git init && git add . && git commit -m "CustomDisc" && git branch -M main && git remote add origin https://github.com/<you>/customdisc.git && git push -u origin main`
   (or use *Add file → Upload files* in the web UI and drag the folder contents; keep the `.github` folder).
3. Open the **Actions** tab → *Build* runs on every push; click **Run workflow** to run manually.
4. Open the finished run → **Artifacts → CustomDisc-plugin** → download the zip → the JAR is inside.

## In-game testing checklist
See the end of the chat answer / below.
- [ ] Server log shows "Audio tools ready" and "Resource pack ready"; `/customdiscadmin pack` prints a URL that opens from outside.
- [ ] Join → pack prompt → accepted.
- [ ] Non-OP: `/customdisc https://youtu.be/<id>` gives a named disc with title/length/URL in the tooltip.
- [ ] Same with `youtube.com/watch?v=`, `/shorts/`, `music.youtube.com`, a TikTok share link, a SoundCloud link.
- [ ] Invalid link / playlist / private video → friendly error, no console crash.
- [ ] Disc in jukebox plays, is louder close and fades with distance, pans left/right; a second player hears it.
- [ ] Empty-hand click / breaking / TNT on the jukebox stops music and drops the disc.
- [ ] Second `/customdisc` for the same link is instant (cache).
- [ ] Craft the MP3 Player (recipe above); texture and name correct; vanilla discs unchanged.
- [ ] MP3 GUI: URL → chat input; Paste; Copy Link; Play; Stop.
- [ ] "Now Playing: <title>" shows ~3 s then fades by 4 s.
- [ ] MP3 audio only for you, constant volume while walking.
- [ ] Stops when you drop it, put it in a chest, die, or log out; keeps playing while it is anywhere in your inventory.
- [ ] Restart server: disc still inside the jukebox, can be ejected.
