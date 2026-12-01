# BYD's official CarPlay receiver compared with DiPlay

Status: research, 2026-12-01. Companion to `OFFICIAL_AA_RECEIVER.md`. Behaviour of the DiLink 3
Tang's own CarPlay receiver as observed on the car and in how it talks to the iPhone. The
CarPlay items are built as experiments in #124; nothing else here is implemented. DP = the
DiPlay engine in `vendor/diplay`, CL = `carlink-core`. V = verified, I = inferred. No CarPlay lag
was measured on the Tang; this is a comparison only.

## Architecture (V)

- The car runs Apple's CarPlay communication plug-in (AirPlay receiver, iAP2, MFi, Bonjour,
  AAudio playback) as an always-running root daemon started early at boot.
- The app is a thin client: UI, touch, car glue, and decoding the H.264 it gets over binder in
  chunks of at most 614400 bytes. Its video and touch path is cruder than DiPlay's (extra copies,
  no PTS, single-pointer touch).

## Findings, ranked

1. **Always a 5 GHz SoftAP, kept up (V).** The official receiver forces the AP band to 5 GHz with
   WPA2, starts tethering when ACC turns on and on each CarPlay availability, and closes it only
   when ACC turns off; a dropped session leaves it up, so the iPhone rejoins a known network.
   Wireless is refused unless a non-DFS 5 GHz channel is allowed. Nothing touches the station. The
   daemon sends SSID, passphrase, WPA2 and channel over iAP2, no BSSID. DP: a Wi-Fi Direct group
   per session; at home it is put on the station's 2.4 GHz channel, sharing airtime with the home
   network and Bluetooth. DP's car-hotspot start defaults to off and CL only uses the hotspot when
   the driver typed its details; CL never sets the band.

2. **Real-time threads (V, not copyable).** The daemon runs its receivers, jitter-buffer decode,
   senders and clocks at SCHED_RR priorities 59-63, possible because it runs as root. DP uses nice
   levels. An app cannot get SCHED_RR.

3. **Reconnect (V).** After an idle timeout or a weak-signal drop the official receiver re-dials
   RFCOMM every 3 s for up to 600 s, plus up to 3 re-dials on iAP2 init failure or a broken pipe.
   CL: 4 recoveries 10 s apart for a weak link or an unanswering phone, then the driver presses
   Try again.

4. **Signal-aware drop handling (V).** When the iPhone leaves the AP, the official receiver reads
   its RSSI: below -77 dBm is "poor network" and reconnect; better is the driver leaving. CL ends
   the session after the iPhone is out of the group for 2 s.

5. **Keepalive and timeouts (V).** The official receiver advertises low-power keepalive and stats
   in the keepalive body, so the iPhone sends UDP keepalive beacons (read every 100 ms). Data idle
   timeout 30 s; BYD's hook closes the session after 10 s with no packets (not while the reverse
   camera or the native UI is shown). TCP keepalive 18 s / 5 probes on control, 9 s / 3 after
   setup. iAP2 link-up timeouts 5 s wired, 10 s wireless. DP advertises both keepalive flags false
   and relies on TCP liveness (10 s idle, 3 s interval, 3 probes).

6. **Video: no drops, no decoder rebuild (V).** The daemon logs late frames and still delivers
   them; the app releases every decoded frame at once on a dedicated output thread, with an
   unbounded input queue and no keyframe request. DP releases the decoder and waits for a keyframe
   on a backlog, and resyncs at 60 frames / 8 MB and after a 500 ms input stall. In CarLink DP
   drains output from the feed thread with a 5 ms poll, because the dedicated output thread
   setting defaults to false.

7. **Screen socket (V).** Official: TCP_NODELAY, receive buffer at least 176 KB, TOS 0x80 (video).
   DP sets neither TOS nor a receive buffer on the screen socket.

8. **Audio (V).** The official receiver advertises 32 ms input and output latency on every audio
   type; DP advertises 0, so the iPhone assumes no output delay (I: A/V sync). Playback is AAudio,
   shared mode, 10 ms callbacks, power saving except low latency with a 640-frame buffer for calls;
   RTP receive buffer at least 512 KB (DP the same). Formats are similar; the official set is
   narrower (no AAC-ELD).

9. **Bluetooth during CarPlay (V).** On the iAP2 request to disable Bluetooth the official
   receiver drops HFP-client and A2DP-sink to that iPhone, then RFCOMM. DP closes RFCOMM only
   (A2DP optional, HFP kept).

10. **Display advertised (V).** 60 fps, size from the car's real display (physical width from a
    table, 1920 px = 346 mm). DP: 60 fps, 200 mm. Equal for smoothness.

Not a cause (V): the app's decoder setup (DP sets more useful keys), thread priorities in the app
(none), Wi-Fi lock (the official app holds none; CL holds low latency), Bonjour timers (stock
Apple), the app's TextureView (DP uses one too). Not visible: the wired USB role switch inside
the daemon.

## Plan when resumed

1. Wireless on BYD: use the car's 5 GHz hotspot as the automatic CarPlay path; keep it up across a
   dropped session. Verify on the car first: the stored AP band, whether the station turns off
   (`dumpsys wifi`), and session stability against today's 2.4 GHz group.
2. Advertise the low-power keepalive flags and serve the UDP keepalive port; advertise a real
   audio latency instead of 0.
3. Video: flush instead of releasing the decoder on a backlog, or raise the thresholds; dedicated
   output thread by default; TOS 0x80 and a larger receive buffer on the screen socket.
4. Reconnect: keep re-dialling Bluetooth for longer after a wireless drop, and check the iPhone's
   signal before calling it "the driver left".
5. Not copyable: SCHED_RR threads and a root, always-on daemon.
