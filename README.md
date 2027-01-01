# Privacy Pilot

Android 12+ privacy controls for GrapheneOS and other phones using **[Shizuku](https://shizuku.rikka.app/)**: no root, no device owner.

## Features

- **Lock**: when the phone locks on your home Wi-Fi, turns off location, camera and microphone. They come back on when you unlock. Allowed apps turn their sensor back on when opened, and a ringing call turns the mic on. Choose toggles, app-ops, both, or permission revocation.
- **Virtual blocking**: blocked apps get a blank camera, a silent mic or a fake location instead of being denied, and keep their permissions. Works as a block list or as an "all except" whitelist.
  - **Per-app choices**: the Apps tab sets Ask / Allow / Block for each app.
  - **Prompt**: an on-screen prompt offers access now or always, or keeps the app blocked.
- **GPS**: fake location with an OpenStreetMap map.
  - Choose a fixed map point or enter latitude and longitude. Random modes cover an area around the pin (0.1–20,000 km), one of 40 cities, or the entire globe including oceans.
  - Random modes default to one point per mock session. Tap **Change** to set a preset or a whole number of seconds, minutes, or hours from one second to 365 days. The interval is shared across random modes. Fixed mode ignores it.
  - **Pick another point now** restarts the countdown. The GPS page shows the current mock coordinates and time remaining. Android can delay updates during sleep. The first update after a missed interval picks one new point.
  - Android mock location is device-wide. Foreground app rules decide whether mocking is active. Returning from real to mock location starts a new session.
- **Status**: setup checks and reminders.
- **Shortcuts**: Quick Settings tiles (fake location, virtual block, and separate mic, camera and location block) and a home-screen widget.
- **Backup / restore**: all settings to a JSON file, from the ⋮ menu.

Private DNS and existing connection history are left unchanged. Backups skip former DNS and logging settings.

## Requirements

- Android 12+ (minSdk 31, targetSdk 35)
- Shizuku running, with permission granted to Privacy Pilot
- Optional:
  - On GrapheneOS, the **Network** permission for map tiles

## Build

JDK 17 and the Android SDK (platform 35). The release build is unsigned unless you sign it yourself.

```bash
./gradlew assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease    # unsigned release
```


Signing keys (`*.jks`) are kept out of this repository by `.gitignore`.
