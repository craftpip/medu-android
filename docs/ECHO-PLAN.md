# MĒDU Echo on Android: hear the desktop's sound over the music, with minimal latency

**Status (2026-11-19):** the Android receiver is built and unit-tested, but **not yet tried end to end**: the server side (`/backend/v1/echo*`) doesn't exist yet. The app checks `live_audio` in `/backend/v1/capabilities` and stays idle until the server offers it.
- **Code:** `player/EchoProtocol.kt` (pure: packets, AES-GCM, replay window, jitter buffer) and `player/Echo.kt` (control socket, UDP/relay, AudioTrack, Wi-Fi lock).
- **UI:** `ui/EchoBanner.kt`, and Settings → MĒDU Echo.
- **Protocol, latency budget and server side:** `medu-server/plans/echo.md`. Read that first.
- **Desktop:** `medu/docs/ECHO-PLAN.md`.

**Android only receives.** The desktop is the sender: it streams **whatever it is playing** (its system audio). Streaming out of Android is **not for now**: no capture, no extra permission and no extra foreground service in this version. The protocol allows adding it later.

A live stream from the desktop **plays automatically, mixed over the music**. ExoPlayer and the queue are never paused, ducked or otherwise touched.

**Latency target:** about **30–60 ms** from the desktop's sound to the phone's speaker on the LAN.

## Receiver (about 1.5 days)

**New file `player/Echo.kt`, owned by `PlaybackService`:**

1. **Control socket.** When `meduProbe()` is true, open `WS /backend/v1/echo/socket` with OkHttp's `newWebSocket` and the normal `JellyfinAuth.header`.
   - Send `hello {udp: true, codecs: ["pcm_s16le", "opus"], rates: [48000], low_latency: <see 4>}`.
   - Send a ping every 25 s, and reconnect with backoff, or immediately when `ConnectivityManager` reports the network is back.
   - **Opus is decode-only.** Android's built-in Opus decoder works on every version the app supports (Android 8, minSdk 26). The encoder needs Android 10, but we never encode.
2. **On `echo.offer`:** check the setting first:
   - **Automatically:** join;
   - **Ask first:** a heads-up notification with Listen / Ignore;
   - **Off:** ignore it.

   **To join:**
   - Open a `DatagramSocket` and set `trafficClass = 0xB8` (DSCP EF), so Wi-Fi sends the packets in the voice queue.
   - Send PROBE packets to the desktop's candidates every 20 ms, and post `echo.answer` with our Wi-Fi address.
   - **Fallback:** if no packet arrives within 1 s, use the relay `WS /backend/v1/echo/{S}/listen` (OkHttp), and mark the banner "relayed".
3. **Receive thread:** a dedicated thread at `THREAD_PRIORITY_URGENT_AUDIO`, doing a blocking `receive`.
   - Check the tag, decrypt with `javax.crypto` `AES/GCM/NoPadding` (hardware-accelerated), and reject replays.
   - Push each frame into the **adaptive jitter buffer**, using the AUDIO_REPEAT packet when the original was lost or is a duplicate, (see the server plan, section 5), which starts at 5 ms and is capped at 30 ms.
4. **Low-latency output (the key part):**
   - **`AudioTrack`** with `PERFORMANCE_MODE_LOW_LATENCY` (Android 8+), `AudioAttributes(USAGE_MEDIA, CONTENT_TYPE_MUSIC)`, `ENCODING_PCM_16BIT`, `CHANNEL_OUT_STEREO`, `MODE_STREAM`.
   - **Use the device's native rate** (`AudioManager.getProperty(PROPERTY_OUTPUT_SAMPLE_RATE)`, nearly always 48 kHz) and a buffer of `PROPERTY_OUTPUT_FRAMES_PER_BUFFER` × 2. A rate mismatch knocks Android off its low-latency mixer path. If the native rate isn't 48 kHz, resample in the receive thread and report `low_latency: false`.
   - **The writer thread** pulls 5 ms from the jitter buffer and calls `write(…, WRITE_BLOCKING)`, so the track's own buffer stays shallow.
   - **It never requests audio focus.** ExoPlayer is built with `handleAudioFocus = true` (`PlaybackService.kt:82`); a focus request would pause or duck the music. Without one, Android mixes the two, and the music plays at full volume.
   - **Check that the fast path is in use:** after starting, compare `AudioTrack.getPerformanceMode()` and `getBufferSizeInFrames()`. If the low-latency path was refused, which happens on some budget phones, still play, but tell the desktop through the PONG latency figure.
   - **Upgrade option, if measured latency is still high:** Oboe/AAudio through a small NDK module. That's a real build-system cost, so only add it if `AudioTrack` falls short.
