# Fire Local Player
A lightweight Android app + Home Assistant custom integration that turns Android devices into **fast local audio endpoints** for Home Assistant.

It was built for low-latency playback on devices like:

- Amazon Echo / FireOS devices
- Android TV / Google TV streamers
- other Android devices that can run a small background service

Instead of using cloud TTS or Google Cast, the app runs a local HTTP service on the device and Home Assistant sends audio URLs directly to it.

This gives:

- very fast local playback
- much lower latency than Cast / Alexa cloud TTS
- Home Assistant `media_player` support
- `chime_tts` compatibility
- volume and mute control
- boot auto-start

---

## Features

### Android app
- Runs a local HTTP server on port `8099`
- Plays audio URLs with Android `MediaPlayer`
- Starts automatically on boot
- Runs as a foreground service for stability
- Exposes health/status data
- Supports:
  - play
  - stop
  - volume set
  - mute
  - restart service
  - status / ping

### Home Assistant integration
- Adds the device as a real `media_player`
- Supports:
  - `media_player.play_media`
  - `media_player.media_stop`
  - `media_player.volume_set`
  - mute
- Resolves `media-source://` URLs automatically
- Works with `chime_tts`
- Creates a proper Home Assistant device entry
- Supports multiple devices (one config entry per device)

---

## Architecture

    Home Assistant
       ↓
    custom integration (media_player)
       ↓ HTTP
    Android app on device
       ↓
    MediaPlayer / local speaker

The Android app exposes endpoints like:

- `GET /status`
- `GET /ping`
- `POST /play`
- `POST /stop`
- `POST /volume`
- `POST /mute`
- `POST /restart_service`

---

## Requirements

### Android app
- Android 5+ worked for FireOS / Echo testing
- Android 11/12 also tested successfully on Android TV streamers
- Device must allow sideloaded APK installation
- On some FireOS devices, root may be required to allow third-party APK installs

### Home Assistant
- Home Assistant with support for custom integrations
- Access to `/config/custom_components/`

---

## Android app installation

### 1. Build the APK
Open the Android project in Android Studio and build the APK.

Typical debug APK output:

    app/build/outputs/apk/debug/app-debug.apk

### 2. Install the APK
Using ADB:

    adb install -r app-debug.apk

If needed:

    adb push app-debug.apk /sdcard/Download/app-debug.apk
    adb shell pm install -r /sdcard/Download/app-debug.apk

### 3. Launch the app once
Start the app manually once after install.

You can also launch with ADB:

    adb shell am start -n com.yeheskel.firelocalplayer/.MainActivity

After first launch, the background service should start automatically.

### 4. Verify it works
From another machine on the same network:

    curl http://DEVICE_IP:8099/status

Expected example:

    {
      "status": "ok",
      "device_id": "flp-aca1093607e530c6",
      "device_name": "AEORK",
      "manufacturer": "Amazon",
      "model": "AEORK",
      "app_version": "1.0",
      "ip": "192.168.2.40",
      "service_running": true,
      "server_running": true,
      "state": "idle",
      "volume": 0.43,
      "muted": false,
      "url": "",
      "uptime_ms": 302383,
      "last_request_ms": 1773097512475,
      "last_play_started_ms": 0
    }

---

## Android app behavior

### Auto-start
The app starts automatically on boot using a `BOOT_COMPLETED` receiver and foreground service.

### Foreground service
The app runs as a foreground service so Android is less likely to kill it.

### Volume handling
- `volume` in `/play` is optional
- if a volume is supplied, the app sets device volume before playback
- if no volume is supplied, playback uses the current device volume

### Streamer standby behavior
On some Android TV streamers, standby mode may appear as:

- `volume = 0`
- `muted = true`
- `state = idle`

The Home Assistant integration can treat specific manufacturers (for example `SDMC`, `Haier`) in that state as effectively `OFF`.

---

## Home Assistant integration installation

Create this folder structure:

    /config/custom_components/fire_local_player/
        __init__.py
        manifest.json
        const.py
        config_flow.py
        media_player.py
        translations/
            en.json

Copy the integration files into that folder.

Then restart Home Assistant.

---

## Add a device in Home Assistant

1. Go to **Settings → Devices & Services**
2. Click **Add Integration**
3. Search for **Fire Local Player**
4. Fill in:
   - Friendly name
   - Host (device IP)
   - Port (`8099`)

Example:

- Name: `Bedroom Echo Spot`
- Host: `192.168.2.40`
- Port: `8099`

Home Assistant will create:

- a device entry
- a `media_player` entity attached to that device

---

## Options

After adding the device, use the integration **Options** to configure:

