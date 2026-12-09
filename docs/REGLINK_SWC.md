# Reglink head units: steering-wheel buttons

Reglink stereos (the MTK6580 `CMENZX80-U1`, and other units running the same
`com.reglink.services` app) do not deliver their steering-wheel and panel buttons as Android key
events. They send proprietary Reglink key codes inside `com.reglink.services`, which dispatches
them to registered key clients. CarLink registers as one while a projection session runs and turns
the useful codes into the standard keys CarPlay and Android Auto already handle.

The OTA image this was researched from is `CMENZX80-U1_R8010_S2.02` (Android 8.1, MT6580,
`k80_bsp`). The decompiled sources used for the analysis were not committed.

## Detection

`ReglinkHeadUnit.present(context)` checks for `com.reglink.services` **as a system app** (or its
system update); a user-installed package with that name on a tablet does not count. The same check
names "Reglink" in Diagnostics (`detect/HostFacts.kt`). No setting is needed; every Reglink code
path is inactive on every other device, including the Mode behaviour and the headlight reader.

## How the keys arrive

```
steering wheel / panel
        │ MCU key lines or CAN box
        ▼
com.reglink.services KeyService          (system app, com.reglink.action.DroidCarService)
        │ dispatchKey(): model service → hook → focus client → background clients → GenericKeyHandler
        ▼
CarLink ReglinkHeadUnit                   (background IKeyCallback, only while a session runs)
```

`DroidCarService` is exported with no permission. CarLink binds to it, calls
`IDroidService.getService("Key")`, then `IKeyService.registerCallback(...)` and
`IKeyClient.enableBackground(true)`. The binder layout used (no AIDL classes are needed):

| Call | Descriptor | Transaction |
|---|---|---:|
| `getService("Key")` | `com.reglink.services.IDroidService` | 2 |
| `registerCallback` | `com.reglink.services.IKeyService` | 5 |
| `unregisterCallback` | `com.reglink.services.IKeyService` | 6 |
| `setId` | `com.reglink.services.IKeyClient` | 1 |
| `enableBackground` | `com.reglink.services.IKeyClient` | 4 |
| `keyCallback` | `com.reglink.services.IKeyCallback` | 1 |

`com.reglink.parcel.KeyEvent` is written to the parcel as `code:int`, `action:byte`,
`timestamp:long`, `handleCount:int`, `from:byte`, `holdTime:int`, `modelKey:int`, `stringKey`.

Actions: down `1`, up `3`, hold `5`. A short press has `holdTime == 0`; long presses are left to
the stereo's own handling (fast seek, mute).

## What CarLink does with them

| Button | Reglink code | CarPlay | Android Auto |
|---|---:|---|---|
| Previous | 65 | `CarPlayMediaButton.PREVIOUS` | `KEYCODE_MEDIA_PREVIOUS` |
| Next | 66 | `CarPlayMediaButton.NEXT` | `KEYCODE_MEDIA_NEXT` |
| Play | 69 | `CarPlayMediaButton.PLAY` | `KEYCODE_MEDIA_PLAY` |
| Pause | 70 | `CarPlayMediaButton.PAUSE` | `KEYCODE_MEDIA_PAUSE` |
| Play/pause | 72 | `CarPlayMediaButton.PLAY_PAUSE` | `KEYCODE_MEDIA_PLAY_PAUSE` |
| Voice / Siri | 21 | `CarPlayHostIntegration.requestSiri()` | `COMMAND_VOICE` (Assistant) |
| Answer call | 22 | `CarPlayHostIntegration.answerCall()` | `KEYCODE_CALL` |
| Hang up | 23 | `CarPlayHostIntegration.endCall()` | `KEYCODE_ENDCALL` |
| Mode, short press | 18 | projection → CarLink Home → last other app → projection | same |
| Mode, double press | 18 | show/hide the floating CarLink button | same |
| Mode, long press | 18 | the stereo's own mute toggle | same |

Mode is CarLink's own only while a session runs; otherwise the key is not consumed and the
stereo's own `modeSwitch()` runs. The source cycle closes CarLink's floating panel first when it
is open. "Last other app" comes from the stereo's `navbar.focus_window` shared variable
(`ReglinkFocus`), with the recent-task search and the stereo's own Home as fallbacks.

