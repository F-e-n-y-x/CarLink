# EV routing for Android Auto: the car's battery in Google Maps (issue #115)

> **Status: current.** Plan for issue #115, written 2026-11-30 and revised after an independent
> review the same day (section "Review"). The wire facts come from open-source projects (list at
> the end).

## Goal

When the driver turns on **Share battery with the phone** on a BYD, Android Auto tells the phone
the car is an electric vehicle and streams a vehicle energy model. Google Maps then shows the
battery % on arrival, suggests charging stops with charge time, and updates the plan while driving,
as on Ford's Mach-E and F-150 Lightning. The same switch gives CarPlay the battery (DiPlay's
existing `battery_to_iphone`, which CarLink never exposed, so neither engine got it before). On
CarPlay that is less: iAP2 vehicle status (charge, range, range warning). The only result recorded
on a BYD (DiPlay `docs/BYD_NAVIGATION.md`) is Apple Maps offering a charger at a low charge; no
battery % on the iPhone or arrival prediction has been seen.
Off by default. Non-BYD screens and cars without a usable battery see no change.

## Wire protocol

Sources: aa-proxy-rs `src/mitm.rs` / `src/ev.rs`, Open-HMG `docs/ENERGY-MODEL.md` (decompile of
Maps 26.43, tested on an Ioniq 5 and EV6), openautolink's service-discovery handling,
open-android-auto's enums, and Google's VEM v1.2 schema (field names only).

1. **Service discovery**, sensor service:
   - sensors **23** (`VEHICLE_ENERGY_MODEL`) and **6** (FUEL),
   - field 3 `supported_fuel_types = [10]` (ELECTRIC),
   - field 4 `supported_ev_connector_types` in Android Auto wire numbers: J1772 1, Type 2 2,
     CHAdeMO 3, CCS1 4, CCS2 5, GB/T 9. These differ from AOSP VHAL's numbers. Values above 9
     (GB/T DC 10, NACS 14) are newer, and some receivers reject them.
   - Repeated `int32` is written unpacked, as aa-proxy-rs and openautolink write it. Phones accept
     both packed and unpacked.
2. The phone sends `SensorRequest{23}` and `{6}`. DiAuto answers success, as it does for every type.
   CarLink then sends the first value **on the same transport**, the way DiAuto primes LOCATION.
   `CommManager` would drop it before `TransportStarted`, which is openautolink's lost-first-model bug.
3. `SensorBatch` field 23 carries the model as an embedded message (`ba 01 <len> …`, as in Ford's
   capture). Field 6 carries `FuelData{level %, range in metres, low}`.
4. Send again on every reading and at least every 30 s. A send counts only when the transport
   accepted it. Each send replaces the previous one. Maps re-plans only when road load or aux drain
   move a lot, so those stay fixed during a session. Only energy (and later temperature) change.
5. Fuel type and plugs alone do not turn EV routing on (aa-proxy issue #19): the model has to
   arrive, with energy > 0.
6. Every type CarLink announces must parse as a `SensorRequest` (a required proto2 enum). An
   unknown number throws, and that ends the session. A unit test covers this.
7. Later, not in this change: sensor 26 (SoC curve, arrival targets), preconditioning (field 10),
   and the VehicleEnergyForecast return path (0x8008).

## The energy model

Maps reads only current energy (1.3.1) and capacity (1.4.1) on the phone. **Maps' battery % is
1.3 ÷ 1.4**, not the car's %. Google's servers make the prediction from the rest. A model with only
1.3 and 1.4 is unproven for arrival %, so CarLink sends the full shape of the working models.
That shape is Open-HMG's generator (AGPL-3.0, CarLink's licence too), re-implemented in Kotlin with
the formulas, not copied tables:

| Field | Content | CarLink value |
|---|---|---|
| 1.2.1 | mass, kg | car model |
| 1.3.1 | current energy, Wh | **% × 1.4**, so Maps' % equals the dash; at least 1 Wh |
| 1.4.1 | capacity, Wh | car model's usable pack, else the measured one (see Capacity) |
| 1.6 / 1.7 | air density / outside °C | 1.225 / the car's outside °C with each reading (instrument, else the A/C sensor on DiLink 5), 15 when it reports none |
| 1.10 | max charging rate, W | car model's DC peak |
| 2.1-2.3 | road load A, B, C (N, N/(m/s), N/(m/s)²) | A = mass·g·0.009, B = 1.5, C = ½·ρ·Cd·frontal area |
| 3.7 | drivetrain loss by speed × wheel power | 300 W + 40 W per m/s + 6 % (no regen rows, as Ford) |
| 4.1 | charge power by energy | the DC curve on the pack's axis, as Ford and Open-HMG send |
| 5.4 | battery loss by power | I²R, 2 kW at 100 kW |
| 7 | aux drain by outside temperature | ~400 W mild, heater below 10 °C, A/C above 24 °C |
| 8.1 | time to full per charger power | integrated from the DC curve and on-board charger, rows descending |

