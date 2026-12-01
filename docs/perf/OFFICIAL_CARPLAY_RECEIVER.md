# BYD's official CarPlay receiver compared with DiPlay

Status: research, 2026-12-01. Nothing here is implemented. Companion to `OFFICIAL_AA_RECEIVER.md`.
Source: the DiLink 3 Tang's system dump: app `com.byd.carplay.ui` (system uid, `persistent`), its
JNI libs `libcarplayreceiver_jni.so` (32- and 64-bit builds, same code), the binder glue
`libcarplayserv.so`, the daemon `/system/bin/carplayserv` and `carplay.rc`. Decompiled with jadx and
dexdump; the daemon disassembled with `llvm-objdump` using its `.gnu_debugdata` function names.
`/etc/airplay.conf` is not in the dump, so the compiled-in defaults below are what the car runs.
The dump is not in the repo. OFF = `com/byd/carplay/...`, DP = `vendor/diplay/shared/src/main/java/com/shilapi/xcertplay/`,
DC = `vendor/diplay/common/...`, CL = `carlink-core/src/main/java/com/carlink/core/connection/`.
V = verified in code, I = inferred. No CarPlay lag was measured on the Tang; this is a comparison only.

## Architecture (V)

- `carplayserv` is Apple's CarPlay Communication Plug-in (AirPlay receiver, iAP2, MFi over
  `/dev/iap2`, Bonjour via `libmdnssd`, AAudio playback) built by BYD. `carplay.rc`: `user root`,
  `group root system`, started when `init.svc.vendor.netmgrd=running` (early boot), always running.
- The app is a thin client: UI, touch, car glue, and decoding the H.264 it gets over binder
  (`ICarplayListener` code 1, chunks of at most 614400 bytes). Its Java video and touch path is
  cruder than DiPlay's (extra copies, no PTS, per-frame JNI method lookups, single-pointer touch).
- `libcarplayreceiver_jni.so` also carries Google's Android Auto receiver, unused by CarPlay.

## Findings, ranked

1. **Always a 5 GHz SoftAP, kept up (V).** OFF writes `apBand = 1` and WPA2 into the stored AP config
   (`wifi/WifiSettings.setAp5GandWPA2` 598-716), starts tethering at ACC on (`RfcommManager.handleAccON`
   1538-1549) and on each CarPlay availability, and closes it only at ACC off
   (`BinderCarplayServer.CloseAP` 1055-1070); a dropped session leaves it up, so the iPhone rejoins a
   known network. Wireless is refused unless a non-DFS 5 GHz channel is allowed
   (`CountryCodeConstants.setSoftApAvailable`, `persist.sys.ap.available`). No Java code touches the
   station. The daemon sends SSID, passphrase, WPA2 and channel over iAP2 (0x5703 / 0x4301), no BSSID.
   DP: a Wi-Fi Direct group per session; at home it is put on the station's 2.4 GHz channel
   (`network/P2pStartupRecovery.kt:64-89`), sharing airtime with the home network and Bluetooth. DP's
   car-hotspot start `auto_enable` defaults to false (`network/CarHotspotSettings.kt:10`) and CL only
   uses the hotspot when the driver typed its details (`CL/WirelessPolicy.kt:49-69`); CL never sets
   the band (`CL/CarPlaySettings.kt:281-285`).

2. **Real-time threads (V, not copyable).** `SetCurrentThreadPriority` uses `SCHED_RR`: screen
   receiver 60, audio receiver and alt audio 61, jitter-buffer decode 61, audio sender and time sync
   62, keepalive receiver 63, clock 59. Possible because the daemon runs as root. DP uses nice levels
   (`airplay/ScreenStream.kt:76` DISPLAY, `AudioStream.kt:93` AUDIO). An app cannot get SCHED_RR.

3. **Reconnect (V).** OFF: after an idle timeout or a weak-signal drop, re-dial RFCOMM every 3 s for
   up to 600 s (`RfcommManager.reconnectRfcomm` 971-988), plus up to 3 re-dials on iAP2 init failure or
   a broken pipe. CL: 4 recoveries 10 s apart for LINK_TOO_WEAK and PHONE_DID_NOT_ANSWER
   (`CL/SessionManager.kt:1098-1125`), then the driver presses Try again.

