# Performance ledger

The state of the performance loop (`CARLINK_PERF_LOOP` prompt): KPIs, experiments, backlog,
iteration log and pending field tests. Each iteration reads this first and updates it last.
Field logs go in `docs/perf/field/<date>-<car>.txt` (Diagnostics > Share log), host benchmark
output in `docs/perf/runs/`. Analyse a field log with `scripts/perf/analyze.py <file>`.

Device classes: **DiLink 3** (API 29, SM6125 class), **DiLink 5** (API 30-33), **low-end**
(API 25-33, MTK/UNISOC/Allwinner, 1-4 GB), **modern** (API 34+). Classes come from the `PERF caps`
block of each log (API, SoC, RAM, cores), never from the make or model.

## KPIs

No field log yet: every cell is "no data" until field build 0 comes back. The only numbers in the
repo are from the user's tablet (Redmi Pad Pro, Android 16, "modern"), 2026-10-09, quoted from
`.claude/skills/carlink-dev/SKILL.md`; they are the modern-class reference, not a baseline.

| KPI | DiLink 3 | DiLink 5 | low-end | modern (tablet ref.) |
|---|---|---|---|---|
| USB CarPlay plug → picture | no data | no data | no data | ≈ 3.4 s |
| USB Android Auto plug → picture | no data | no data | no data | ≈ 3.8 s |
| Wireless Android Auto Connect → picture | no data | no data | no data | ≈ 5 s |
| Wireless CarPlay Connect → picture | no data | no data | no data | ≈ 16-20 s |
| Engine stop | no data | no data | no data | no data |
| Video frame interval p99 | no data | no data | no data | no data |
| Audio underruns per drive | no data | no data | no data | no data |
| Drops per drive | no data | no data | no data | no data |

## Experiments

Registry: `carlink-core/.../perf/Perf.kt` (`Perf.EXPERIMENTS`), policy in `PerfExperiments.kt`.
Default off; on field builds (`-Pcarlink.field=<label>`) each experiment alternates per session
(sessions 2k and 2k+1 always differ; the order is a hash of the pair and the key, so experiments
are independent). The registry has a kill switch (`reportSymptom`, `reviveAll`) and a per-key
override (`setOverride`), but nothing calls them yet: the kill switch is not wired, and an override
exists only as a debug-build preference, with no driver-facing UI. When wired, the kill switch
turns an experiment off on a device after `killThreshold` symptoms in one treatment session, and an
override beats A/B and the kill switch, never the capability gate.

| Name | Gate | Status | DiLink 3 | DiLink 5 | low-end | modern |
|---|---|---|---|---|---|---|
| `cp-audio-latency` | none | ships as an experiment, default off; not run on a car yet | no data | no data | no data | no data |
| `cp-keepalive` | none | ships as an experiment, default off; not run on a car yet | no data | no data | no data | no data |
| `cp-reconnect-long` | none | ships as an experiment, default off; not run on a device; each re-dial builds a fresh Wi-Fi Direct group (DiPlay cannot keep one), about 15 in 5 min: on a single-radio unit whose home Wi-Fi is on 2.4 GHz this may disturb the station link, so check `carlink.log` for station drops | no data | no data | no data | no data |
| `cp-screen-socket` | none | ships as an experiment, default off; not run on a car yet | no data | no data | no data | no data |
| `cp-signal-aware-drop` | none | ships as an experiment, default off; not run on a device | no data | no data | no data | no data |
| `cp-video-flush` | none | ships as an experiment, default off; not run on a head unit yet | no data | no data | no data | no data |
| `cp-video-output-thread` | none | ships as an experiment, default off; not run on a head unit yet | no data | no data | no data | no data |
| *(every other experiment, in key order)* | | | | | | |

### How an experiment reaches Android Auto

`SessionManager.start` decides the set once per connection request (`startPerfSession` →
`Perf.experiments.startSession`, both engines; a retry, recovery or path fall-back of the request
keeps the arm, so the session number steps once per request and the 2k/2k+1 pairing holds) →
`Connection.writeSession` → `AaSessionSettings.values(perf = …)` writes `carlink-perf-on`
(the keys that are on) and `carlink-perf-token` into DiAuto's preferences with the other session
settings → in `:aa`, `AaCommandReceiver` on every start command calls
`AaEngineHooks.refreshExperiments`, which sets `HostIntegration.experiments` and logs one line:

    PERF exp session=<n> exp=<key>=<on|off>(<why>),…      (or  exp=none)

If writing the settings to `:aa` fails, a `PERF exp settings write failed` line says `:aa` runs with
the previous set.

