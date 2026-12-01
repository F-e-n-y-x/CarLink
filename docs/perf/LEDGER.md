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
| *(every other experiment, in key order)* | | | | | | |
| `aa-ping-failfast` | wireless only (checked in the engine); the ping itself is sent only when this is on or in a debug or field build | ships as an experiment, default off; default-on needs field logs from units other than the Tang with `would-timeout=0` over at least 10 driving hours in total, or the timeout re-tuned (`LinkPing.DEFAULT_TIMING`) | Tang, S24, Wi-Fi Direct: with the phone's Wi-Fi off it fired at gap=4011 ms, picture back about 11 s after the drop (7.1 s after restart); 0 false teardowns in 60 s healthy runs; `would-timeout` is the check before default-on | no data | no data | no data |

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

<!-- A section for each experiment's log lines goes here, in key order: one above this line, the
     next below it. -->

### Android Auto ping lines (`:aa`, `PERF` prefix)

Written by `AapTransport` through `AppLog.i("PERF ...")`; the analyser sums the counters per session
(`gap` takes its worst value, and a trailing `ms` on a value is read).

    PERF ping on interval=1000ms timeout=3000ms failfast=off|on                   (once per session)
    PERF ping window 5.0s sent=5 answered=5 unanswered=0 rtt p50=12 p95=80 max=95 ms gap-max=1010 ms would-timeout=0 fired=0
        (wireless only, and only when `aa-ping-failfast` is on or the build is debug or field: the head
        unit pings the phone every 1 s and matches the echoed timestamp; would-timeout counts 3 s of silence after the first answer, fired counts actual teardowns)
    PERF ping failfast fired gap=4011ms last-rtt=12ms sent=40 answered=39 timeout=3000ms

No `PingRequest` is sent on USB, and none in a release build with the experiment off. A debug or
field build pings every wireless session; a log from before this has no ping lines and a run with it
is not a clean baseline for ping-free behaviour.

The timer runs on its own thread (`AapTransport:LinkPing`, started with the session's ping and quit
with the transport), not the send thread, so a write blocked on a full buffer cannot delay the check
or the teardown. After a ping timeout the host keeps Android Auto's Wi-Fi Direct group: the engine
ends the session as an unexpected loss, the tracker answers with a same-path retry and no engine
stop, and the engine's group is released only on a user exit.

`aa-ping-failfast` (wireless only): after the first ping answer, a silence ends the session as a
lost link (`EngineEvent.PING_TIMEOUT`, then the ordinary `SESSION_ENDED` recovery on the same path,
shown as "no ping answer for 3-4 s"). A timeout that arrives when no session is live is ignored.
Interval and timeout are `LinkPing.DEFAULT_TIMING`. The 3 s count from the oldest unanswered ping,
which went out up to one interval after the last answer, so the real silence before the teardown is
about 3.0 to 4.25 s (`gap=` in the fired line); BYD's behaviour, kept.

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

### Iteration 4 — 2026-12-01 — DiLink 3 Tang: end a wireless session on a silent ping
Area: connect, recovery
Classes: BYD DiLink 3 Tang (SM6125, Android 10), Samsung S24 over Wi-Fi Direct
Hypothesis: upstream notices a dead Wi-Fi link only when the 10 s socket read times out; BYD's
receiver pings the phone every second and tears the session down after 3 s of silence, so the
host can rebuild the link several seconds sooner.
Evidence before: `docs/perf/OFFICIAL_AA_RECEIVER.md` (head unit ping, interval 1 s, timeout 3 s)
and iteration 1 (reconnects every 1-3 minutes with `AapRead: WiFi read timeout`).
Change: `LinkPing` pings the phone once a second over wireless, in debug and field builds as a
measurement and in a release only with the experiment on (never over USB); with experiment
`aa-ping-failfast` and a wireless session whose phone has answered once, a silence ends the session
(`EngineEvent.PING_TIMEOUT`, recovery on the same path).
Verification: L1 ✓ (`dev.sh test`, `dev.sh build`), L3 ✓ on the Tang with the experiment on:
- the phone's Wi-Fi switched off: it fired at `gap=4011ms`; the picture was back about 11 s after
  the drop (7.1 s after the restart began);
- 0 false teardowns in 60 s runs with a healthy link.
Result: the dead link is noticed within 3-4 s instead of the read timeout. One car, one phone, a
handful of runs: `would-timeout`, counted also while the experiment is off, stays the check for
false teardowns before default-on. The kill switch is not wired.
Decision: ships as an experiment, default off.
Next: a field build that alternates the arms on the Tang and one other car; read `would-timeout`
and `fired` per session.