**Car models** (setting, BYD only): 27 battery-electric export variants (Atto 1 / Dolphin Surf,
Dolphin, Atto 2, Atto 3 and Atto 3 Evo, Seal, Seal U, Sealion 7, eMAX 7 / M6, Han EV, Tang EV 86.4 and
108.8 kWh) and **Automatic**. Each entry has its usable pack, EU mass, drag area (Cd·A), DC peak and
on-board charger, from byd-trip-stats' `CarConfig.kt` (facts, BSL-licensed code not copied),
EV-database.org and BYD's spec sheets; the lower DC peak where they disagree. PHEVs and China-only
trims are out. Automatic picks a size class from the measured pack.

## Capacity, and which cars qualify

- A **chosen model** gives the capacity. This works on CAN cars too, which report % only.
  The car's state of health (`STATISTIC_BATTERY_HEALTHY_INDEX`, 1014 / 1145045032 on CAN-FD, 1145047080 on
  CAN; whole %, 50..100 accepted) wears it: 90 % SOH on a 60.48 kWh pack announces 54.4 kWh. It
  is read once per reader start and saved, because the capacity is decided before the first reading.
  A learned capacity is not worn again (remaining ÷ % is already the worn pack).
- `getBatteryCapacity` (1001 / 1146093584) is read and logged only. It is Ah on newer cars, but Ah
  does not identify the pack (135 Ah is 60.48 or 38.88 kWh; Tang 86.4's Ah is unknown; the Han's is
  disputed), so it picks nothing until real values from cars are collected.
- **Automatic** learns the capacity from CANFD readings (remaining ÷ %) at 50 % or above, smoothed,
  and stores it in CarLink's prefs. Low-% readings are never trusted (the review found DiPlay's
  "from 20 %" rule is not enforced on this path).
- EV is announced at service discovery when: the switch is on, the profile is BYD, and a capacity is
  known (chosen or learned). It does **not** wait for a live reading. The model goes out as soon
  as the first reading reaches `:aa`, so a slow ADB read no longer decides the session.
- The first session on an Automatic car only learns, and its log says why EV was not announced.

## Data flow

```
main process                                          ":aa" process
Settings › Navigation (BYD): Share battery, Car model   AaEngineHooks.install
  → UnifiedSettings.shareBattery / evModel                 HostIntegration.vehicleEnergy = AaVehicleEnergy
  → DiPlay battery_to_iphone + charging_connectors        ServiceDiscoveryResponse (// CarLink)
    (on change and before each CarPlay start)               discovery(): capability from the start extras
AndroidAutoAdapter.start                                  AapControlSensor (// CarLink)
  EvBatteryFeed.start: BydNavigationOutputs                 onSensorStarted(23|6, transport send)
    .batteryStatus(ctx).snapshot() every 10 s       ──▶   AaCommandReceiver.onReceive: COMMAND_BATTERY
  start command extras: ev capability (capacity,           handled at once (not on the command queue)
    plugs, model params) + the latest reading                → AaVehicleEnergy.onReading → send 23 and 6
AndroidAutoAdapter.stop: feed stops BEFORE COMMAND_STOP   COMMAND_STOP: clear (reconnects inside a session keep it)
```

- One channel for the session: the **start command extras** (every start: USB, wireless, Self
  Mode). No prefs cross processes.
- Readings carry `SystemClock.elapsedRealtime()`, the same clock in both processes.
- The feed stops before `COMMAND_STOP` and on every failure path. A battery broadcast after the
  stop would start `:aa` again with no engine, against the rule that no engine runs unless the host
  started it.
- An engine-internal reconnect (Quick reconnect, wireless recovery) runs a new service discovery
  in the same session. It announces EV again and gets the next reading.

## Engine changes (DiAuto, `// CarLink`, rows in `docs/VENDOR_CHANGES.md`)

1. `proto/sensors.proto`: enum values 22-26, and `SensorBatch.vehicle_energy_model = 23` as
   `repeated bytes`. `Sensors.java` is regenerated with protoc 25.1, the version the checked-in files
   came from (`Control.java` regenerates byte-identical from the old proto).
