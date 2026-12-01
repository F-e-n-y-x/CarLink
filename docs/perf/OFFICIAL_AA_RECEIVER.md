# BYD's official Android Auto receiver compared with DiAuto

Status: research, 2026-12-01. Behaviour of the DiLink 3 Tang's own Android Auto receiver as
observed on the car and in how it talks to the phone. The ping reply and the video flow control
are built as experiments in #122 and #123; nothing else here is implemented. DA = the DiAuto
engine in `vendor/diauto`. V = verified, I = inferred. Measurements are from `FrameTrace`
(`PERF frame` lines, LEDGER.md 2026-12-01).

## Measured with CarLink at home (V)

- Car decode and display: 70-80 ms per frame, hardware decoder, SurfaceView as an HWC DEVICE layer.
- Link: 1-5 s delays, the link silent about 20 % of each 30 s, gaps up to 3.5 s. The car's single
  radio hops between its 2.4 GHz home Wi-Fi and the 5 GHz Wi-Fi Direct group.
- Phone sends about 45 fps in good windows; CarLink shows about 20 and throws about 20 frames/s away.
- Negotiated 1920x1080 H.264 (the same as the official app's top configuration).
- Qualcomm's decoder low-latency key: no change.

## Findings, ranked

1. **Radio topology.** The official receiver starts the car's own 5 GHz SoftAP (tethering with the
   band forced to 5 GHz) and runs the TCP server on the AP's address, port 8070. It does not turn
   off the station. DA uses a Wi-Fi Direct group next to the 2.4 GHz station. I: Android 10 without
   STA+AP concurrency stops client Wi-Fi when tethering starts, so the radio stays on one 5 GHz
   channel. Supporting evidence from (2): the official stack ends a session on a 3 s ping gap, so it
   could not survive the gaps measured on CarLink's link. To verify on the car: `dumpsys wifi` while
   the official app projects (client mode, AP frequency). DA already has a hotspot transport; a
   non-system app cannot set the AP band on Android 10.

2. **Head-unit ping (V).** Interval 1 s, timeout 3 s, "high latency" at 200 ms over the last 5
   round trips. Pinging starts after the Service Discovery Response; a ping unanswered for 3 s ends
   the session. High latency only logs a poor-connection note. DA sends no pings of its own.

3. **Video flow control (V).** The official receiver offers a window of 16 unacknowledged frames and
   acks one frame per decoded frame, from the decoder output (plus the codec-config buffer and a
   frame lost at input). DA: window 12 wireless / 16 USB, ack on receipt, before decode. DA read
   the type of continuation fragments from the first two payload bytes, so a continuation starting
   00 00 / 00 01 sent an extra ack (fixed in #121). I: acking after decode holds the phone to the
   car's pace; acking on receipt lets it overrun a stalling link, and DA then drops the surplus.

4. **No pacing, no drops (V).** The official receiver releases every decoded frame at once; the
   input queue is unbounded; a frame is given up only after about 1.1 s without an input buffer;
   no keyframe request. DA paces frame release, keeps the last 1-2 ready frames when catching up,
   and requests a keyframe after feed drops.

5. **Ping reply (V).** The official receiver echoes the phone's timestamp and data and matches
   responses by exact timestamp. DA replied with its own clock (fixed in #121). I: the phone's
   round-trip tracking was broken by this.

6. **ConnectionConfiguration (V).** The phone can send ping settings and Wi-Fi TCP settings (read
   timeout, receive/send buffer) in the version response; the official receiver applies them and
   advertises its own in the service discovery response. DA has no such message. Unknown whether
   the phone sends one (needs a phone log).

7. **Socket (V).** Official: read timeout 10 s, receive buffer 64 KB, TCP_NODELAY, default send
   buffer. DA: 256 KB both ways, keepalive, TOS 0x10. I: 256 KB holds about 0.5 s of stale video
   after a gap.

8. **Audio (V).** The official receiver offers AAC-LC 48 kHz sinks next to PCM on wireless, an audio
   window of 24, and acks each frame on receipt with a receive timestamp. DA: PCM unless
   `useAacAudio` (default false, never set by CarLink), window 30 wireless. PCM stereo is about
   1.5 Mbit/s against AAC about 0.1-0.25.

9. **Threads (V).** The official socket reader and writer run at audio priority (-19) with
   exact-size reads into a 64 KB buffer. DA reads, decrypts and dispatches on one thread at -16.

10. **Smaller (V).** The official app holds a low-latency Wi-Fi lock while the video screen is in
    front (DA: high performance). It offers 1080p, 720p and 480p and sets the real density and one
    extra decoder buffer; DA offers one configuration.

Ruled out (no meaningful difference): decoder setup and keys, window flags, touch path, channel
scheduling, reconnect logic (the official receiver has no retry). Not copyable: it runs as a
persistent system-uid process.

## Car results

Two items of this comparison were built and tried on a DiLink 3 Tang on 2026-12-01 (flow control
acked after decode, and the head-unit ping with a fail-fast timeout); both helped and ship in their
own branches. The other items did not help and were not kept.
