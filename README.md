# Face Finder

Offline Android app: give it a few photos of a person, it finds every photo of them on the phone, including hidden folders, and lets you delete, copy, share or export them in bulk.

## Build and install

1. Android Studio: File > Open > the `FaceFinder` folder (or drag the folder onto the Android Studio Dock icon).
2. Wait for Gradle sync, plug in the phone (USB debugging on), press Run.

Needs Android 11+. Uses the same toolchain as Gallery Sweep.

## How to use

1. **Setup screen** (first launch): tap Grant all. Photos and Notifications are required; All files access, battery and the iQOO background screen are strongly recommended. The first scan starts automatically after Continue.
2. **1 Person**: add 3 to 5 clear photos of the person. If a photo has several faces, tap the right one.
3. **2 Scan**: watch progress. The scan runs in a foreground service with a permanent notification (progress bar, speed, time left, Stop button). Swipe the app away or turn the screen off; it keeps going. Only new photos are scanned after the first run.
4. **3 Results**: every matching photo, best first, with a match %. Hidden-folder photos carry a yellow HIDDEN tag and have their own filter. Long press to select, then Share, Copy (to Pictures/Face Finder/<name>), Export (.zip), Not them, or Delete.

Tips: if strangers show up, raise Match strictness. If photos are missing, lower it a little, or open a correct result and tap "Use as reference" (each extra angle finds more).

## How it works

- Face detection: Google ML Kit (bundled, offline). Thorough mode finds small and side-on faces.
- Recognition: FaceNet-512 (TensorFlow Lite, Apache 2.0, from shubham0204/FaceRecognition_With_FaceNet_Android). Faces are rotated upright using the eyes before fingerprinting.
- Every face's fingerprint is saved in an index, so the slow part (scanning) happens once and searching any person after that takes under a second. Changing strictness is instant.
- 3 parallel workers, each with its own detector and model.

## Reliability

- Foreground service (`specialUse` on Android 14+, so no 6-hour limit), `stopWithTask=false`, partial wake lock.
- Index file is append-only with a CRC on every record: a kill mid-write loses at most one photo, and the damaged tail is cut off on the next start. Covered by unit tests.
- If Android or iQOO kills the process anyway, the scan resumes from where it stopped when the app is opened again (and Android may restart it on its own).
- Each photo has a 30 s timeout; unreadable or huge files are skipped and not retried until they change.
- iQOO/vivo: also allow Autostart and background power for the app, and lock it in Recents (swipe down on its card).

## Privacy

- INTERNET permission removed in the manifest. Nothing leaves the phone.
- `allowBackup="false"`, so the face index never goes to Google backups.

## Known limits

- Accuracy is good, not Google Photos level. Weak on: faces under about 40 px, strong side profiles, sunglasses or masks, childhood photos of adults, lookalike relatives.
- Photos only (no videos).
- Can't see other apps' private storage (Instagram cache, WhatsApp backups). WhatsApp/Telegram images in shared storage are covered.
- Gallery thumbnail caches (.thumbnails) and trashed files are skipped on purpose to avoid duplicates.
- Deleting removes files from the phone only, not from Google Photos or other cloud backups.

## Tests

`./gradlew test` runs the index and matching tests (crash recovery, corruption, compaction, scoring).
