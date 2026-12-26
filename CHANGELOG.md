# Changelog

Versions follow [semantic versioning](https://semver.org): new features raise the middle number,
fixes the last one.

## 0.37.0 - 2026-12-26

- The app plays recordings with the same controls as the PC's page: rewind, 10 seconds back and forward, picture by picture, speed from ¼ to 8 times, zoom, and save a photo. They work for recordings on the PC, on the camera's memory card and for clips on this phone
- A timeline to drag, with the detections on it. Two fingers show more or less of the day. Buttons jump to the detection before or after, or to the clip before or after
- Recordings on the PC play as one day without a break. A detection has a button to show it in the recording
- Marks objects: as the PC noted them, or found by the phone itself in recordings on the memory card and clips
- Save any part of a recording to the Gallery. The PC can convert it so that it plays everywhere. Not for the memory card of Lorex cameras, which only send their recordings as a stream; these cannot be rewound either

## 0.36.0 - 2026-12-26

- Windows server: live view of each camera on its page. Zoom with the wheel, two fingers or a double click, up to 12 times. It fetches the sharp picture when you zoom in, and shows the objects it sees
- Draw where to trigger and where to ignore, and up to four trip wires, right on the live picture
- Choose exactly what to detect, from all 80 kinds of object the models know
- Faces and license plates can alert each time. Flag a plate, with a note such as "Neighbor", to be alerted whenever it is read. Flagged faces and plates are not deleted with the others. Faces are not recognised: the server does not know whose they are
- A new Recordings tab: a timeline of the day with all detections, play, rewind, 10 seconds back and forward, picture by picture, speed from ¼ to 8 times, jump to a time or to the detection before or after, zoom, and save a photo
- Marks objects in recordings made from this version on
- Export any part of the recordings as a clip, also converted so that it plays everywhere
- Recordings in H.265 now play in every browser: the server converts them where the browser cannot

## 0.35.0 - 2026-12-26

- Windows server: its page now has tabs: Cameras, Events, Detection, Phones, Storage, Email and Updates. A dot shows where something is wrong or new

## 0.34.0 - 2026-12-26

- Windows server: add cameras on the PC's own page, without a phone. It can find them on your network, tries out the login and works out the type and streams
- The page shows what each camera sees now, and plays its recordings by day and time
- Choose on the page what each camera detects: objects, motion and kinds of sound
- Looks for new versions, and downloads and installs them when you choose so on the page. This update still has to be installed by hand
- Shows when a camera refused the login, and tries again after you correct it

## 0.33.0 - 2026-12-26

- Windows server: a spare folder takes over when the first one is missing, broken or full, for example because a USB drive was unplugged. It changes back by itself, and recordings in either folder can be watched
- Recordings and detections can be deleted after a number of days
- Copies in the cloud: photos and clips, and if you like faces, plates and all recordings, go to OneDrive, Dropbox, Google Drive, S3 storage, WebDAV such as Nextcloud, or a shared folder of a NAS. What could not be copied is copied later
- Email when something is detected, with photos, and when a camera, the storage or the copies fail. You choose the cameras, the time between two emails and hours without any
- App: also shows when copies or emails fail

## 0.32.0 - 2026-12-26

- Windows server: a choice of stronger models on its page, under Detection. Strong and Strongest find smaller and partly hidden objects, and the page shows how fast they are on your PC. The strong sound model recognises more
- Objects are followed: one clip and alert per visitor, however long they stay. The page shows how long each was in view and the way it went. Can be switched off for each camera
- Can save a picture of each visitor's face and read license plates, for the cameras you choose. Plates can be searched. Both are off at first, stay on your PC and are deleted after 30 days, or as many as you set
- Kinds of objects, how sure to be and the sensitivity for sounds can be set on the PC for each camera
- App: shows the faces and plates from the PC, and how long something was in view
- The installer is larger, because the models come with it

## 0.31.0 - 2026-12-26

- Windows server: detects sounds such as talking, barking, vehicles and alarms, with each camera's own sound settings and sensitivity. A sound makes a clip and an alert with a photo, like on the phone
- Install the new `IPCameraServer-Setup.exe` over the old one. Phones stay connected and nothing has to be set up again

## 0.30.0 - 2026-12-26

- New: a server for Windows 11 that records the cameras around the clock and does the detection in the phone's place. Install `IPCameraServer-Setup.exe` from the release, then connect the phone under **Windows server** in the menu
- The PC uses each camera's own detection settings, zones, trip wires and motion settings, and always the more accurate detection model
- Alerts with photos come from the PC while the phone is on the home network, also with the app closed
- Recordings has a **PC** tab with the detections and the recordings around the clock
- Not on the PC yet: detection of sounds

## 0.29.0 - 2026-12-26

- Trip wires: draw up to four lines across a camera's picture. Objects then save clips and send alerts only when they cross a line, both ways or just one way
- Lines are drawn on the same page as the detection zone, and shown in full screen

## 0.28.0 - 2026-12-26

- Motion detection: saves clips or photos and sends alerts when the picture changes, whatever it is that moves. It can be used with or without object detection, also with the app closed
- Two sliders for how large and how strong a change must be. Full screen shows how much changes, to help choose
- Changes of the whole picture, such as the switch to night vision, are left out unless wanted, and so is what lies outside the detection zone

## 0.27.0 - 2026-12-26

- Detection zones: paint over the parts of a camera's picture to ignore, such as a street or sidewalk. Objects there save nothing and send no alerts
- Objects outside the zone have gray boxes, and are not in the count
- With motion-only detection, movement outside the zone no longer starts object detection, which saves battery

## 0.26.0 - 2026-12-25

- Alerts: a notification with a photo when something is detected or heard, also with the app closed if closed-app detection is on. Turn them on in a camera's menu or detection settings
- A tap on an alert opens the clip or photo, or the live view while the clip is still being recorded
- A wait between alerts for each camera, and quiet hours for all cameras

## 0.25.0 - 2026-12-25

- Parked cars and other things that stay still no longer save clip after clip. A car that arrives or leaves still does
- A switch for this in each camera's detection settings, on by default
- Fixed: the Recordings page said that detection was off when only sound detection was on

## 0.24.0 - 2026-12-25

- Sound detection: talking, shouting, crying, dogs, cats, birds, vehicles, horns and alarms, doorbells and knocking, and breaking glass
- Low, medium or high sensitivity for each kind of sound, and a setting to ignore quiet sounds
- Sounds save clips or photos like objects do, also with the app closed, and can be filtered on the Recordings page

## 0.23.0 - 2026-12-25

- Clips saved by object detection have sound, if the camera sends it, also with the app closed
- A switch for this in each camera's detection settings, on by default
- Fixed: the view kept loading forever if a camera was slow to start. It now connects again

## 0.22.0 - 2026-12-25

- Cameras that can pan, tilt or zoom get a Move camera button in full screen, with arrows and zoom buttons to hold
- Going to positions saved in the camera, and saving new ones
- A switch for these controls in each camera's settings

## 0.21.0 - 2026-12-25

- Recordings made with the Record button have sound, if the camera sends it, also while the app is muted

## 0.20.0 - 2026-12-25

- The full-screen view has a Record button, a Save screenshot button and the camera's menu. Recordings and screenshots go to the Recordings page and the Gallery
- Turning detection on or off in the full-screen view now changes the camera's setting
- Going back from Recordings or Edit returns to the full-screen view if it was opened there

## 0.19.0 - 2026-12-25

- Battery saver: "Only at set times" runs detection with the app closed between two times each day
- Battery saver: "Only when something moves" looks for objects only while the picture changes. Clocks drawn by the camera are ignored

## 0.18.0 - 2026-12-25

- New Battery saver in the main menu, for detection with the app closed
- Pause away from home Wi-Fi: on unless turned off. It pauses without Wi-Fi, or when no camera answers, and goes on by itself
- Only while charging: off unless turned on

## 0.17.0 - 2026-12-25

- Each camera's menu can turn detection with the app closed on and off
- Recordings and Saved clips can be filtered by object, type, camera, date and time of day, and sorted oldest or newest first. Memory card recordings can be filtered by time of day and sorted

## 0.16.0 - 2026-12-25

- On the Cameras page, each camera's buttons are now in one menu behind three dots, in every layout. The video-only layouts have it in a corner of the picture

## 0.15.0 - 2026-12-25

- Saved clips have Play, Rewind 5 seconds and Next frame buttons, and a position slider
- Save to Gallery copies a clip or photo out of the app, where the storage limit does not reach it
- Saved clips shows how much of each camera's storage is used, and that new files replace the oldest when it is full
- The camera type is no longer a setting. The app tries the other makes' stream paths by itself and remembers the one that works
- A camera without a name is named after its address

## 0.14.3 - 2026-12-25

- Fixes the crash on phones such as the Galaxy S25 Edge while detections are being saved. The app read video pictures in a way those phones do not allow
- Fixes a crash when a camera sends an unexpected message while a recording plays
- The last crash report stays in the menu, so it can still be shared later
- App updates work without a GitHub token, and say that the app closes to install
- Auto-detect and object detection show unexpected errors instead of crashing

## 0.14.2 - 2026-12-25

- The name of a new camera starts out blank. Left blank, the camera is named after its type, or by the name it gave when it was found

## 0.14.1 - 2026-12-25

- After a crash, the app opens on a report of what happened that can be shared, before starting any camera
- Fixes a crash when background recording is on and the phone is busy as the app opens or a camera is changed
- Fixes a crash when a camera sends a control message the app does not know. It now reconnects
- Fixes crashes when memory runs out while recording, when a memory card lists a recording twice, and when a phone's video decoder hands out pictures that background recording cannot read
- Background recording no longer restarts the app over and over if it keeps crashing

## 0.14.0 - 2026-12-24

- Recordings has two tabs: detections saved on this phone, and the camera's memory card. They look different: phone clips have a picture and a green outline
- Every camera has a Recordings button, and a camera that saves nothing offers one button to start

## 0.13.0 - 2026-12-24

- Press and hold a camera on the Cameras page, then drag it, to change the order
- A layout button at the top right steps through large, grid, large video only and grid video only

## 0.12.1 - 2026-12-24

- Detections are saved by the open app when background recording is on but cannot reach the camera. Before, nothing was saved
- Saved clips shows what each camera saves, or why it does not
- The preview says why a clip could not be saved, or that background recording has a problem

## 0.12.0 - 2026-12-24

- Cameras can keep detecting and recording while the app is closed or the screen is off, set per camera on the Detect tab
- Background recording starts again after the phone restarts or the app updates

## 0.11.0 - 2026-12-24

- Detections can save a photo or video clip on the phone. Choose the objects, clip length, seconds before the detection, wait, HD and a storage limit on the Detect tab
- Saved clips screen in the menu, to play, share and delete them

## 0.10.0 - 2026-12-24

- The detection count moved to the upper left, and the Detect tab can put it in any corner or hide it

## 0.9.0 - 2026-12-24

- Recordings screen: browse the camera's memory card by day and play recordings (Lorex/Dahua and Reolink)
- Web port setting, used to list recordings
- Buttons use icons; press and hold one to see what it does
- Deleting a camera asks first

## 0.8.0 - 2026-12-24

- Auto-detect on the Connection tab works out the camera's port, type and streams
- A Detect button on each camera in the list turns object detection on or off, and previews show the boxes
- Changing settings that do not affect the connection no longer restarts the video

## 0.7.0 - 2026-12-24

- Reolink camera type (such as the RLC-812A) with HD and SD streams; older path spellings are tried automatically
- Cameras found on the network that name themselves as Reolink are set up as Reolink

## 0.6.0 - 2026-12-24

- Object detection in the full-screen view, run on the phone (EfficientDet-Lite0 or Lite2)
- Detect tab: on or off, model, confidence, number of boxes, frames per second and object types
- The app now supports 64-bit ARM phones only

## 0.5.0 - 2026-12-24

- Find cameras can search an address range, such as 192.168.x.x, with progress and a Stop button
- Search results are sorted by full address

## 0.4.0 - 2026-12-24

- Per-camera picture flip, left to right and upside down

## 0.3.1 - 2026-12-24

- Find cameras waits longer for each address and covers networks of up to 1022 addresses
- Find cameras shows the phone's address and the range it is searching

## 0.3.0 - 2026-12-24

- Add camera, Find cameras and App updates are in a menu at the top right
- Pinch or double-tap to zoom the full-screen view
- Find cameras on the local network (ONVIF discovery and a scan of the RTSP port)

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
