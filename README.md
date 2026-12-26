# ipcameraapp

Android app for watching IP cameras over the local network. The first supported camera is the Lorex LNE9252B.

## Features

- Save several cameras (passwords are encrypted with the Android Keystore)
- Live previews in the camera list, in any order and four layouts
- Pinch to zoom, and automatic discovery of cameras on the local network or a chosen address range
- On-device object detection with adjustable settings
- On-device detection of sounds such as talking, dogs and vehicles, with a sensitivity for each
- Per-camera settings and stream statistics on a tabbed camera page
- Live RTSP view with main/sub stream switching, mute and automatic reconnect
- Saving photos or video clips on the phone when something is detected, also with the app closed
- Alerts with a photo, with quiet hours
- Motion detection with adjustable size and strength
- Trip wires, which count objects only when they cross a line, in either or one direction
- Detection zones, painted over the picture, to leave out a street or sidewalk
- Parked cars and other things that stay still do not save clip after clip
- Browsing and playing recordings on the camera's memory card
- Pan, tilt, zoom and saved positions for cameras with motors, by ONVIF or the Reolink and Dahua interfaces
- Auto-detection of a camera's port, type and streams
- Lorex, Dahua and Reolink cameras without choosing a type, and a custom RTSP path for other brands
- Updates itself from this repository's GitHub releases

## Camera setup

1. Find the camera's IP address in your router's client list, and reserve it so it does not change.
2. Make sure the camera has a password set (use the Lorex app or recorder if it is new).
3. In the app, tap **Add camera** and enter the IP address, username (`admin`) and camera password.

The app uses the Dahua-style URL that Lorex cameras are reported to use. This has not yet been verified on an LNE9252B:

    rtsp://USER:PASSWORD@CAMERA_IP:554/cam/realmonitor?channel=1&subtype=0   # main stream
    rtsp://USER:PASSWORD@CAMERA_IP:554/cam/realmonitor?channel=1&subtype=1   # sub stream

If the camera is plugged into the PoE ports of a Lorex recorder, it is on the recorder's private network.
Enter the recorder's IP address and the camera's channel number instead.

## Build

Needs JDK 17 or newer and the Android SDK (platform 36).

    ./gradlew testDebugUnitTest assembleDebug

The APK is written to `app/build/outputs/apk/debug/`.

## Versioning

`version.properties` holds the version shown in the app, and [CHANGELOG.md](CHANGELOG.md) records what
changed in each one. The build number after it comes from CI and is what the updater compares.

## Releases and auto-update

Each push to `main` builds a signed APK and publishes it as a release (`.github/workflows/build.yml`).

### One-time signing setup

Android only installs an update signed with the same key as the installed app. Create the key once,
keep a backup, and never commit it:

```bash
keytool -genkeypair -keystore release.jks -alias ipcamera -keyalg RSA -keysize 4096 -validity 10000
```

In the repository's **Settings > Secrets and variables > Actions**, add `KEYSTORE_PASSWORD` (the password
you chose) and `KEYSTORE_BASE64` (the output of `base64 -w0 release.jks`; on macOS, `base64 -i release.jks`).

### On the phone

1. Download `ipcamera.apk` from the latest release and install it.
2. The app checks for updates when it opens, or from **App updates** in its menu. No GitHub token is needed
   while this repository is public.

The app then checks each time it starts. Android may ask you to allow installs from this app, and to
confirm an update. A debug build cannot be updated by a release build; uninstall it first.