- Friendly name
- Poll interval (seconds)

---

## How playback works

### Normal `play_media`
Example service call:

    action: media_player.play_media
    target:
      entity_id: media_player.bedroom_echo_spot
    data:
      media_content_type: music
      media_content_id: "https://example.local/sound.mp3"

### `chime_tts`
This integration supports Home Assistant media-source URLs, so `chime_tts` works.

Example:

    action: chime_tts.say
    data:
      chime_path: /config/www/chime_tts/home.mp3
      cache: true
    target:
      entity_id: media_player.bedroom_echo_spot

The integration resolves `media-source://...` URLs into a real playable URL before sending them to the Android app.

---

## Supported behavior

### Supported
- play URL
- stop
- volume set
- mute
- Home Assistant media source resolution
- low-latency local playback
- multiple devices
- device entry in HA
- proper `media_player` entity
- boot auto-start

### Not supported
- speaker grouping / join
- synchronized multi-room playback
- media queue
- pause / resume / seek
- browse media
- Cast-style handoff
- resume previous playback after interruption

This project is designed primarily for:

- low-latency alerts
- TTS / chimes
- local announcement playback

---

## Multiple devices

Yes, multiple devices are supported.

Current design:
- one Home Assistant config entry per device
- one `media_player` entity per device

This is simple, robust, and works well for a handful of devices.

Example devices:
- `media_player.bedroom_echo_spot`
- `media_player.living_room_streamer`
- `media_player.kitchen_streamer`

---

## Streamer standby logic

For some streamers, especially manufacturers such as `SDMC` and `Haier`, standby mode may not actually stop the app.

In that case the app may still report `status: ok`, but with:

- `state = idle`
- `muted = true`
- `volume = 0`

The integration can infer that this means the device is effectively `OFF` for playback purposes.

In that state:
- Home Assistant shows the player as `OFF`
- playback attempts are skipped
- no wake-up is attempted from this integration

If you want wake-up behavior, use the Android TV integration separately.

---

## Example endpoints

### Status

    curl http://DEVICE_IP:8099/status

### Ping

    curl http://DEVICE_IP:8099/ping

### Play

    curl -X POST http://DEVICE_IP:8099/play \
      -H "Content-Type: application/json" \
      -d '{"url":"https://example.local/test.mp3"}'

### Play with volume

    curl -X POST http://DEVICE_IP:8099/play \
      -H "Content-Type: application/json" \
      -d '{"url":"https://example.local/test.mp3","volume":0.4}'

### Stop

    curl -X POST http://DEVICE_IP:8099/stop

### Volume

    curl -X POST http://DEVICE_IP:8099/volume \
      -H "Content-Type: application/json" \
      -d '{"level":0.5}'

### Mute

    curl -X POST http://DEVICE_IP:8099/mute \
      -H "Content-Type: application/json" \
      -d '{"muted":true}'

---

## Troubleshooting

### Home Assistant says "Failed to connect"
Check:

- the device is reachable from the HA host
- the `/status` endpoint works from the HA machine itself
- the port is entered as an integer, not `8099.0`

Test from the HA host:

    curl http://DEVICE_IP:8099/status

### Device shows unavailable
Check:

- the app is actually running
- `/status` returns `status: ok`
- the service is auto-starting after reboot

### `chime_tts` does not play
Make sure the integration resolves `media-source://...` URLs properly and the Android app can reach the final URL.

### App installs on one device but not another
Possible reasons:
- sideloading disabled
- APK install restricted by device policy
- FireOS-specific restrictions
- root required on some Echo / FireOS devices

---

## Notes for FireOS / Echo devices

On some Amazon devices:
- plain ADB may not be enough to install third-party APKs
- root may be required
- TWRP / Magisk / dm-verity-disabler steps may be needed depending on firmware/device

This project itself does not require root on normal Android devices, but some FireOS devices are more restrictive.

---

## Why this exists

Many devices are slow when using:
- Google Cast
- cloud Alexa TTS
- app handoff via Cast receivers

This project avoids those delays by playing audio directly on the device through a small local HTTP service.

That makes it useful for:
- missile alerts
- doorbell chimes
- TTS announcements
- emergency notifications
- fast HA automations

---

## Design notes

This project is intentionally focused on **fast local playback**, not on implementing every advanced `media_player` feature.

It is best thought of as:

- a very fast local audio endpoint
- exposed cleanly as a Home Assistant `media_player`

It is **not** intended to replace fully featured ecosystems like Sonos, Chromecast, or grouped synchronized speakers.


Built for Home Assistant + Android low-latency playback use cases.
