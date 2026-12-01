# BYD's official Android Auto receiver compared with DiAuto

Status: research, 2026-12-01. Parked; nothing here is implemented yet. Source: the DiLink 3 Tang's
system app `com.google.android.projection.sink` (BYD build, system uid, `persistent`) and its native
library `libgalreceiver_jni_v1.so`, decompiled with jadx (anonymous classes from `dexdump`) and
disassembled with `llvm-objdump`. The dump is not in the repo. Paths: OFF = the decompiled
`com/google/android/projection/...`, DA = `vendor/diauto/app/src/main/java/com/andrerinas/openheadunit/`.
V = verified in code, I = inferred. Measurements are from `FrameTrace` (`PERF frame` lines,
LEDGER.md 2026-12-01).

## Measured with CarLink at home (V)

- Car decode and display: 70-80 ms per frame, hardware decoder, SurfaceView as an HWC DEVICE layer.
- Link: 1-5 s delays, the link silent ~20 % of each 30 s, gaps up to 3.5 s. The car's single radio
  hops between its 2.4 GHz home Wi-Fi and the 5 GHz Wi-Fi Direct group.
- Phone sends ~45 fps in good windows; CarLink shows ~20 and throws ~20 frames/s away.
- Negotiated 1920x1080 H.264 (the same as the official app's top configuration).
- Qualcomm's decoder low-latency key: no change.

## Findings, ranked

1. **Radio topology.** OFF starts the car's own SoftAP with `ConnectivityManager.startTethering`
   after forcing `apBand = 1` (5 GHz) into the stored AP config (`sink/aaw/WifiSettings.java:295-312`,
   `AAWService.java:1043-1066, 1673-1683`); TCP server on the AP's IP, port 8070. It never disables
   or disconnects the station itself (grep, V). It checks BYD's `BydWifiManager`
   `updateCountryAndGetChannelsForBand(2)` first (`common/CommonUtils.java:103-125`).
   DA uses a Wi-Fi Direct group next to the 2.4 GHz station (`aap/NativeGroupFrequencyPolicy.kt`).
   I: Android 10 without STA+AP concurrency stops client Wi-Fi when tethering starts, so the radio
   stays on one 5 GHz channel. Supporting evidence from (2): the official stack ends a session on a
   3 s ping gap, so it could not survive the gaps measured on CarLink's link. To verify on the car:
   `dumpsys wifi` while the official app projects (client mode, AP frequency). DA already has a
   HOTSPOT transport (`HotspotManager.kt:240-260`); a non-system app cannot set the AP band on
   Android 10, but the official app's stored 5 GHz config probably persists.

2. **Head-unit ping (native, V).** Defaults `{interval 1000, timeout 3000, high-latency 200,
   tracked 5}` (rodata 0x12b9c0, Controller ctor 0x1b428c). Pinging starts after the Service
   Discovery Response; a ping unanswered for 3 s raises STATUS_PING_TIMEOUT (-25) and Java stops
   the session (`protocol/GalReceiver.java:684-693`). High latency (all 5 round trips at or above
   200 ms) only logs "Wireless connectivity is poor". DA sends no pings of its own.

3. **Video flow control (V).** OFF: `nativeSetMaxUnackedFrames(16)` (`protocol/VideoSink.java:281-292`);
   one ack per decoded frame from the decoder output thread (`sink/video/ProjectionRenderer.java:229-273,
   421-431` → `AAPService$6.onFrameRendered` → `ackFrames(session, 1)`), plus acks for the codec-config
   buffer and a frame lost at input. DA: window 12 wireless / 16 USB (`aap/AapControl.kt:148-172`),
   ack on receipt after `aapVideo.process`, before decode (`aap/AapMessageHandlerType.kt:36-44`).
   DA reads `msgType` of continuation fragments from the first two payload bytes
   (`aap/AapMessageIncoming.kt`), so a continuation starting 00 00 / 00 01 sends an extra ack.
   I: acking after decode holds the phone to the car's pace; acking on receipt lets it overrun a
   stalling link, and DA then drops the surplus.

4. **No pacing, no drops (V).** OFF releases every decoded frame at once,
   `releaseOutputBuffer(i, true)` (`ProjectionRenderer.java:273`); input queue unbounded; a frame is
   given up only after ~1.1 s without an input buffer; no keyframe request. DA: `FrameReleasePacer`
   skips when >2 intervals are scheduled, the catch-up pass keeps the last 1-2 ready frames
   (`decoder/VideoDecoder.kt:1855-1885`), feed drops request a keyframe (`VideoDecoder.kt:937-945`).

5. **Ping reply (V).** OFF echoes the phone's timestamp and data (`Controller::handlePingRequest`
   0x2a257c) and matches responses by exact timestamp. DA replies with `System.nanoTime()`
   (`aap/AapControl.kt:341-343`). I: the phone's round-trip tracking is broken by this.

6. **ConnectionConfiguration (V).** The phone can send ping settings and Wi-Fi TCP settings
   (read timeout, receive/send buffer) in `VersionResponseOptions` field 1; OFF applies them
   (`MessageRouter::applyConnectionConfiguration`, `transport/net/TcpTransport.java:17-65`) and
   advertises its own in `ServiceDiscoveryResponse` field 16. DA has no such message. Unknown whether
   the phone sends one (needs a phone log).

7. **Socket (V).** OFF: SO_TIMEOUT 10 s, receive buffer 64 KB, TCP_NODELAY, send buffer default
   (`TransportFactory.java:119-128`, `TcpDelegate.java:33-58`). DA: 256 KB both ways, keepalive,
   TOS 0x10 (`connection/SocketAccessoryConnection.kt:215, 241-251, 265`). I: 256 KB holds ~0.5 s
   of stale video after a gap.

8. **Audio (V).** OFF offers AAC-LC 48 kHz sinks next to PCM on wireless
   (`AAPService.java:4784-4828`), audio window 24, acks each frame on receipt with a receive
   timestamp (`ackFramesNew`). DA: PCM unless `useAacAudio` (default false, never set by CarLink),
   window 30 wireless. PCM stereo ~1.5 Mbit/s vs AAC ~0.1-0.25.

9. **Threads (V).** OFF socket reader/writer at -19 URGENT_AUDIO (`protocol/InputOutputThreads.java:55-57`),
   exact-size reads into a 64 KB buffer. DA reads, decrypts and dispatches on one thread at -16
   (`aap/AapTransport.kt:580-588`).

10. **Smaller (V).** Wi-Fi lock `WIFI_MODE_FULL_LOW_LATENCY` while the video activity is in front
    (`ui/AAPVideoActivity.java:745-765`; DA: HIGH_PERF). OFF offers 1080p, 720p and 480p and sets
    `realDensity` and `decoderAdditionalDepth = 1` (`AAPService.java:2460-2475, 3497-3565`); DA one
    configuration.

Ruled out (no meaningful difference): decoder setup and keys, window flags, touch path, channel
scheduling (native round-robin, priorities ignored, fragments 16128 bytes), reconnect logic (OFF
has no Java retry). Not copyable: OFF runs as a persistent system-uid process.

## Car results

Two items of this comparison were built and tried on a DiLink 3 Tang on 2026-12-01 (flow control
acked after decode, and the head-unit ping with a fail-fast timeout); both helped and ship in their
own branches. The other items did not help and were not kept.
