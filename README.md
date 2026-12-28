# Hindi Live TV (Clean TV Player)

A clean, smooth, all-in-one **Android TV Live TV Player** focused on **Hindi free-to-air channels** from [`iptv-org/iptv`](https://github.com/iptv-org/iptv), with **XMLTV EPG (`Now / Next`) support** and an **inbuilt local HTTP setup server** (no Termux needed).

## Download APK
- **Latest Release (never expires):** [Download Hindi Live TV APK](https://github.com/Jonm39960/hindi-live-tv/releases/latest)
- Or browse all builds: https://github.com/Jonm39960/hindi-live-tv/releases

> **Important:** Uses only public/legal M3U/M3U8 playlists (`iptv-org/iptv` Hindi list by default). No DRM bypass, no unofficial provider login wrappers, no `PPClient` proxy SDK, and no unnecessary permissions.

## Features
- **TV + Mobile Dual-Mode UI**:
  - **Android TV / Tablet / Landscape (`w720dp+`)**: Classic 2-pane sidebar + D-pad focus controls, `0–9` number-key channel jump, and `UP / DOWN` instant zapping.
  - **Mobile Portrait**: Responsive stacked layout with horizontal category chips, tap-to-favorite `★`, vertical swipe UP/DOWN channel zapping, Fit/Zoom/Fill toggle, Rotate button, and immersive fullscreen.
- **Channel Logos**: Lightweight cached logos (`Coil`) with instant monogram fallback (`AT`, `9X`, etc.) in both channel list and player card.
- **Hindi Auto-Load on First Launch**: Automatically fetches `https://iptv-org.github.io/iptv/languages/hin.m3u` AND India XMLTV EPG (`EPGShare01 IN1` with automatic fallback to `GaneshT2305/india-epg`) so **Now / Next** shows appear out of the box.
- **Smart XMLTV EPG Support (`.xml` & `.xml.gz`)**:
  - Low-memory streaming `XmlPullParser` (keeps only the next 24 hours of programmes and drops expired ones while parsing).
  - Smart multi-key channel matching: exact `tvg-id` → `<display-name>` → normalized base ID → HD/SD fallback (works across `iptv-org`, `epgshare01`, and `mitthu786` EPG feeds).
  - Auto-refreshes EPG every 6 hours and includes one-click EPG presets in the browser dashboard (`http://<TV-IP>:8080`).
  - Shows **Now (start-end)** / **Next (start)** in the channel list and **Now / Next + live progress bar** inside the fullscreen player card.
- **Smooth Performance**:
  - Background filtering on `Dispatchers.Default` + `ListAdapter`/`DiffUtil` + `setItemViewCacheSize(20)` for lag-free 60fps scrolling on both phones and TV sticks.
  - Tuned Media3 ExoPlayer `DefaultLoadControl` (`1.5s` fast-start), proper AudioFocus handling (pauses on calls/notifications), and automatic stream retry on transient errors.
- **Inbuilt Local Web Server (`http://<TV-IP>:8080`)**: Protected by a random 4-digit PIN displayed on screen. Tap the URL on mobile to copy it. Lets you load the Hindi preset, paste a custom legal M3U URL, upload an `.m3u/.m3u8` file, or pick an India EPG preset.
- **In-App GitHub Auto-Updater**: Automatically checks `releases/latest` on startup, shows a TV/mobile-friendly **Update Available** dialog with release notes & APK size, downloads with a live progress bar, and launches Android's installer (tap the `v1.2.0` badge anytime to check manually).
- **Security**: Minimal permissions (`INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `REQUEST_INSTALL_PACKAGES` for in-app GitHub updates). HTTPS is enforced by default in `res/xml/network_security_config.xml`.

## Build APK
Compile in **Android Studio (Ladybug / Koala+)** with **JDK 17**:
1. Open `clean-tv-player` in Android Studio.
2. Sync Gradle.
3. **Build → Build Bundle(s) / APK(s) → Build APK(s)**.
4. Install on Android TV: `adb install app/build/outputs/apk/debug/app-debug.apk`.