A long press (600 ms) of Next or Previous is a seek: CarPlay gets a held Fast Forward/Rewind
(`CarPlayHostIntegration.holdMediaButton`; the session declares the seek keys because
`CarPlaySettingsPolicy` enables DiPlay's `wheelLongPressSeek` for Reglink), Android Auto gets
`KEYCODE_MEDIA_FAST_FORWARD`/`REWIND` down and up. The short press remains one track change and
the firmware's own MediaHub `fast_forward` command is replaced. Other keys keep their long press.

Keys CarLink does not consume are left to the stereo: volume (16/17), power (15), Source (19),
Mute (20), Navi (24), Music (25), Video (26), Radio (28), EQ (31), Settings (33), Car (40), Apps
(41), AC (42), right camera (43), brightness (48/49), the D-pad (60–64), and the app keys.

## Headlights / day-night

Reglink's `DisplayController` gets the car's illumination (ILL) state from `ICarService` and
publishes it as the shared variable `day_mode` (`true` = day, `false` = night, i.e. headlights or
parking lights on). It also sends `AUTONAVI_STANDARD_BROADCAST_RECV` with `KEY_TYPE=10017` and
`EXTRA_HEADLIGHT_STATE` (1 day, 0 night) on every lamp change. The stereo's own launcher, settings
and CarPlay app follow it.

CarLink reads `day_mode` from the exported provider
`content://com.reglink.services.provider.sharedvar` at start-up and follows the AutoNavi broadcast
after that (`connection/ReglinkLights`):

* main process: `HeadUnitSignals` publishes it to CarPlay's `stereoNight` and to CarLink's own
  Automatic theme (`CarLinkCore.stereoNight`, used by `CarLinkTheme` when the driver chose
  "Follow system");
* `:aa` process: `HostIntegration.carSignalNight`, which DiAuto's CAR_SIGNAL night mode reads, and
  an `ACTION_REQUEST_NIGHT_MODE_UPDATE` so a running session switches immediately.

This applies only to CarLink's Automatic day/night; a manual Day or Night choice still wins.
`docs/VENDOR_CHANGES.md` records the small DiAuto hook.

## Engine delivery

* **CarPlay.** `CarPlayHostIntegration` has three small `// CarLink` wrappers over the running
  session's `CarPlayController`: `sendMediaButton(action)`, `answerCall()` and `endCall()`. They
  send one CarPlay media HID press and the telephony hook switch/drop. This works even when the
  CarPlay window is not in front and does not depend on BYD's call card. Voice uses the existing
  `requestSiri()` wrapper.
* **Android Auto.** The main process sends `AaProtocol.COMMAND_KEY` (explicit broadcast) with the
  Android key code and press/release; `AaCommandReceiver` in `:aa` hands it to
  `CommManager.send(keyCode, down)`. Key commands are handled at once in `onReceive`, not on the
  session command queue a USB start can block. Voice uses the existing `COMMAND_VOICE`.

## Testing

The firmware's `KeyService.dump` fires keys by name, which tests the integration without the car:

```sh
adb shell dumpsys reglink.droid Key Key_Next
adb shell dumpsys reglink.droid Key Key_Prev
adb shell dumpsys reglink.droid Key Key_Play
adb shell dumpsys reglink.droid Key Key_Phone
adb shell dumpsys reglink.droid Key Key_Phone_Hangup
adb shell dumpsys reglink.droid Key Key_Mode
# press and release separately
adb shell dumpsys reglink.droid Key Key_Next 1
adb shell dumpsys reglink.droid Key Key_Next 0
```

The dump fires with `from=3` (panel), enough for the callback and engine paths. It does not test the
physical ADC/CAN learning; that is Settings › Car › Steering-wheel buttons on the stereo.

## Files

* `carlink-core/.../connection/ReglinkHeadUnit.kt` — binder client, key routing
* `carlink-core/.../connection/ReglinkKeys.kt` — the code-to-action table (unit tested)
* `carlink-core/.../connection/ReglinkLights.kt` — `day_mode`/headlight reader (unit tested)
* `carlink-core/.../connection/ReglinkFocus.kt` — last non-CarLink screen (`navbar.focus_window`)
* `carlink-core/.../connection/DeviceEnvironment.kt` — engages it with a session
* `carlink-core/.../connection/aa/AaProtocol.kt`, `AaCommandReceiver.kt` — the `:aa` key command
* `app/.../switcher/SwitcherController.kt`, `entry/HomeLauncher.kt` — Mode source cycle and
  floating-button toggle
* `vendor/diplay/.../CarPlayHostIntegration.kt` — the three CarPlay wrappers (`docs/VENDOR_CHANGES.md`)

## Limits

Static analysis only; the adapter has not been tested on this Reglink unit. A normal app's bind to
the exported system service should work, but if the firmware's SELinux policy refuses it, the same
component works when CarLink is installed as a system/privileged app. Long presses are intentionally
not taken from the stereo, and volume/power/navigation keys stay with the stereo.