5. **Wi-Fi lock:** while a stream is active, hold `WifiManager.createWifiLock(WIFI_MODE_FULL_LOW_LATENCY)` on Android 10+, or `WIFI_MODE_FULL_HIGH_PERF` below that. Wi-Fi power save is the biggest source of bursty delay on phones. Release it the moment the stream ends.
6. **Latency readout:** answer the desktop's PINGs with PONGs that include our buffer depth and output latency, measured from `AudioTrack.getTimestamp`.
7. **End:** `BYE`, `echo.end`, or 2 s with no packets. Fade out over 5 ms, `stop()`, `release()`, and release the Wi-Fi lock.

## UI

- **Banner:** a 🔴 "Echo from Work PC · 42 ms" banner above `MiniPlayer` and at the top of `NowPlaying`, with a level meter, volume (`audioTrack.setVolume`), mute and **Leave**.
- **Banner notes:** "relayed · higher delay" on the relay. "Bluetooth adds delay" when the route is a Bluetooth device, detected with `AudioManager.getDevices(GET_DEVICES_OUTPUTS)`; type `TYPE_BLUETOOTH_A2DP` means a Bluetooth route.
- **Notification:** the media notification gets a "Leave live audio" action, through a custom `SessionCommand`.
- **Settings page: Settings → MĒDU Echo:**
  - **Play Echo from my computers:** Automatically / Ask first / Off.
  - **Delay vs. smoothness:** "Lowest delay" (jitter buffer 5–15 ms) / "Balanced" (default, 5–30 ms) / "Smooth" (20–80 ms, for weak Wi-Fi).
  - **Preferred quality:** "Lossless when possible" (default; PCM on Wi-Fi) / "Save data" (asks the sender for Opus, also used automatically on mobile data). Sent in `hello` as the order of `codecs`.
  - **Echo volume:** default overlay volume, separate from the music.
  - **Send from this phone:** shown greyed out with "Streaming this phone's sound isn't supported on Android yet."

## Background limits

Say this honestly in the setting's description:
- **Works when** the app is open, or the music service is running (playing, or recently paused), because the control socket lives in `PlaybackService`.
- **Doesn't work when** the app is fully closed and idle: Android 12+ doesn't let a background socket message start a foreground service, and the fix would be Google's push service (FCM).
- **The sender sees it:** the desktop's picker shows such a phone as "offline", so the failure is visible, not silent.

## Edge cases

- **Phone call:** pause the overlay while a call is active (`AudioManager` mode), and resume it after.
- **Two incoming streams:** two overlay tracks, mixed (at most 2, per the server's limit).
- **Headphones or Bluetooth connect or disconnect:** the track follows the route. Rebuild it if it reports an error, then check the performance mode again.
- **Doze or screen off:** fine while the music service is in the foreground, and the Wi-Fi lock keeps the radio responsive.

## Tests

- **Unit tests (JVM):**
  - packet decoding, plus GCM round-trip, tamper rejection and replay rejection;
  - the jitter buffer: starts at 1 frame, grows under jitter, shrinks when delivery is smooth, uses the repeat packet for a lost packet and ignores duplicates;
  - the Opus decode path, with a recorded fixture.
- **`MockWebServer` WebSocket:**
  - an offer leads to probes, an answer, and then the relay if UDP stays silent;
  - the setting Off sends nothing;
  - `echo.end` tears it down.
- **Manual:**
  - the server's `tests/echo_send.py` plays a WAV file over music on the phone, and the music doesn't pause or duck;
  - a video playing on the desktop is heard on the phone, under 60 ms on the readout on Wi-Fi, in stereo;
  - with the screen off and music playing, the phone still receives;
  - a phone call mid-stream is handled cleanly;
  - with a Bluetooth headset, the banner warns about the delay.

## Wire details fixed by the Android receiver

The server plan leaves these open. The desktop sender and the server should use the same:

- **Byte order:** every integer is big-endian; PCM samples are little-endian s16, as the codec name says.
- **GCM nonce (12 bytes):** `tag (4) | type (1) | direction (1) | 0x00 0x00 | seq (4)`.
  - **Direction:** 0 = sent by the sender, 1 = sent by a receiver.
  - **Why:** a receiver's PROBE, PONG and BYE never reuse a sender nonce under the shared stream key.
  - **Sequence counters:** each side keeps its own `seq`, starting at 0.
- **Additional data:** the 12-byte plain header is the GCM additional authenticated data.
- **Silence:** an AUDIO frame with `flags` bit 0 set has a 4-byte body (the timestamp) and no samples.
- **PONG body:** `u64` (the PING's sender clock, echoed) `| u16` (jitter-buffer depth, ms) `| u16` (output latency, ms).
- **Frame number:** `timestamp / (rate × frame_ms / 1000)`.
- **Replay window:** kept per packet type, because AUDIO and AUDIO_REPEAT are counted separately.
- **`echo.offer` fields:**
  - **`key`:** 32 hex characters or base64 of 16 bytes.
  - **`tag`:** an integer.
  - **`from_name`:** optional, shown in the banner. Without it, the banner shows `from`.
- **`hello` additions:**
  - `"send": false`: Android doesn't send.
  - `"accept": "auto" | "ask" | "off"`: lets the desktop's picker show "turned off".