2. `proto/control.proto`: `SensorSourceService` fields 3 and 4 as `repeated int32`, and
   `Control.java` regenerated.
3. `HostIntegration.vehicleEnergy` (`discovery()`, `onSensorStarted(type, send)`).
4. `ServiceDiscoveryResponse`: when `discovery()` is non-null, add its sensors, fuel types and plugs.
5. `AapControlSensor.sensorStartRequest`: after the response, call `onSensorStarted` with a sender
   on this transport.

## CarLink changes

- `carlink-core/.../ev/`: `ProtoWriter` (minimal proto2 encoder), `EnergyModel`, `EvVehicle`
  (`EvReading`, `EvProfile`, `EvCarModel`, `EvPlugs`), `EvCapacity` (learned pack),
  `EvBatteryFeed` (main), `AaVehicleEnergy` (`:aa`).
- `UnifiedSettings`: `shareBattery` (false), `evModel` (AUTOMATIC), `chargingPlugs` (CCS2_TYPE2),
  plus backup fields.
- `CarPlaySettingsPolicy`: on BYD, write `battery_to_iphone` and `charging_connectors` from these.
  One switch serves both engines. It overwrites an earlier DiPlay-only choice, and that is intended.
- `AdvancedSettings`: the comment "ADB-only vehicle data stays out" now names this deliberate
  exception. It is a first-class CarLink setting, BYD only.
- Settings › Navigation, BYD only:
  - the switch, with privacy text: Google Maps receives the battery level and the car's data;
  - a status line: battery % ready / approve CarLink on the car's screen / turn on ADB over network;
  - a **Check** button that asks for ADB approval (`mayAsk = true`, as `SystemWifi` does);
  - the car-model choice;
  - the charging-plugs choice.
- Logging: one line per session (EV announced or why not, model size). Each send is logged only
  at debug level. Readings stay out of the shared log.
- Debug builds: an exported debug-only receiver (`src/debug` manifest) feeds a fixed reading into
  the main-process feed and skips the BYD check, so the tablet and an Android phone can show whether
  Maps takes the model.

## Tests

- Encoder bytes, model fields (1.3 = % × 1.4, 1.4, mass, road load), monotonic charge rows,
  size < 12 KB, and per-model consumption at 100 km/h within published ranges.
- Capacity learning (ignores < 50 %, smooths, persists), the gate (off, not BYD, no capacity,
  chosen model), the throttle and resend, plug mapping.
- Every announced sensor type parses as a `SensorRequest`. Service discovery with and without the
  hook.
- Device: with the debug reading on the tablet and an Android phone, check whether Maps shows the
  battery and plugs. The arrival % needs a drive in a BYD, so the user does that.

## Review (2026-11-30): what changed

An independent review found one blocker and nine shoulds. Each was taken:
- B1: the gate needed a live reading at service discovery, which is a coin flip on USB and Self Mode.
  Now it is capability-based, and readings skip the command queue.
- S1: send the first value on the transport.
- S2/S3: BYD packs do not tell the body, so there is now a car-model choice. CAN cars are included
  through it.
- S4: % × capacity, and a learned capacity from readings at 50 % or more.
- S5: Self Mode, reconnects, and feed-before-stop.
- S6: 4.1 is added, 1.9 is dropped, matching the working models.
- S7: the deliberate exception is stated, and approval is owned.
- S8: a reachable debug feed.
- S9: the parse test.

NITs: range in metres, low flag from DiPlay's `lowChargePercent`, the monotonic clock, privacy text,
logging and docs.

## Sources

- BYD car models and the car's own readings (ids, units, which car checked what):
  `design/RESEARCH_2026-11_BYD_CAR_DATA.md`
- aa-proxy-rs (GPL-2.0-only; facts only, no code or blob): https://github.com/aa-proxy/aa-proxy-rs
- Open-HMG projection-ev-routing (AGPL-3.0): `docs/ENERGY-MODEL.md`, `docs/AA-INTEGRATION.md`,
  `tools/build_ioniq5_model.py`
- openautolink (GPL-3.0): `docs/ev-energy-model-reverse-engineering.md`
- open-android-auto (GPL-3.0): sensor and enum protos
- Google VEM v1.2 (names only): kangrio/CarService-AOSP `proto/energy_model.proto`
- Ford: https://www.ford.com/support/how-tos/ownership/ford-owner/ev-routing-for-android-auto