The engine reads `HostIntegration.experiments` once per session and caches it. The kill switch is
not wired yet and could not see symptoms counted in `:aa` anyway (the registry lives in the main
process): the symptom counters are in the PERF summaries and the analyser reads them from the log.

### CarPlay lines (main process, `PERF` prefix)

Written by DiPlay's classes through `HostPerf.emit` (`CarPlayHostIntegration.perfLog`, set in
`CarPlayAdapter.install`) into CarLink's own log. These lines (and `PERF drop verdict`) carry no
`#s<n>` tag: they belong to the session whose `PERF exp session=<n>` line comes before them, and
`analyze.py` files them that way. CarPlay experiments are decided in
`SessionManager.start` like Android Auto's and reach the engine through
`CarPlayHostIntegration.experiments` (set in `CarPlaySettingsPolicy.apply`); an engine class reads the
set once per session.

    PERF cp-video window 5.0s rx=300 decoded=298 shown=297 rx-avg=60.0 shown-avg=59.4 kbps-avg=8000 gap-p50=16 gap-p95=22 gap-max=140 phone-gap-max=17 link-delay-p95=4 link-delay-max=120 latency-p50=35 latency-p95=70 latency-max=130 input-wait-max=3 input-stalls=0 recoveries=0 flushes=0 lost=0 back-ms-max=0
        (debug and field builds only, main screen only, every 5 s with activity. rx = frames whose body arrived, decoded =
        frames the codec released, shown = released to the screen (not the parked surface); gap-* = ms
        between arrivals; phone-gap-max = the largest gap between the iPhone's own frame times, so a
        quiet phone shows here and a slow link only in gap-*; link-delay = arrival minus the iPhone's
        frame time, less the window's smallest, in ms (grows when frames wait on the network);
        latency = arrival to the decoder's release, in ms, the car's share; input-wait-max = longest
        wait for a free decoder input buffer, input-stalls = waits over 20 ms; recoveries, flushes
        (the ones done by `cp-video-flush`) and lost frames are counted when the recovery begins and
        back-ms-max is the longest time to the next picture)
    PERF cp-video recovery cause=<backlog|overflow|input-stall|invalid-frame|input-size> mode=<flush|rebuild> lost=12 queued=10 in-decoder=2 back-ms=130
        (one per recovery, written when the picture returns; back-ms=-1 when another recovery came
        first. queued = frames dropped from the queue, the one in hand included; in-decoder = frames
        inside the codec)

    PERF cp-video recovery cause=backlog mode=flush lost=9 queued=7 in-decoder=2 back-ms=130
        (cp-video-flush: mode=flush when the decoder was flushed, mode=rebuild otherwise; compare back-ms
        and lost between the two arms. A flush that produced nothing shows as a following
        cause=input-stall mode=rebuild recovery about 1 s later, and flushing stays off for the session)
    PERF cp-video config output-thread=true flush=false hard-age-ms=1500 soft-age-ms=250 queue-frames=60
        (once per session at the first video input, main screen: whether the dedicated output thread runs,
        whether cp-video-flush is allowed, and the backlog bounds in force; the arm is output-thread=)
    PERF cp-screen-socket accepted rcvbuf-before=212992 rcvbuf=425984 requested=0 nodelay=true tos=128
        (cp-screen-socket, also a `listen` line before bind; rcvbuf is what the kernel reports, which on
        Linux is double the value asked for; requested=0 means the system's buffer was already large
        enough and was left alone; nodelay and tos are read back after being set, tos=0 or -1 means refused.
        The effect is read from the cp-video window's gap-* and link-delay-* figures, not from a line of its own)
    PERF cp-audio-latency advertised input-us=40000 output-us=40000
        (cp-audio-latency, each time the iPhone asks /info; the figure is four periods of the device's
        output buffer, 20 to 80 ms, an estimate and not a measurement)
    PERF cp-keepalive on requested=true port=49160 low-power=true stats-body=true tcp-liveness=idle10s/3s/x3
        (cp-keepalive, once per session at the iPhone's SETUP; requested=false when the iPhone did not ask
        for the keepalive port although it was advertised)
    PERF cp-keepalive window 5.0s beacons=3 bytes=120 gap-max=2500
        (every 5 s while the session is up; gap-max = longest ms between beacons, the first counted from
        the session's start, a gap still open at the window's end included)
    PERF cp-keepalive end asked=true reason=peer_EOF beacons=40 since-last-ms=900 tcp-liveness=no
        (when the control connection ends; tcp-liveness=fired when TCP keepalive or the user timeout
        ended it, so beacons=0 with a long session means the iPhone never sent any)

### `cp-reconnect-long` and `cp-signal-aware-drop` (wireless CarPlay, main process)

Both are decided by `SessionManager.start` like every experiment and read from
`Perf.experiments.current` (`SessionManager`, `CarPlayAdapter`). No engine code changed, so there is
no `VENDOR_CHANGES.md` row. The lines are one-off decisions written to `carlink.log` (the
`SessionManager` ones end `#s<n>`), not a 5 s summary: there is nothing to count between events.
`analyze.py` prints them under their session.

`cp-reconnect-long` (control: a dropped link gets no automatic retry, the driver taps Try again; the
`SessionManager` restart budget of 4 x 10 s is Android Auto's only). Treatment: after a CarPlay
session that showed a picture ends in a recoverable failure (link too weak, iPhone silent, Bluetooth,
Wi-Fi setup, never reached the car), the same request restarts after a 5 s pause, 15 s once the drop
is 2 min old, until 5 min after the first failure (`CarPlayRedial`). BYD's receiver re-dials
Bluetooth every 3 s for up to 600 s; CarLink's attempts are whole sessions of 10 to 20 s, so a 3 s
pause would only add churn. Home says "Retrying: the iPhone dropped; trying again for up to N more
minutes". It ends on Disconnect, a USB phone, a new request (another phone, Try again), the screen
going off (`ACTION_SCREEN_OFF`; CarLink knows no ACC-off signal, only FYT/Joying ACC on) and when the
window is over, after which the iPhone's own Bluetooth reconnect starts a fresh session as before.
Another phone's Bluetooth is offered as "Switch to", never started. DiPlay's own retry loop, once
spent, reports a failure (control: "the driver left", session ended).

    PERF redial start reason=<FailureReason> pause=5000ms slow-pause=15000ms slow-after=120s window=300s #s<n>
        (once per drop window: the failure that started it and the policy)
    PERF redial attempt n=<k> since=<s>s #s<n>             (each restart: attempt number, time since the window began)
    PERF redial ended attempts=<k> window=<s>s outcome=gave-up|screen-off #s<n>

What to read in a field log: attempts per window, and whether the session after `redial attempt`
reached `CARPLAY connected` (a window that ends `gave-up` after 20+ attempts with no picture cost
Bluetooth pages for nothing). Not yet a kill-switch symptom.

`cp-signal-aware-drop` (control: when the iPhone has been out of the Wi-Fi Direct group for 2 s,
Bluetooth still linked means "weak link, restart", otherwise "the driver left, end the session").
Treatment: `CarPlayDropJudge` also counts Wi-Fi drop-outs earlier in the session that came back; one
or more, with Bluetooth gone, is still a weak link. A Wi-Fi signal reading is NOT used: a normal app
on Android 10 cannot read a Wi-Fi Direct or hotspot client's RSSI (`WifiP2pGroup` clients carry no
signal; `WifiManager.getRssi` is the app's own station link; Bluetooth RSSI exists only while
scanning). The judge takes `rssiDbm` (BYD's line: <= -77 dBm is poor) so a reader checked on a head
unit can feed it later; the line prints `rssi=n/a` until then.

    PERF drop verdict=weak|left arm=on|off bt=<bool> dropouts=<n> rssi=n/a why=<text>
        (once per departure, in both arms: `verdict` is what the arm decided; `why` is the judge's
        reading, so a control log shows where the treatment would have differed)

<!-- A section for each experiment's log lines goes here, in key order: one above this line, the
     next below it. -->

## Backlog

Score = (driver impact × reach × DiLink weight) / (risk × effort). Re-verified facts are marked ✓
with the file; the rest are seeds from the loop prompt, not yet checked.

| # | Item | Area | Score | Status |
|---|---|---|---|---|
| B1 | `PERF video` / `audio` / `net` / `main` / `hw` / `bt` lines through hooks in DiPlay `AndroidMediaSink`, `AudioStream`; DiAuto `VideoDecoder`, `AudioTrackWrapper`, `AudioMixer`, connection classes. `:aa` lines must reach DiAuto's journal (it is in the export). | infra | 5×5×1.5/(1×3) = 12.5 | next |
| B2 | Hand the decisions to CarPlay (`CarPlaySettingsPolicy`; the Android Auto hand-off through `AaSessionSettings` is done) and add the advanced-settings override UI (with the first experiment, so the screen is never empty) | infra | 4×5×1.5/(1×2) = 15 | with first experiment |
| B3 | Audio: nothing reads `AudioTrack.getUnderrunCount()` or sets `PERFORMANCE_MODE_*` / `setBufferSizeInFrames` (✓ grep over `vendor/`, `carlink-core/`, `app/`, 2026-11-30). Measure underruns first (part of B1). | audio | 5×5×1.5/(1×2) = 18.75 (measure) | after B1 |
| B5 | (Android Auto on SM6125 done in iteration 1, `StereoQuirks` qcom-sm6125; the general default is still open.) Renderer: DiAuto `ProjectionRendererPolicy` picks SurfaceView only for model `"DiLink5.1"` (✓ `vendor/diauto/.../view/ProjectionRendererPolicy.kt:7`), TextureView for everyone else; DiPlay `carPlayVideoSurfaceMode` picks TEXTURE with hardware acceleration. Capability decision + experiment `surface-view-default` with black-screen kill. | projection | 4×5×1.5/(2×2) = 7.5 | needs B1, B2 |
| B6 | Shared decoder config (vendor low-latency keys by probe ≤ API 30, `KEY_LOW_LATENCY` by `FEATURE_LowLatency` 30+, `KEY_PRIORITY`, `KEY_OPERATING_RATE`); DiAuto sets no vendor keys today (seed). | projection | 4×5×1.5/(2×2) = 7.5 | needs B1, B2 |
| B7 | Wireless CarPlay ChaCha20 per frame; provider may be BouncyCastle (pure Java) on API 25-27; per-frame `ByteArray` copies (seed: `airplay/ScreenStream.kt`, `AirPlayCrypto.kt`). Host benchmark first. | projection | 4×3×1/(2×2) = 3 | open |
| B8 | Hardware map `docs/perf/HARDWARE_MAP.md` + `PERF hw` per session (decoder, renderer, crypto provider, Opus encoder, AEC, per-thread CPU from `/proc/self/task`) | infra | 4×5×1.5/(1×2) = 15 | after B1 |
| B9 | DiAuto `music-via-bluetooth` defaults to on only for `Build.MODEL == "DiLink5.1"` (✓ `vendor/diauto/.../utils/Settings.kt:687`): a model check that decides audio routing. Relevant to the "BYD AA routes audio over Bluetooth" claim; verify with `PERF bt` field data before acting. | audio | 3×2×1.5/(2×2) = 2.25 | needs field data |
| B10 | Car hands-free calls for Android Auto (real HFP-HF detection, own BT address in `BluetoothService`, skip stand-in SLC) | connect | 5×3×1.5/(3×3) = 2.5 | stop condition: changes what the phone sees; ask first |
| B11 | Critical-path map per start path; replace fixed waits (`delay(`, `Thread.sleep`, `postDelayed`) with events | connect | 4×5×1.5/(2×3) = 5 | open |
| B12 | Self-recovery parity: wireless CarPlay and USB re-enumeration mid-session (wireless AA has it, `32e1004`) | connect | 5×4×1.5/(2×3) = 5 | open |
| B13 | Native libopus for the microphone on API 25-28 (Concentus today) | native | 3×2×1/(2×3) = 1 | open; prove with a host benchmark first |
| B14 | Host benchmarks: PCM gain/soft-clip (`playbackPcm`), mixer, jitter buffer | infra | 3×5×1.5/(1×2) = 11.25 | open |

## Field builds

Build one with `-Pcarlink.field=<label>` on the release task (the APK's version gets
`-field-<label>`, and `BuildConfig.FIELD_BUILD` turns per-session A/B on). Copy it to
`dist/field/` (not committed).
The probes (`PERF ui/stall/net/cpu/frame`, the logcat file) run only in debug and field builds; a release
build keeps just the experiment registry and the `PERF exp` line. A field build never checks for or
installs updates (`Updates.isSupported`); a driver leaves it by installing the normal release.

### Pending field tests

None yet. Field build 0 (telemetry only, no behaviour change) is prepared once B1 lands, so the
first drive already carries `PERF` lines.

## Iteration log

### Iteration 0a — 2026-11-30 — perf-infrastructure
Area: infra
Classes: all
Hypothesis: nothing can be kept without field data, and field data cannot be read without device
facts, experiment variants and an offline analyser; building those first makes every later
iteration measurable.
Evidence before: no `PERF` lines, no experiment framework, no capability facts in the export
(`app/.../diagnostics/ConnectionLog.kt:181` wrote only the stereo probe); no reader of
`getUnderrunCount` anywhere (grep).
Change: `carlink-core/.../perf/` — `PerfExperiments` (registry policy: gate, default, A/B per
session pair, kill switch with build-scoped kills, override), `PerfWindow` (no-allocation
per-second percentile window for `PERF` lines), `PerfDeviceFacts` (API, SoC, cores, RAM, refresh
rate, audio frames per buffer and rate, low-latency/pro audio, GPU, chosen AVC/HEVC decoder with
hw/vendor/`FEATURE_LowLatency`), `Perf` (main-process registry on SharedPreferences, export block);
export header now carries `PERF caps`, `PERF build`, `PERF exp`; `-Pcarlink.field=<label>` →
`FIELD_BUILD` + version suffix; `scripts/perf/analyze.py` (per-session first picture, stop,
retries, stalls, timing milestones, experiment token, PERF percentiles). No vendor edit.
Verification: L1 ✓ (perf unit tests; `dev.sh test`, `dev.sh build`), L2 n.a., L3 not needed (no
behaviour change).
Result: infrastructure only; no KPI moved.
Decision: kept (no behaviour change).
Next: B1 `PERF` lines in both engines (12.5, unblocks B3/B5/B6/B8), B2 CarPlay hand-off + override UI (15).

### Iteration 1 — 2026-12-01 — DiLink 3 Tang: reconnects, Android Auto lag, picture size
Area: connect, projection
Classes: BYD DiLink 3 Tang (SM6125 "trinket", Adreno 610, Android 10, 1920x1080 at 240 dpi)
Hypothesis: the reconnects, the sluggish Android Auto menus and the soft picture have causes that
show in the field logs.
Evidence before (`PERF` lines, DiAuto journal, `files/perf/aa.log`):
- Reconnects: the car's own Wi-Fi on 2437 MHz, the group on 5240 MHz; one radio hopping between
  them left the phone's stream quiet up to 23 % of 30 s windows and timed out every 1-3 minutes
  (`AapRead: WiFi read timeout`). A same-channel group earlier stayed under 5 %. A 2.4 GHz group
  was tried: the S24 closed the link 3 s after opening it, every time.
- Lag: with the TextureView the decoder rendered 26-42 fps while 12-13 fps reached the screen
  (`TextureProjectionView: displayed`), under map panning.
- Picture: `HeadUnitDetector.handheld` took the Tang for a tablet (accelerometer, auto-rotate on,
  4G modem; manufacturer QUALCOMM, brand qti), so Android Auto drew a 1120x630 region scaled up
  to 1920x1080 at 195 dpi, whatever the Interface size.
- Not a cause: the 2.6 s main-thread stall at Home start in the debug build. Sampled through the
  stall it is first-composition cost spread over Compose, class loading and text layout; an R8
  build of the same code cold-starts Home in 0.8-0.9 s (debug 5.8-6.3 s).
Change: this branch ships `PerfProbe` sampling the main thread through a stall and the frame trace.
The fixes the evidence called for (a kept group remade on the car network's 5 GHz channel,
`NativeGroupFrequencyPolicy.keepsLiveGroup`; `StereoQuirks` qcom-sm6125 and
`HeadUnitDetector.bydHardware`) are shipped separately, in fix/byd-tang-display.
Verification (of those fixes, on the Tang): L1 ✓ (`dev.sh test`), L3 ✓ on the Tang: SurfaceView showed 19-31 fps under the
same panning; margins 0x0, 324 dpi at Medium (240 x 135 %), picture full screen in the widescreen
layout; connected in 5.5 s. Not verified: the screen turned to portrait with the new car-display
rule, and drops away from the home network (the hopping stays while the car's Wi-Fi is on 2.4 GHz).
Decision: kept.
Next: B11 critical path (the `:aa` cold start costs about 3 s of a debug cold start).


### Iteration 2 — 2026-12-01 — DiLink 3 Tang: where frames are lost (parked)

- Evidence: `FrameTrace` (`PERF frame window` / `PERF frame miss`, commit 42de19da) over ~3 min of
  map panning at home: link delay 1-5 s, link silent ~20 %, car decode+display 70-80 ms; phone
  ~45 fps, shown ~20, ~20 frames/s thrown away. Qualcomm decoder low-latency key: no change.
- BYD's official receiver compared: `docs/perf/OFFICIAL_AA_RECEIVER.md` (flow control
  acked after decode, no frame drops, 5 GHz SoftAP, head-unit ping with a 3 s timeout, ping echo).
- Change: none in this branch. The comparison and what was tried on the car are in that file.
- Same comparison for CarPlay (BYD's app plus Apple's stack):
  `docs/perf/OFFICIAL_CARPLAY_RECEIVER.md`. No CarPlay measurement on the Tang yet.

<!-- An experiment's own iteration entry goes above this line, the next one below it. -->