4. **Signal-aware drop handling (V).** On `SoftApCallback.onStaDisconnected` OFF reads the iPhone's
   RSSI (`BydWifiManager.getRemoteStationInfo`): below -77 dBm is "poor network" and reconnect; better
   is the driver leaving. CL ends the session after the iPhone is out of the group for 2 s
   (`CL/CarPlayLinkWatch.kt:128`).

5. **Keepalive and timeouts (V).** OFF advertises `keepAliveLowPower = true` and
   `keepAliveSendStatsAsBody = true` (`AirPlayCopyServerInfo`), so the iPhone sends UDP keepalive
   beacons (read every 100 ms). Data idle timeout 30 s; BYD's hook closes the session after 10 s with
   no packets (not while the reverse camera or the native UI is shown). TCP keepalive 18 s/5 probes on
   control, 9 s/3 after setup. iAP2 link-up timeouts 5 s wired, 10 s wireless. DP advertises both
   keepalive flags false (`airplay/AirPlayInfoPlist.kt:49-50`) and relies on TCP liveness
   (`TcpLiveness.kt`: 10 s idle, 3 s interval, 3 probes).

6. **Video: no drops, no decoder rebuild (V).** The daemon logs late frames and still delivers them;
   the app releases every decoded frame at once on a dedicated output thread
   (`video/ProjectionRenderer.java:391-424`), with an unbounded input queue and no keyframe request.
   DP releases the decoder and waits for a keyframe on a backlog (`VideoBacklogRecovery.kt:55-62`,
   `AndroidMediaSink.kt:1172-1183, 1690-1699`), resyncs at 60 frames / 8 MB and after a 500 ms input
   stall (`VideoDecodeQueue.kt:38-39, 110`). In CarLink DP drains output from the feed thread with a
   5 ms poll, because `vendorLowLatencyDecoder` (dedicated output thread) defaults to false
   (`DC/AirPlayPersistence.kt:858`, `AndroidMediaSink.kt:791`).

7. **Screen socket (V).** OFF: TCP_NODELAY, receive buffer at least 176 KB, IP_TOS 0x80 (CS4, video).
   DP sets neither TOS nor a receive buffer on the screen socket.

8. **Audio (V).** OFF advertises 32 ms input and output latency on every audio type; DP advertises
   0 (`AirPlayInfoPlist.kt:107-121`), so the iPhone assumes no output delay (I: A/V sync). OFF plays
   through AAudio, shared mode, 10 ms callbacks, POWER_SAVING except LOW_LATENCY with a 640-frame
   buffer for calls; RTP receive buffer at least 512 KB (DP the same). Formats are similar; OFF's set is
   narrower (no AAC-ELD).

9. **Bluetooth during CarPlay (V).** On iAP2 DisableBluetooth OFF drops HFP-client and A2DP-sink to
   that iPhone, then RFCOMM (`BinderCarplayServer.disconnectBt` 2257-2293). DP closes RFCOMM only
   (A2DP optional, HFP kept).

10. **Display advertised (V).** maxFPS 60, features 8; size from `sys.carplay.real_width/height`
    (long side; short side minus bars); physical width from a table (1920 → 346 mm). DP: 60 fps,
    200 mm, features 0x0A. Equal for smoothness.

Not a cause (V): the app's decoder setup (DP sets more useful keys), thread priorities in the app
(none), Wi-Fi lock (OFF holds none; CL holds LOW_LATENCY), Bonjour timers (stock Apple), the app's
TextureView (DP uses TextureView too). Not visible: the wired USB/NCM role switch inside the daemon.

## Plan when resumed

1. Wireless on BYD: use the car's 5 GHz hotspot as the automatic CarPlay path (DP's hotspot code
   exists: `PlatformTetheringStart`, `CarHotspotConfigWrite` with `AP_BAND_5GHZ`); keep it up across
   a dropped session. Verify on the car first: the stored `apBand`, whether the station turns off
   (`dumpsys wifi`), and session stability against today's 2.4 GHz group.
2. Advertise `keepAliveLowPower`/`keepAliveSendStatsAsBody` and serve the UDP keepalive port
   (`AirPlaySession.kt:759` already can); advertise a real audio latency instead of 0.
3. Video: flush instead of releasing the decoder on a backlog, or raise the thresholds; dedicated
   output thread by default; TOS 0x80 and a larger receive buffer on the screen socket.
4. Reconnect: keep re-dialling Bluetooth for longer after a wireless drop, and check the iPhone's
   signal before calling it "the driver left".
5. Not copyable: SCHED_RR threads and a root, always-on daemon.
