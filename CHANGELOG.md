# Changelog

Versions follow [semantic versioning](https://semver.org): new features raise the middle number,
fixes the last one.

## 0.2.0 - 2026-12-24

- The camera list shows a live, silent preview of each camera on screen
- The camera list uses several columns on wide screens
- The camera page is split into Connection, Settings and Stats tabs
- New per-camera settings: preview on or off, starting stream, sound, UDP and buffering
- Stream statistics: resolution, codecs, frame rate, data received, dropped frames and reconnects

## 0.1.0 - 2026-12-24

First version.

- Save cameras, with passwords encrypted using the Android Keystore
- Live RTSP view for the Lorex LNE9252B (main and sub stream), with mute and automatic reconnect
- Custom RTSP path for other brands
- Self-update from GitHub releases, using a token entered in the app
- Version and build number shown in the app
