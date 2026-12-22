# Privacy Lock

An Android privacy app for **GrapheneOS** (or any Android 12+ phone) that does its work through **[Shizuku](https://shizuku.rikka.app/)**: no root, no device owner.

## Features

- **Lock**: when the phone locks on your home Wi-Fi, turns off location, camera and microphone. They come back on when you unlock. Allowed apps turn their sensor back on when opened, and a ringing call turns the mic on. There are several mic/camera blocking methods to choose from: system toggles, per-app app-ops, both, or permission revoke.
- **Virtual blocking**: blocked apps get a blank camera, a silent mic or a fake location instead of being denied, and keep their permissions. Works as a block list or as an "all except" whitelist.
  - **Per-app choices**: the Apps tab sets Ask / Allow / Block for each app.
  - **Prompt**: an on-screen prompt offers access now or always, or keeps the app blocked.
- **Ads (ADNS / Private DNS)**: switches ad blocking by connection (mobile data, listed Wi-Fi, other Wi-Fi). It sets Private DNS to NextDNS/ADNS, a custom DNS host, or Off/Automatic. A live "Right now" readout shows what it detects.
- **Log**: per-app list of the domains each app connects to, for user and system apps. Connections are read from `/proc/net` and named from NextDNS logs.
- **GPS**: fake location with an OpenStreetMap map.
  - Modes: a fixed point, random near the point, or a random city.
  - Each app can get your real or the fake location.
- **Status**: a checklist of everything the app needs, with reminders.
- **Shortcuts**: Quick Settings tiles (fake location, virtual block, and separate mic, camera and location block) and a home-screen widget.
- **Backup / restore**: all settings to a JSON file, from the ⋮ menu.

## Requirements

- Android 12+ (minSdk 31, targetSdk 35)
- Shizuku running, with permission granted to Privacy Lock
- Optional:
  - [ADNS](https://github.com/eyalm/adns) for ad blocking
  - A NextDNS API key for domain names in the Log tab
  - On GrapheneOS, the **Network** permission for NextDNS and map tiles

## Build

JDK 17 and the Android SDK (platform 35). The release build is unsigned unless you sign it yourself.

```bash
./gradlew assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease    # unsigned release
```

To build in a NextDNS API key, add it to `local.properties` (never committed):

```properties
nextdns.key=YOUR_NEXTDNS_API_KEY
```

Without it, enter the key in the app: Status tab, or Log → NextDNS settings.

Signing keys (`*.jks`) are kept out of this repository by `.gitignore`.
