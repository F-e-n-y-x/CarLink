# External Bluetooth modules (FYT/ZLink-type stereos)

> **Status: current.** CarLink detects these stereos, explains the limit and blocks wireless
> before an engine starts (`detect/ExternalBluetoothProbe`, `SessionManager`). Both upstream module
> routes (ZBT and BLINK) are ported into DiAuto from open-headunit v.3.5.0 and can be tried with an
> **experimental, off-by-default** setting ([below](#the-module-routes-experimental)). Not yet
> verified on a real stereo.

## The problem

Many cheap Android stereos (FYT units, ZLink-type units) do not use Android's Bluetooth for
phones. Their Bluetooth is a separate module on a serial link, driven by vendor firmware; the
phone pairs with that module. Android's own adapter either does not exist, reports a placeholder
address, or "connects" without reaching anything.

Wireless CarPlay and wireless Android Auto both begin over Bluetooth (iAP2 for CarPlay, the
RFCOMM Wi-Fi credential exchange for Android Auto), and both engines open an Android
`BluetoothSocket`. On these stereos nothing written there reaches the phone. **USB CarPlay and USB
Android Auto are unaffected.**

Seen on the user's stereo (2026-10): FYT-type unit (MCU "…FYTR"), Unisoc UIS8581A, Android 10,
1280×720; phone OnePlus Nord 5 paired to the module. DiAuto emitted `EXTERNAL_BLUETOOTH`
(evidence from `ExternalBtPolicy`), Home said "Bluetooth connection failed — turn Bluetooth off
and on…" (wrong advice) and Diagnostics said "Everything looks ready". CarLink had no adb access to
the stereo, so the app must collect the evidence itself.

## What upstream does

Upstream [open-headunit](https://github.com/andreknieriem/open-headunit) (DiAuto's origin) carries
the whole wireless Android Auto handshake through such modules by two routes, shipped in
open-headunit 3.5.0-beta4 ([releases](https://github.com/andreknieriem/open-headunit/releases)):

- **ZBT** (ZLink-type modules): talks to the module daemon `gocsdk_zj` on TCP `127.0.0.1:3152`
  and has it run the RFCOMM exchange with the phone. PRs
  [#971](https://github.com/andreknieriem/open-headunit/pull/971),
  [#1010](https://github.com/andreknieriem/open-headunit/pull/1010),
  [#1031](https://github.com/andreknieriem/open-headunit/pull/1031),
  [#1051](https://github.com/andreknieriem/open-headunit/pull/1051).
- **BLINK** (FYT's DUDUAUTO module): talks to the module over `/dev/auto_serial`, signalled by
  `sys.fyt.bluetooth_type` > 0. The stock FYT app `com.syu.carlink` must be disabled or force-stopped, because it
  owns the same serial port. PR [#1027](https://github.com/andreknieriem/open-headunit/pull/1027).

Background and reports: issue [#1005](https://github.com/andreknieriem/open-headunit/issues/1005).
DiAuto's `ExternalBtPolicy` (vendor/diauto, `aap/ExternalBtPolicy.kt`) is upstream's older
detector: it only knows ZLink markers (`/dev/rf_serial`, `/dev/zj_bt_serial`,
`rw.zlink.bt.type`/`rw.zj.bt.type` = `extra`) and only refuses; it carries nothing.

Which route the user's stereo needs is unknown. That is what the probe is for.

## What the probe collects

`carlink-core/.../detect/ExternalBluetoothProbe.kt`, once per app start on its own thread (the port
check takes at most 300 ms), cached for the process. Its block goes into `files/logs/carlink.log`
and into Diagnostics › **Share log**, right after the header:

```
External Bluetooth probe: classification=FYT_MODULE complete=true took=318ms
  signals=FYT_SETTING,MODULE_SERIAL_PORT
  diauto.evidence=/dev/rf_serial exists
  hardware=<Build.HARDWARE>/<Build.BOARD>
  prop sys.fyt.bluetooth_type=1
  prop rw.zlink.bt.type=<unset>
  prop rw.zj.bt.type=<unset>
  node /dev/auto_serial=absent
  node /dev/BT_serial=absent
  node /dev/rf_serial=exists
  node /dev/zj_bt_serial=absent
  port 127.0.0.1:3152=CLOSED
  packages=com.syu.carlink 2.1 (21)
  adapter present=true enabled=true realAddress=false
  bonded=0
  knownPhones=phone1(ANDROID) bondedToAndroid=false
```

(The values above are an example, not the user's stereo.)

| Field | Source | Why |
|---|---|---|
| `diauto.evidence` | `ExternalBtPolicy.detect` (called directly) | what DiAuto refuses on |
| `prop sys.fyt.bluetooth_type` | system property | BLINK's signal |
| `prop rw.zlink.bt.type`, `rw.zj.bt.type` | system properties | ZLink markers |
| `node /dev/auto_serial` | file exists | BLINK's serial port |
| `node /dev/BT_serial` | file exists | recorded only; decides nothing |
| `node /dev/rf_serial`, `/dev/zj_bt_serial` | file exists | ZLink markers |
| `port 127.0.0.1:3152` | TCP connect, then close at once; nothing is sent | ZBT's daemon |
| `packages` | package manager: `com.syu.carlink`, `com.zjinnova.zlink`, and names containing zlink, zjinnova, carlink, carplay, androidauto, easyconn, autokit, phonelink, carbit, speedplay, gocsdk, tlink (never CarLink itself) | name and version only |
| `adapter` | Android's `BluetoothAdapter`: present, enabled, and whether its address is real (not `02:00:00:00:00:00`; the address itself is never stored) | |
| `bonded`, `knownPhones` | how many devices Android lists as bonded; for each phone CarLink knows, whether it is among them | never a MAC; `LogMasking` applies to the block |
| `hardware` | `Build.HARDWARE/Build.BOARD` | the SoC family |

The package query works on Android 10 (the stereos in question) without extra permissions;
Android 11+ sees only what `carlink-core`'s manifest `<queries>` names (the two packages and
launcher apps).

## Classifications and what each points to

| Classification | Rule (in this order) | Wireless | Future port |
|---|---|---|---|
| `NONE` | no signal | normal | nothing |
| `LIKELY_FALSE_POSITIVE` | a signal, but a known phone is bonded to Android's adapter and that adapter has a real address; a phone that last connected through the module does not count | not blocked; Diagnostics warns "may" | none needed if wireless works; else treat as below |
| `ZLINK_DAEMON` | 127.0.0.1:3152 accepts a connection | blocked | **ZBT** |
| `FYT_MODULE` | `sys.fyt.bluetooth_type` > 0 or `/dev/auto_serial` | blocked | **BLINK** (and disable or force-stop `com.syu.carlink`) |
| `EXTERNAL_UNKNOWN` | ZLink markers, no daemon | blocked | unknown: the log decides (a daemon on another port, or a new route) |

Android 6+ gives apps the placeholder address, so `LIKELY_FALSE_POSITIVE` mostly fires on firmware
that still exposes the real one (`Settings.Secure` `bluetooth_address`). That is deliberate: the
classification blocks only on positive evidence and never guesses that a module is unused.

## Which Bluetooth a session uses

`LIKELY_FALSE_POSITIVE` is a guess made without a report of a unit that needs it: a stereo may carry
the markers of a second, unused module. It was wrong on a ZLink-type unit whose phone was on the
module and also paired with Android (#183). What sessions prove therefore comes first
(`DeviceEnvironment.effective`, per engine and phone), in this order:

1. The driver's choice (Home's Bluetooth chip, or "Always use the stereo's Bluetooth").
2. The Bluetooth over which this phone last connected; for a phone without a record, the one this engine last
   connected over (`BluetoothRouteMemory`). Recorded only once the session is really connected. Not for USB,
   this screen itself or the head unit server, which need no Bluetooth.
   - Module: used although a phone is paired with Android, unless the probe is final and nothing of
     the module answers any more, or the module's route is off for this engine (the module switch; CarPlay
     always needs it, Android Auto not with a ZLink daemon).
   - Neither, for a phone that is not paired with this screen while another known phone is: its own Bluetooth
     cannot reach it (pre-flight stops at "not paired"), so the module is used at once where the one try below
     would be allowed. Only for a start somebody asked for: Home does not start such a phone by itself (#18).
     With Android's Bluetooth off no pairing is known, and this does not apply.
   - This screen's own: used although the probe says "module", while Android's Bluetooth is still
     starting or a known phone may still be paired with it.
3. The probe's classification.

| Stereo | Evidence | Bluetooth used | Unanswered: the one try |
|---|---|---|---|
| No module | any | this screen's own | none |
| Module answers, no known phone paired with Android | none | the module | none |
| ZLink or ZJ module answers and shows in a property or node, a known phone paired with Android (real address) | none | this screen's own | the module |
| Only the port answers, a known phone paired with Android | none | this screen's own | none |
| FYT module, a known phone paired with Android | none | this screen's own | none |
| Any of these three | this phone last connected over the module | the module | this screen's own, if this phone is paired with it |
| Any of these three | this phone last connected over this screen's own | this screen's own | none |
| Any of these three | no record of this phone; the engine last connected over the module | the module | this screen's own, if this phone is paired with it |
| Any of these three | no record of this phone; the engine last connected over this screen's own | this screen's own | the module, where allowed above |
| ZLink or ZJ module that shows in a property or node | this phone is not paired with Android, another known phone is | the module | none |
| Module route off for the engine, a known phone paired with Android | last session over the module | this screen's own | none |
| Markers only, a known phone paired with Android | none, or a module that is gone | this screen's own | none |
| Any | the driver chose one | the chosen one | none |

**Which phone.** The module connects whichever phone is there, so a phone is recorded for it only when the
module or the phone itself said which it was (an address, or `ModulePhone`'s make and model key). This screen's
own Bluetooth records the iPhone it dialled, and an Android phone only while it is linked here, because any
paired phone may call back. Without a certain phone only the engine's route is recorded, and the requested
phone loses a record the session contradicts. Forgetting a phone clears its record and an engine's route that
came from it. Switching "Always use the stereo's Bluetooth" off clears everything learned.

**The one try** (`SessionManager.triedOtherBluetooth`). A request that did not reach its phone goes on over the
other Bluetooth once.

- To the module an answering port is not enough: any app can listen on it, and it would be handed the Wi-Fi
  name and password. The module's own system property (`rw.zlink.bt.type`, `rw.zj.bt.type`) or device node
  (`/dev/rf_serial`, `/dev/zj_bt_serial`) must show it too; FYT's signs belong to another module.
- It has one deadline while the phone is silent, restarts included: 30 s over the module (the ZLink and ZJ
  modules answered within 9.3 s in the logs, a cold page took 25 s against the emulated one) and 20 s over this
  screen's own (slowest page 6.7 s). A phone that answers gets the usual time for the steps after that.
- During an unanswered module try CarLink looks every 5 s whether the requested phone is linked with this
  screen. A link seen twice in a row, or one that is up when the try would fail, sends the request back to this
  screen's own Bluetooth. A link that was already up when the failed first attempt started does not count: that
  attempt had it and got no answer. This return is the only case where a request changes twice; there is never
  a second try.
- A try blocked midway (Same Wi-Fi drops) gets its full time again when it goes on.
- If the session connects, the route is recorded and the try is over. If not, the failure that came first is
  shown, and the next start begins where this one did.

**Limits that remain.**

- A phone that moved from this screen's own Bluetooth to the module but is still paired here stays on this
  screen's own: it looks like a phone that is away. Unpair it here, forget it in CarLink or choose the
  stereo's Bluetooth on Home.
- Over the module an Android phone started by its address reports none. With one Android phone on the module and
  another on this screen, the first follows the engine's last route and may need the try at each change.
- A phone that is not paired here and not on the module either waits for the module before it fails, where it
  used to say "not paired" at once.
- FYT modules and modules seen only by their port are never tried by themselves; the driver has to choose them.
- The try makes a failing start up to 30 s longer.
- All of this is tested with fake engines only, not on a stereo with a module.

## What CarLink does today

- **Pre-flight.** `SessionManager.start` blocks every WIRELESS request for both engines with
  `Problem.EXTERNAL_BLUETOOTH` before any engine, settings write, Bluetooth warm-up or Wi-Fi
  Direct group, when `Environment.wirelessUnavailable` (`DeviceEnvironment`: the probe says
  `ZLINK_DAEMON`, `FYT_MODULE` or `EXTERNAL_UNKNOWN`, and the driver's override is off). USB is
  never blocked. Home's wireless auto-start (`onHomeShown`) and Bluetooth auto-start
  (`onBluetoothPhone`, including the switch offer) are skipped. Before the full probe finishes,
  pre-flight uses the quick probe (files, properties, bonds; no port check), which reaches the
  same block decision except for a daemon with no other marker.
- **Engine reports.** DiAuto's `EXTERNAL_BLUETOOTH` event becomes `FailureReason.EXTERNAL_BLUETOOTH`
  (`AaSessionTracker`); DiPlay's `BLUETOOTH_UNUSABLE` becomes it when the probe found any signal
  (`CarPlayEventMapping.classify(..., externalBluetooth)`). Both map to
  `LinkProblem.EXTERNAL_BLUETOOTH` (`LinkStateMapping`), not to "Bluetooth connection failed".
- **Home:** "Wireless isn't available on this stereo yet", with **How to connect** (the cable,
  step by step) and **Diagnostics**; no Try again.
- **Diagnostics:** a "Car stereo Bluetooth" check (green on `NONE`, amber otherwise, naming the
  evidence), listed first while no session runs, so the summary never says "Everything looks
  ready" on such a stereo.
- **Setup:** the pairing step says wireless is not available yet and that USB works.
- **Opt-in:** Settings › Connection › (Show advanced) **Wireless through the stereo's Bluetooth
  module (experimental)**, shown only where the probe found a module (`ZLINK_DAEMON`, `FYT_MODULE`,
  `EXTERNAL_UNKNOWN`). It replaced "Try wireless on this stereo anyway" and keeps its preference
  key (`wireless_on_external_bluetooth`). See the next section.

## The module routes (experimental)

Ported from [open-headunit](https://github.com/andreknieriem/open-headunit) tag **v.3.5.0**, commit
`1c1b5b7261ebebde8000778ff2c06e3af3e3a326` (AGPL-3.0, like CarLink); each new file says so in its
header, and `docs/VENDOR_CHANGES.md` lists every edit.

| Piece | Where (vendor/diauto/app/src/main/java/com/andrerinas/openheadunit/) | Upstream |
|---|---|---|
| `HandshakeLink`, `BluetoothSocketLink`, `ExternalModuleCarrier` | `connection/HandshakeLink.kt` | `nativeaa/HandshakeLink.kt`, `ExternalModuleCarrier.kt` |
| Route decision NORMAL / ZBT / BLINK / BLOCKED, the host's key, step logging, failure report | `connection/ExternalBtTransportPolicy.kt` | `nativeaa/ExternalBtTransportPolicy.kt` (only `route()`, with CarLink's inputs) |
| ZBT: 16-byte BE header (magic `0x0000FFFF`, version `0x101`, id, length) + protobuf body, `RequestInit{enable_type=2}` (0x101), raw RFCOMM bytes (0x105), `RequestReconn` (0x114) as the wake, link-state presence, attempt/wake/reopen/retransmit pacing | `connection/zbt/` | PRs #971, #1010, #1031, #1051 |
| BLINK: `/dev/auto_serial` line protocol (`JH<MAC>`, `AA`, `SS`, `ZB<hex>` in; `AT#ZA<hex>\r\n` out), raw tty (`stty raw -echo -iuclc …`), opened as the app when `com.syu.carlink` is disabled, else through `su` (refused when the stock app is enabled), idle ping answers | `connection/blink/` | PR #1027 |

How a session uses it:

1. The driver turns the setting on. `DeviceEnvironment.wirelessBlocked` stops blocking wireless
   Android Auto (and CarPlay, but only on `ZLINK_DAEMON`: on `EXTERNAL_UNKNOWN` nothing answers 3152, #24),
   and `DeviceEnvironment.moduleRoute` names the route: `ZLINK_DAEMON` and `EXTERNAL_UNKNOWN` → ZBT,
   `FYT_MODULE` → BLINK. Pre-flight for wireless Android Auto then skips "Bluetooth is off" and
   "phone not paired" (the phone pairs with the module, not with Android).
2. `AaSessionSettings` writes the route into DiAuto's settings (`carlink-external-bt-route` = `ZBT`,
   `BLINK`, or empty for USB sessions and every other stereo); carlink.log says
   `Android Auto Bluetooth through the stereo's module: <ROUTE> (experimental)`.
3. In `:aa`, mode 3 asks `ExternalBtTransportPolicy.routeFor` (the host's route wins). Every other
   wireless session writes `NORMAL`: CarLink's pre-flight already blocked real modules, so DiAuto's
   own ExternalBtPolicy markers no longer refuse a stereo CarLink judged `LIKELY_FALSE_POSITIVE`
   (seen 2026-11-08: `rw.zlink.bt.type=extra` on a Qualcomm Bengal head unit). Wi-Fi Direct starts as usual, and
   `NativeAaHandshakeManager.start` hands over to the module carrier instead of opening RFCOMM
   listeners. The carrier hands each phone to the unchanged handshake (`WppHandshakeSession`) as a
   `HandshakeLink`. CarLink's wake pokes become `RequestReconn` on ZBT and nothing on BLINK (its
   module opens Android Auto itself once the phone's hands-free link is up).
4. If the module cannot be reached (ZBT: nothing answers on 3152 for 30 s; BLINK: `com.syu.carlink`
   enabled or still running, `/dev/auto_serial` not openable and no root), the engine reports
   `EXTERNAL_MODULE_UNAVAILABLE`, CarLink fails the session with `FailureReason.EXTERNAL_MODULE`, and
   Home says **Couldn't reach the stereo's Bluetooth module** with the cable help. Root is never
   required: `su` is only tried as upstream's fallback, and a stereo without it fails cleanly.

Every step is logged in DiAuto's journal (`files/diagnostics/current.log`, in **Share log** and
**Report on GitHub**) with a `NativeAA: [ZBT]`, `[BLINK]` or `[module]` prefix, and the milestones as
`WIRELESS_TIMING` lines:

| Line | Means |
|---|---|
| `module-reachable` | ZBT: the daemon accepted the connection and `RequestInit` went out. BLINK: whether `/dev/auto_serial` exists and the stock app's state |
| `module-ready` | ZBT: the daemon answered. BLINK: the port is open and listening |
| `module-wake` | ZBT: `RequestReconn` sent. BLINK: nothing to send (said once) |
| `phone-on-module` | BLINK: the phone opened the Android Auto channel (`AA`) |
| `phone-first-bytes` | the phone's first bytes arrived over the module |
| `phone-rfcomm`, `wifi-start-request`, `wifi-info-response` | the handshake started, WifiStartRequest and the credentials went out (as on the normal route) |
| `phone-joined`, `tcp-accepted`, `first-frame` | the phone joined Wi-Fi Direct and Android Auto started (as on the normal route) |

The Wi-Fi password is never logged: raw module frames are logged by size only (an upstream log line
that printed them in hex was changed).

### CarPlay through an FYT module (`/dev/rf_serial`, experimental, 2026-11-06)

Learned from FYT's own wireless CarPlay (`libcps_aio.so` / `libcps_7862.so` in `com.syu.carlink`
2.26.0710.1536, class `cp_wireless`; `libcps_8581.so` is a stub that loads `libcps_7862.so`). The
module only carries the iAP2 RFCOMM bytes: iAP2, MFi (the stereo's own chip on `/dev/i2c-N`,
address 0x10/0x11) and the Wi-Fi hand-off run on the stereo, so DiPlay's own stack runs over it
(`FytRfSerialIap2Link`). FYT's code opens the node `O_RDWR|O_NONBLOCK` with no terminal settings.

| Direction | Line (each ends `\r\n`) | Meaning |
|---|---|---|
| host → module | `AT#VE`, `AT#QN`, `AT#QI` | module address (→ `DB`), name (→ `NA`), current state; sent at open |
| host → module | `AT#SP<phone 12 hex><00000000DECAFADEDECADEAFDECACAFE>` | open the iPhone's iAP2 channel (FYT sends it once `IB` and the iAP2 UUID were seen) |
| host → module | `AT#SG<HEX>` | send ≤ 100 bytes, uppercase hex, back to back, no ack |
| host → module | `AT#SH` / `AT#CD` | close the channel / disconnect the phone |
| module → host | `DB<12 hex>`, `NA<name>`, `BV<version>` | the module's address, name, version |
| module → host | `IB` / `IA` | a phone connected / disconnected |
| module → host | `JH<12 hex>`, `SA<name>`, `P1<mac>` | the phone's address, name; pairing address |
| module → host | `US`, `UU<32 hex uuid>`…, `UE` | the phone's services; iAP2 = `00000000DECAFADEDECADEAFDECACAFE` |
| module → host | `SV` / `SS` | channel up / down |
| module → host | `SI<HEX>` | bytes received (either case, no length prefix) |

FYT's own Wi-Fi is a hostapd SoftAP (5 GHz channel 36 or 2.4 GHz channel 1); CarLink keeps its
own paths. Open on a unit: whether an ordinary app may open `/dev/rf_serial` (FYT's app runs with
the platform signature; `/dev/auto_serial` needs root on some units), whether `QI` replays a phone
that is already connected, and what the module sends when `SP` fails. `com.syu.carlink` must be
disabled or force-stopped first (CarLink refuses the route while it may run). Android keeps a force-stopped
app from running until something opens it, and FYT's own `com.syu.ms` does: the version read (static) keeps
`com.syu.carlink` bound and binds it again 0.5 to 1.5 s after it dies. So Force stop is only worth a try, and
Disable is the reliable way. Not checked on a unit: the log's `stereo's Car Link:` line shows it (#126).

### CarPlay through a ZJ socket (`/dev/socket/zj_bt_socket`, verified on one stereo, 2026-12-11)

Seen on issue #97's stereo (Topway, Unisoc ums512, Android 10, ZLink 5.4.95): the Bluetooth chip is
driven by the daemon `gocsdk` (module `CQ2161_V5.0`), which runs in a "zj 5.0" mode made for ZLink 5.
Its log (tags `blink`/`gocsdk`) shows:

- on every serial (SPP/RFCOMM) channel a phone opens, `send_zj50_carplay_connected` and a status line
  `IS<phone mac>1AIE` to its "CarPlay" control channel (`/dev/zj_bt_serial`, a pty);
- the channel's bytes on `/dev/socket/zj_bt_socket` with no framing (`send_zj50carplay_data`); this is
  what DiAuto's ZJ_SOCKET route reads, and Android Auto connected through it (2026-12-05);
- in zj 5.0 mode the classic `IB`/`JH`/`SA`/`SS` lines are not sent (`cur zj 5.0. so skip send`).

ZLink's own native library (`libzjL10001.so`) knows both this socket and the `AT#` serial protocol
of the FYT section above. `ZjSocketIap2Link` carries the iPhone's iAP2 over the socket like any
other module link: it sends the iAP2 detect marker until the phone answers, refuses a channel whose
first bytes are not iAP2, and announces the module address from `persist.zj.BTmac`.

Verified on the unit (2026-12-11, iPhone 16 on iOS 27, TLink5 disabled): wireless CarPlay
connected through the socket three times in a row, in 7 to 11 s, and played music and video. The
module offers the iPhone CarPlay with ZLink disabled; no command on `/dev/zj_bt_serial` was needed.
ZLink's native `zlink5` service kept running and did not take the iPhone's bytes (it only tries to
wake its disabled app). The iPhone often took the Wi-Fi details but opened no CarPlay connection
until a second `0x4301` start; the engine's existing resend covers that.

The unit's Wi-Fi stays on a 2.4 GHz hotspot when the driver uses one, and CarPlay's group then
shares that channel; music arrived in bursts up to 480 ms apart, which the 300 ms wireless buffer
did not cover. CarPlay audio delay High (1 s) played without a gap.

### HCT/Microntek with a GOC module (issue #258, not supported yet)

A Witson PX5 (rk3368, Android 10, Hal9k mod) has none of the markers above, so the probe says `NONE`,
yet its Android Bluetooth is a front for the module. Its logcat, from CarLink's own process:
`goc: BluetoothSocket connect::<mac>`, `goc: bluetooth send addr:<mac>`, then exactly 1.00 s later
`goc: set SocketState.CONNECTED`. The bond state of the "bonded" iPhone reads `NONE`. Every dial in the
log "connects" in about 1.0 s, and nearly all of them are closed by the stereo's side without a byte.
The engine's unreal-link check does not see it (it looks for connects under 50 ms), and must not call
it unreal: some links do carry a whole CarPlay session.

Other projects' findings, on other firmware: HCT's framework adds `BluetoothSocket.connectRfcom()` and
an exported service `android.microntek.mtcser.BlueToothService` (open-headunit
[PR #1106](https://github.com/andreknieriem/open-headunit/pull/1106), Android Auto only, socket
`goc_rfcom`); the ordinary `connect()` uses the socket `goc_spp` whatever UUID was asked for. In one
`gocsdk`, an address with no open channel makes the daemon dial the plain serial UUID (0x1101), not
iAP2's (CarConnect's static analysis); on an ECarX E02, `AT#SP` + address + the iAP2 UUID on the
module's serial line opened the right channel and wireless CarPlay worked over `goc_spp`
([DiPlay #916](https://github.com/shihabal3amri/DiPlay/issues/916)). Whether this unit's daemon does
the same is not known. The probe records `/dev/goc_serial`, the two sockets, the daemon's state and the
HCT markers (`vendor Bluetooth:` line); they decide nothing. The sockets serve one client, so they are
never connected to as a test.

### Trying it on a stereo, step by step

1. Install CarLink, open Diagnostics and check **Car stereo Bluetooth**: it should name the module
   (the full probe block is in **Share log**, right after the header).
2. On an FYT stereo (probe `FYT_MODULE`): Android Settings › Apps › Car Link (`com.syu.carlink`) ›
   **Disable** (or **Force stop** where Disable is missing), or CarLink's own switch for it (Settings › Connection, `connection/StereoCarLink`: adb
   on the stereo's own address, else `su`; only on the driver's tap). Calls keep going through the module.
3. Pair the phone with the stereo as usual (the stereo's own Bluetooth screen, i.e. the module).
4. CarLink › Settings › Connection › **Show advanced** › turn on **Wireless through the stereo's
   Bluetooth module (experimental)**.
5. On the phone, make sure Android Auto's wireless option is on; keep Wi-Fi and Location on the
   stereo on.
6. Home › **Connect** with the phone (wireless). Wait up to a minute.
7. Whatever happens, open Diagnostics › **Report on GitHub** (or **Share log**). The
   `WIRELESS_TIMING` lines above show the last step reached; the `[ZBT]`/`[BLINK]` lines around it
   say why.
8. To go back: turn the setting off (wireless is blocked again) and use the cable.

### Not ported, and why

- Upstream's daemon measurement (`ZbtProbe`, `ZbtDaemonReachability`): CarLink's own probe decides,
  and the driver opts in.
- Seeding this unit's Bluetooth address from the module (upstream uses it to announce the
  Bluetooth service so calls stay on the car): this DiAuto has no such setting.
- Join-refusal pacing, upstream's UI toggles, toasts and the main screen's Wi-Fi button.
- **CarPlay** (superseded for FYT modules 2026-11-06, see above): DiPlay's iAP2 runs over `BluetoothRfcommDuplexStream`; neither route carries iAP2.
  The setting therefore unblocks wireless Android Auto only: wireless CarPlay stays blocked before
  any engine starts ("Wireless isn't available on this stereo yet"), and Home's wireless auto-start
  still skips an iPhone. Idle Home on such a stereo says so up front ("Plug in your phone", with
  the cable help) instead of offering a Connect that can only fail (issue #6).
  Research 2026-10-27: no public source shows iAP2 through a ZJ/GOC module. ZBT's 0x105 carries
  the RFCOMM stream of the server the daemon opens for `RequestInit{enable_type=2}` (Android Auto);
  other `enable_type` values (1, 3, 8) are undocumented. Units with `/dev/zj_bt_serial` and no
  3152 daemon (issue #6's) may expose `/dev/socket/zj_bt_socket`, a raw RFCOMM stream, tested only
  with Android Auto (open-headunit [#1082](https://github.com/andreknieriem/open-headunit/issues/1082),
  draft [PR #1168](https://github.com/andreknieriem/open-headunit/pull/1168)). Whether the module
  advertises CarPlay to an iPhone and passes iAP2 (`FF 5A` link packets) through that socket is
  unknown; it would take a hex dump of the socket from such a stereo while an iPhone connects.
  PR #1168 merged 2026-10-30 and is ported for Android Auto only (docs/VENDOR_CHANGES.md): the
  probe classifies a ZLink-marker stereo whose socket accepts a connect (3152 closed) as
  `StereoBluetooth.ZJ_SOCKET`, and the driver's opt-in gives it DiAuto's `ZJ_SOCKET` route.

## Alternatives that work today

- **A cable.** USB CarPlay and USB Android Auto work on these stereos.
- **A USB wireless Android Auto (or CarPlay) dongle.** The dongle pairs with the phone over its own
  Bluetooth and Wi-Fi and presents itself to the stereo as a wired phone on USB, so CarLink's USB
  path serves it. Not yet tested with CarLink.
- **Headunit Server.** On the phone, Android Auto's developer settings offer "Start head unit
  server"; the head unit then connects to the phone over Wi-Fi (TCP port 5277), with no Bluetooth
  handshake. The vendored engine already has this client mode (`NetworkDiscovery`, `CommManager`).
  Android Auto only, the phone and stereo must share a Wi-Fi network, and the driver has to start the
  server on the phone for every drive. Not yet exposed or evaluated in CarLink.

## Stereos confirmed on a module route

Reported by testers on real units. "Rooted" means the tester's unit was rooted; CarLink's root
mode was off in every row unless it says otherwise.

| Stereo | Android | Route | Android Auto | CarPlay | Notes | Reported |
|---|---|---|---|---|---|---|
| Topway, Allwinner T3-P1 (sun8iw11p1), external OEM Bluetooth module (gocsdk) | 8.1 (API 27) | `ZJ_SOCKET` (`/dev/socket/zj_bt_socket`), stereo link mode 2 (`persist.sys.tw.link=2`) | wireless works | wireless works | One mode serves both phones; no `/dev/auto_serial` alias needed. Unit rooted, SELinux permissive; a stock unrooted unit is not yet confirmed. Test build 2026-12-20. | BARDIA156, #154 |
| Ford-type head unit, Topway/Unisoc ums512, ZLink 5 | – | `ZJ_SOCKET` | wireless works | wireless works | Android phones saved by model (#171); lost-music re-asks (#172). | thehijacker, #97 |

