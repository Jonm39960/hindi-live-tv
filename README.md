# Hindi Live TV (Clean TV Player)

A clean, smooth, all-in-one **Android TV Live TV Player** focused on **Hindi free-to-air channels** from [`iptv-org/iptv`](https://github.com/iptv-org/iptv), with **XMLTV EPG (`Now / Next`) support** and an **inbuilt local HTTP setup server** (no Termux needed).

## Download APK
- **Latest Release (never expires):** [Download Hindi Live TV APK](https://github.com/Jonm39960/hindi-live-tv/releases/latest)
- Or browse all builds: https://github.com/Jonm39960/hindi-live-tv/releases

> **Important:** Uses only public/legal M3U/M3U8 playlists (`iptv-org/iptv` Hindi list by default). No DRM bypass, no unofficial provider login wrappers, no `PPClient` proxy SDK, and no unnecessary permissions.

## Features
- **Hindi Auto-Load on First Launch**: Automatically fetches `https://iptv-org.github.io/iptv/languages/hin.m3u` AND India XMLTV EPG (`EPGShare01 IN1` with automatic fallback to `GaneshT2305/india-epg`) so **Now / Next** shows appear out of the box.
- **Smart XMLTV EPG Support (`.xml` & `.xml.gz`)**:
  - Low-memory streaming `XmlPullParser` (keeps only the next 24 hours of programmes and drops expired ones while parsing).
  - Smart multi-key channel matching: exact `tvg-id` → `<display-name>` → normalized base ID → HD/SD fallback (works across `iptv-org`, `epgshare01`, and `mitthu786` EPG feeds).
  - Auto-refreshes EPG every 6 hours and includes one-click EPG presets in the browser dashboard (`http://<TV-IP>:8080`).
  - Shows **Now (start-end)** / **Next (start)** right in the channel list and **Now / Next** inside the fullscreen player banner.
- **Smooth Performance**:
  - `ListAdapter` + `DiffUtil` for flicker-free, low-lag D-pad scrolling.
  - `setHasFixedSize(true)` and disabled item animations for crisp TV box performance.
  - `150ms` debounced search input.
  - Tuned Media3 ExoPlayer `DefaultLoadControl` (`1.5s` fast-start playback buffer, `15s–50s` buffering window) for smooth channel zapping.
- **Inbuilt Local Web Server (`http://<TV-IP>:8080`)**: Protected by a random 4-digit PIN displayed on TV. Lets you load the Hindi preset, paste a custom legal M3U URL, upload an `.m3u/.m3u8` file, or add an XMLTV EPG URL from your phone browser on the same Wi-Fi.
- **TV Remote Controls**:
  - Browse: **OK** to play, **Hold OK** to favorite.
  - Player: **UP / DOWN** (or Channel Up/Down) to zap channels, **OK** to show Now/Next banner (or retry on error).
- **Security**: Only `INTERNET`, `ACCESS_NETWORK_STATE`, and `ACCESS_WIFI_STATE`. HTTPS is enforced by default in `res/xml/network_security_config.xml` (so HTTPS streams play out of the box; plain `http://` public streams are blocked unless explicitly enabled).

## Build APK
Compile in **Android Studio (Ladybug / Koala+)** with **JDK 17**:
1. Open `clean-tv-player` in Android Studio.
2. Sync Gradle.
3. **Build → Build Bundle(s) / APK(s) → Build APK(s)**.
4. Install on Android TV: `adb install app/build/outputs/apk/debug/app-debug.apk`.
