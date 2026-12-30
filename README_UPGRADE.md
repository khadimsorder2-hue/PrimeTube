# PrimeTube v32.10 (Build 39) — Cinema-Grade Obsidian-Aurora Splash Screen

## v32.10 (Build 39)
- **Cinema-Grade Obsidian-Aurora Splash Screen (`view_prime_splash.xml`, `MainActivity.kt`, 6 ambient/optical drawables)**:
  - Dual radial ambient aurora orbs (crimson-rose upper halo + sapphire-cyan lower mist) breathing smoothly over the `#030610 -> #0A142C` Obsidian void.
  - Hero floating logo framed by a razor-thin translucent optical halo ring with `OvershootInterpolator` spring entry.
  - Luminous white-to-crimson gradient shader on the **`PRIMETUBE`** wordmark, frosted pill tagline (`YOUTUBE · MUSIC · LIVE TV`), and a custom sliding crimson-to-white **luminous shimmer beam** (replacing Android's stock progress bar).
  - 4-stage choreographed entrance + micro-zoom dissolve exit (`scale 1.0 -> 1.04`, `alpha 1 -> 0`), tap-to-skip, and full reduced-motion compliance.

---

# PrimeTube v32.9 (Build 38) — Navbar Downloads Tab, Frosted Player UI, Low-Internet Auto-Quality & Live TV Retry/Buffer

## v32.9 (Build 38)
- **Dedicated Download Manager in Bottom Navbar (`bottom_menu.xml`)**: Promoted **Downloads** (`downloadsFragment`) directly into the 5-tab Material 3 Bottom Navigation Bar (**Home · Music · Downloads · Live TV · Library**).
- **Cleaner, Premium Video Player UI (`exo_styled_player_control_view.xml`, `prime_player_pill_bar_bg.xml`)**: Grouped top and bottom floating player controls inside sleek dark translucent capsules (`#66000000`, `100dp` pill radius), upgraded the seekbar to a crisp `4dp` `colorPrimary` bar with clear buffered-progress contrast, and refined title typography & spacing.
- **Low-Internet Streaming Tweaks, Auto-Quality Step-Down & Auto-Retry (`NetworkHelper.kt`, `PlayerHelper.kt`, `OnlinePlayerService.kt`)**:
  - Added real-time slow/metered network detection (`NetworkHelper.isSlowNetwork`) that builds a smoother `2.5s` rebuffer cushion on weak mobile data to prevent micro-stuttering.
  - Tuned ABR quality decrease from `30s` -> `12s` and bumped automatic chunk retries to `6x` (`DefaultLoadErrorHandlingPolicy(6)`) with `15s/25s` timeouts.
  - Faster `8.5s` buffering watchdog that automatically steps down quality to `480p` / `360p` on repeated weak-internet stalls and retries up to `4x` (`SOURCE_ERROR_MAX_RETRIES = 4`) before surfacing an error.
- **Live TV Stream Retry & Buffer Upgrade (`LiveTVPlayerActivity.kt`)**: Wired `6x` chunk retry policy into IPTV playback, added slow-internet `20s–45s` buffer cushion (`4s` rebuffer target), faster `7s` stall detection, and 3x live-edge auto-rejoin + 2x hard reload before auto-hopping channels.

---

# PrimeTube v32.8 (Build 37) — Music Upgrade & Dedicated Download Manager

## v32.8 (Build 37)
- **Dedicated Download Manager (`fragment_downloads.xml`, `DownloadsFragment.kt`, `SavedFilesFragmentPage.kt`, `SavedFilesAdapter.kt`, `item_saved_file.xml`)**:
  - Borderless Material 3 top control bar with **Save Folder** picker (`OpenDocumentTree`) and Seal-style **Paste URL** downloader (auto-detects YouTube / YouTube Music links from clipboard and opens `DownloadDialog` immediately).
  - **Global Live Active Queue** pinned above the tabs so download progress, speed, size, and cancel controls stay visible across Video, Audio, Playlist, and Saved Files tabs.
  - Upgraded **Saved Files** tab with **All / Video / Audio** filter, total files & storage size summary, distinct Video vs. Audio icons, and **1-tap Share** (`ACTION_SEND`).
- **Music Section Upgrade (`PrimeMusicLibrary.kt`, `fragment_music.xml`, `MusicFragment.kt`, `AudioPlayerFragment.kt`)**:
  - Persistent **Recently Played** horizontal shelf at the top of Music Home (auto-recorded, up to 20 tracks, with Clear button).
  - Persistent **Liked Songs** library with 1-tap ♥ Heart button inside Now Playing (`AudioPlayerFragment`) and quick Liked Songs dialog (Play All / Shuffle / tap to play) + 1-tap **Download Manager** shortcut right in the Music header.

---

# PrimeTube v32.7 (Build 36) — Ultimate Video Streaming Engine & Player Experience

## v32.7 (Build 36)
- **Resilient High-Throughput Streaming Pipeline (`PlayerHelper.kt`, `OnlinePlayerService.kt`)**: Added a tuned shared `DefaultHttpDataSource` (cross-protocol redirects, POST-on-302 preservation, 12s/20s mobile-friendly timeouts, live `BandwidthMeter` transfer listener) and 4x automatic chunk retry policy (`DefaultLoadErrorHandlingPolicy(4)`) across DASH, SABR, HLS, and subtitle pipelines so brief network drops recover silently.
- **Instant Seeking, Async 60fps/4K Hardware Decoding & Smooth Live Edge (`PlayerHelper.kt`)**: Configured `SeekParameters(250ms)` for near-instant scrubbing and double-tap jumps, enabled `forceEnableMediaCodecAsynchronousQueueing()` on Android 12+ to cut 60fps/4K frame drops, added `DefaultLivePlaybackSpeedControl` (`0.97x–1.03x`) for stutter-free YouTube Live playback, and fixed an off-by-one track-index bug in `getVideoStats`.
- **Native Volume Boost (0 dB to +15 dB) (`AbstractPlayerService.kt`, `PlaybackOptionsSheet.kt`, `playback_bottom_sheet.xml`)**: Added a built-in Android `LoudnessEnhancer` slider in Playback Options so quiet YouTube videos play loud and clear with zero extra dependencies.
- **Tactile 2x Speed Polish (`CustomExoPlayerView.kt`)**: Added crisp haptic feedback and smooth alpha fade animations for hold-to-2x fast-forward.

---

# PrimeTube v32.6 (Build 35) — GitHub-Researched Synced Lyrics, Audio Tools (EQ & Skip Silence) & Curated IPTV Presets

## v32.6 (Build 35)
- **Real-Time Karaoke Synced Lyrics with Tap-to-Seek (`MusicLyricsHelper.kt`, `SyncedLyricsSheet.kt`, `sheet_synced_lyrics.xml`, `AudioPlayerFragment.kt`)**: Inspired by **SimpMusic**, **Metrolist**, and **BetterLyrics** — parses LRCLIB time-synced LRC timestamps, highlights the active line in real time (250ms sync loop), auto-scrolls smoothly, supports tap-any-line-to-seek, and falls back gracefully to plain lyrics.
- **Audio Tools: Skip Silence & System Equalizer (`fragment_audio_player.xml`, `AudioPlayerFragment.kt`, `ic_equalizer.xml`)**: Inspired by **Metrolist / OuterTune / InnerTune** — added a dedicated Equalizer / Audio Tools button right inside Now Playing for 1-tap live **Skip Silence** toggling (persisted and applied immediately via `PlayerCommand.SKIP_SILENCE`) and direct launch into the device's **System Equalizer**.
- **Curated GitHub Public IPTV Sources Picker (`LiveTvHelper.kt`, `LiveTVFragment.kt`, `dialog_live_sources.xml`)**: Integrated 8 verified public playlists from **`Free-TV/IPTV`** and **`iptv-org/iptv`** (Free-TV HD Global, Bangladesh, Bengali, India, Sports, News, Movies, Music TV) directly inside Live TV Sources with 1-tap activation and duplicate-source protection.

---

# PrimeTube v32.5 (Build 34) — Video+Audio Merge Downloads, Folder Picker, YT Music Artists, Borderless Settings & Obsidian-Aurora Splash

## v32.5 (Build 34)
- **Native Video + Audio Merging (`PrimeMediaMuxer.kt`, `StorageDownloadService.kt`)**: High-res DASH video downloads (720p/1080p/1440p/4K) now automatically pick a container-compatible audio stream and merge video + audio natively via Android `MediaExtractor` + `MediaMuxer` into **ONE single playable `.mp4`/`.webm` video file** saved directly into the user's selected folder.
- **User-Selected Download Folder Picker + 1-Tap High-Quality Music Download (`DownloadDialog.kt`, `dialog_download.xml`, `MusicFragment.kt`, `AudioPlayerFragment.kt`)**: Added an interactive Save Folder bar (`OpenDocumentTree`) right inside the Download dialog, plus 1-tap high-quality audio download buttons on Music track rows, Artist Top Songs, and Now Playing AudioPlayer.
- **YouTube Music Artist Experience (`MusicArtistSheet.kt`, `sheet_music_artist.xml`)**: Tapping any artist in the Music tab opens a dedicated YouTube Music-style Artist bottom sheet with circular hero avatar, Play All / Shuffle, Top Songs (with 1-tap download), and Albums & Releases.
- **Premium Borderless Settings UI (`BasePreferenceFragment.kt`, `activity_settings.xml`)**: Removed harsh horizontal dividers and styled every Settings screen with floating borderless Material 3 tonal rounded preference cards and a flat `liftOnScroll` top bar.
- **Obsidian-Aurora Splash Screen (`view_prime_splash.xml`, `bg_splash_obsidian_aurora.xml`, `MainActivity.kt`, splash themes)**: Added the signature Obsidian-Aurora (`#030610` -> `#0A142C`) cold-start splash screen with floating logo, `PRIMETUBE` wordmark, `DEVELOPED BY — Md Khademul Islam` footer, tap-to-skip, reduced-motion support, and zero-flash dark window background.

---

# PrimeTube v32.4 (Build 33) — SimpMusic-Inspired YouTube Music Section

## v32.4 (Build 33) — Dedicated YouTube Music Tab & SimpMusic-Style Audio Player
- **YouTube Music Tab (`MusicFragment`, `MusicViewModel`, `PrimeMusicCache`)**: Added dedicated **Music** bottom navigation tab powered natively by PrimeTube's NewPipeExtractor / Piped YouTube Music endpoints (`TrendingCategory.MUSIC`, `music_songs`, `music_albums`, `music_playlists`, `music_artists`, `music_videos`) with zero-empty persistent disk caching.
- **SimpMusic-Inspired Home & Search UI**: Mood & Genre chips (`All`, `Bangla`, `Hindi`, `Relax`, `Workout`, `Focus`, `Party`, `Lo-fi`, `Sad`), instant in-tab YouTube Music search with category filters, **Quick Picks** horizontal artwork shelf with **Play all** & **Shuffle play**, **Albums & Playlists** shelf, circular **Popular Artists** shelf, and vertical **Top Tracks** rows with 1-tap background audio playback & queue auto-fill (plus 1-tap watch video button).
- **SimpMusic-Style Now Playing Upgrade (`AudioPlayerFragment`, `MusicLyricsHelper`)**: Rounded large album art, on-device dynamic artwork-tinted vertical gradient backdrop, and **LRCLIB** lyrics button (`ic_lyrics`) to view song lyrics directly inside the audio player.

---

# PrimeTube v32.3 (Build 32) — Upgrade Changelog

## v32.3 (Build 32) — Zero-Empty Cache, Ultra-Smooth Live TV & Channel Health Checker

### 1. Zero-Empty Persistent Home Feed Cache (`PrimeFeedCache`, `HomeViewModel`, `HomeFragment`)
- Added atomic disk JSON cache (`PrimeFeedCache.kt`, capped at 80 items) for Home **Subscriptions** and **Recommended** feeds.
- **Instant cold start & stale-while-revalidate**: cached feeds render immediately on app open with zero blank-screen flash or dimmed overlay while fresh content refreshes silently in the background.
- **Offline resilience**: network failures or empty responses never overwrite an existing non-empty cached feed.
- **Brand-new install fallback**: when both watch history and subscriptions are empty, Home automatically falls back to regional Trending videos so the app never opens to an empty screen.

### 2. Ultra-Smooth Live TV Playback Engine (`LiveTVPlayerActivity`)
- Upgraded `ExoPlayer` with `DefaultRenderersFactory.setEnableDecoderFallback(true)` for automatic software fallback on tricky IPTV H.264/HEVC codecs.
- Wired `DefaultTrackSelector` with `PlayerHelper.primeAbrSelectionFactory` and shared `PlayerHelper.getBandwidthMeter()` so adaptive HLS streams start sharp instead of blurry.
- Tuned `DefaultLoadControl` for fast channel zapping (`1.5s` playback start, `3s` rebuffer, `15s–35s` smooth buffer cushion, `10s` back buffer) and added `DefaultLivePlaybackSpeedControl` (`0.97x–1.03x`) to track the live edge smoothly without stutter.
- Added smooth 160ms fade animations for player controls overlay and smart dead-channel skipping during auto-hop.

### 3. Live TV Channel Health Checker + "Working Only" Filter (`LiveTvHealthChecker`, `LiveTVFragment`, `LiveTVAdapter`)
- Added fast concurrent channel health probing (6 parallel sockets, lightweight `Range: bytes=0-2047` HTTP check with 3.5s timeout, HTML error-page rejection, `#EXTM3U` HLS validation, 6-hour persistent cache).
- Added header **Check channel health** action (`ic_health_check`), collapsible Material 3 tonal progress banner with cancel button, emerald/red status dots on channel cards (with offline card dimming), and a persisted **"Working only"** filter chip to hide broken/offline channels.
- Live playback results (`STATE_READY` / exhausted errors) automatically update channel health in real time and sync immediately when returning to the Live TV grid.

### 4. Flagship Material 3 Polish
- Upgraded `activity_main.xml` with tonal `?attr/colorSurfaceContainer` bottom navigation and flat `liftOnScroll` top app bar.

---

## v32.2 (Build 31) — Deep Bug-Fix & Material 3 Foundation
- Fixed 16 verified stability, lifecycle, download, update, and memory-leak bugs across 16 Kotlin files.
- Upgraded Home, Live TV, Downloads, Saved Files, and Video Player layouts to borderless Material 3 tonal cards, rounded progress indicators, and in-tab Live TV instant search.
