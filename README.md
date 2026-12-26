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
- Playing recordings on the PC, on the memory card and on the phone with a timeline, rewind, single pictures, speeds,
  marked objects, and saving any part as a clip
- Pan, tilt, zoom and saved positions for cameras with motors, by ONVIF or the Reolink and Dahua interfaces
- Auto-detection of a camera's port, type and streams
- Lorex, Dahua and Reolink cameras without choosing a type, and a custom RTSP path for other brands
- A server for Windows 11 that records around the clock and detects in the phone's place, with stronger models, object
  tracking, saved faces, license plate reading, a spare folder, copies in the cloud and emails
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

## Windows server

A Windows 11 PC that is always on can record the cameras and detect objects, motion and sounds, so that the phone only gets the alerts.

1. On the PC, download `IPCameraServer-Setup.exe` from the
   [latest release](https://github.com/Bobs-Dev-Attic/ipcameraapp/releases/latest) and run it. It is not signed, so
   Windows says "Windows protected your PC": choose **More info**, then **Run anyway**.
2. On the page that opens (`http://localhost:8780`), choose **Add a camera**. It can find the cameras at home and tries
   out the login.
3. To see everything on your phone and get its alerts, choose **Connect a phone**. In the app, open the menu, choose
   **Windows server** and enter the address and code. The app can also hand over its cameras there.

On the page, **Live** shows a camera's picture, which can be zoomed. Draw there where to trigger, add trip wires and choose
what to detect. **Recordings** has a timeline to play a day, jump between detections, step through single pictures and
export clips.

Good to know:

- The PC must not sleep. Set *Settings > System > Power > Sleep* to **Never** while plugged in.
- It runs as a Windows service, also when nobody is signed in. Everyone who uses the PC can open its page.
- Phones connect over TLS on port 8790, which the installer opens to the local network (and Tailscale) only. Do not
  forward this port in your router.
- Settings, with the camera passwords, are in `C:\ProgramData\IPCameraServer`, readable by administrators only. By
  default the recordings are there too. Uninstalling keeps them.
- Copies in the cloud are made with [rclone](https://rclone.org). The server only keeps the login for it, in the same
  protected folder. Google Drive needs [your own client ID](https://rclone.org/drive/#making-your-own-client-id).
- Emails go through your own mail provider. Gmail, Yahoo and iCloud need an app password.
- A folder on the network cannot be the main or spare folder, because the service has no Windows login. Copies to a NAS
  can be made under *Copies in the cloud*.
- It asks GitHub twice a day for a new version and offers it on the page. **Download and install** starts a Windows task
  (`update.ps1`) that gets the newest release from this repository, checks its checksum and installs it. The service
  itself cannot install anything, nor choose what is installed. You can also run the newer installer yourself.
- Antivirus programs that block unknown programs, such as Avast in its Hardened Mode, can stop the installer.

It consists of `server/` (the program), `shared/` (what it has in common with the app) and `server/windows/` (the
installer, which GitHub Actions builds, installs and tests on Windows). To run it on any system:

    ./gradlew :server:run --args=/path/to/data

## Build

Needs JDK 17 or newer and the Android SDK (platform 36), and [Go](https://go.dev) for the Windows server.

    ./gradlew testDebugUnitTest assembleDebug :server:test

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
