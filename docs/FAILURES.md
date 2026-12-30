# Messages after a failed connection

What Home says after a failed connection, its blue button (the most likely fix) and what "Other things to
try" offers. Every one also has **Back** and **Report this problem**. "Home Wi-Fi", "Garage" and "Sara's iPhone"
stand for your own names. Rows depend on the stereo: **Use Wi-Fi Direct once** is missing where Wi-Fi Direct is
missing, and after a Wi-Fi Direct restart it is **Try Wi-Fi Direct again**. More help: [TROUBLESHOOTING.md](TROUBLESHOOTING.md).

The first column is the code's `LinkProblem`. `FailureScreenTest` checks this table against the app and writes the
current one to `app/build/failures-table.md`.

| Problem | What happened | What to do | Blue button | Other things to try |
|---|---|---|---|---|
| PHONE_DID_NOT_ANSWER: iPhone, wireless | Your iPhone didn’t answer | Unlock it and check that its Bluetooth is on. | **Try again** | Use a USB cable; Forget and pair again |
| PHONE_DID_NOT_ANSWER: Android phone, twice in a row | Your phone didn’t answer | Unlock it and check that its Bluetooth is on. | **Try again** | Use a USB cable; Forget and pair again; Wrong phone type? |
| PHONE_DID_NOT_ANSWER: over the stereo's Bluetooth module | Your iPhone didn’t answer | Unlock it and check that its Bluetooth is on. | **Try again** | Use this screen’s Bluetooth; Use a USB cable; Forget and pair again |
| PHONE_DID_NOT_ANSWER: on the cable | Your iPhone didn’t answer | Unlock it and accept the prompt on its screen. | **Try again** | Connect wirelessly; Check the cable |
| BLUETOOTH | Bluetooth connection failed | On your phone, turn Bluetooth off and on, then try again. | **Try again** | Use a USB cable; Forget and pair again |
| BLUETOOTH: its signals say Android phone | Bluetooth connection failed | On your phone, turn Bluetooth off and on, then try again. | **Try again** | Use Android Auto; Use a USB cable; Forget and pair again |
| WRONG_PHONE_TYPE: an Android phone set as iPhone | This looks like an Android phone | CarPlay only works with an iPhone. Use Android Auto for this phone. | **Use Android Auto** | Try again; Use a USB cable |
| BLUETOOTH_OFF | Bluetooth is off | Wireless connections start over Bluetooth. | **Turn on** | Use a USB cable; Try again |
| BLUETOOTH_UNUSABLE | This screen’s Bluetooth can’t reach phones | Android’s Bluetooth isn’t answering here, so use a cable. A report helps us add wireless. | **Use a USB cable** | Try again |
| NO_IPHONE_SELECTED | Pair your iPhone first | Pair it once over Bluetooth, or try a USB cable: that needs no pairing. | **Pair a phone** | Try again; Use a USB cable |
| PHONE_NOT_PAIRED | This phone isn’t paired | On your phone, open Bluetooth and pair with this screen. | **Pair a phone** | Try again; Use a USB cable |
| PAIRING_LOST | Sara’s iPhone needs to be paired again | On the phone, forget this screen in Bluetooth settings, then pair again. | **Open Bluetooth settings** | Forget and pair again; Try again; Use a USB cable |
| SAME_WIFI_DETAILS_MISSING | “Home Wi-Fi” needs its password | Your phone gets it from CarLink, then joins by itself. | **Add password** | Use Wi-Fi Direct once; Use a USB cable |
| SAME_WIFI_DETAILS_MISSING: no name known | Add your Wi-Fi password | Your phone gets it from CarLink, then joins by itself. | **Add password** | Use Wi-Fi Direct once; Use a USB cable |
| CAR_HOTSPOT_DETAILS_MISSING | Add the car hotspot | Your phone needs its name and password once. Then it joins by itself. | **Add password** | Use Wi-Fi Direct once; Use a USB cable |
| CAR_HOTSPOT_OFF | The car hotspot is off | Turn it on here. CarLink tries again when you come back. | **Open hotspot settings** | Use Wi-Fi Direct once; Use a USB cable; Try again |
| SAME_WIFI_NOT_JOINED: on no network | This screen isn’t on your Wi-Fi | Same Wi-Fi needs this screen and your phone on the same network. | **Open Wi-Fi** | Use Wi-Fi Direct once; Use a USB cable; Try again |
| SAME_WIFI_NOT_JOINED: on another network | This screen isn’t on Home Wi-Fi | It’s on Garage, but Same Wi-Fi is set up for Home Wi-Fi. | **Add Garage** | Use Wi-Fi Direct once; Open Wi-Fi; Use a USB cable |
| SAME_WIFI_PHONE_HOTSPOT | The Wi-Fi is your phone’s hotspot | A phone can’t join its own hotspot. Wi-Fi Direct doesn’t need it. | **Use Wi-Fi Direct once** | Open Wi-Fi; Use a USB cable |
| PHONE_REFUSED_WIFI: perhaps the phone's own hotspot | Your phone couldn’t join the Wi-Fi | “Home Wi-Fi” may be your phone’s own hotspot, which it can’t join. Wi-Fi Direct doesn’t need it. | **Use Wi-Fi Direct once** | Try again; Check the Wi-Fi password; Use a USB cable |
| PHONE_REFUSED_WIFI: Same Wi-Fi | Your phone couldn’t join the Wi-Fi | The password may be wrong, or the network turned the phone away. Wi-Fi Direct needs no password. | **Use Wi-Fi Direct once** | Try again; Check the Wi-Fi password; Use a USB cable |
| PHONE_REFUSED_WIFI: Wi-Fi Direct | Your phone couldn’t join the Wi-Fi | On the phone, turn Wi-Fi off and on, then try again. | **Try again** | Use a USB cable |
| PHONE_REFUSED_WIFI: after Use Wi-Fi Direct once | Your phone couldn’t join the Wi-Fi | On the phone, turn Wi-Fi off and on, then try again. | **Try Wi-Fi Direct again** | Go back to Same Wi-Fi; Use a USB cable |
| PHONE_NEVER_REACHED_CAR: Same Wi-Fi | Couldn’t connect over Wi-Fi | Your phone never opened CarPlay over this Wi-Fi. The network may block it. Wi-Fi Direct goes around it. | **Use Wi-Fi Direct once** | Try again; Check the Wi-Fi password; Use a USB cable |
| PHONE_NEVER_REACHED_CAR: Same Wi-Fi saved without a password | Couldn’t connect over Wi-Fi | This Wi-Fi is saved without a password. If it has one, add it. | **Add password** | Use Wi-Fi Direct once; Try again; Use a USB cable |
| PHONE_DID_NOT_JOIN: car hotspot | Your iPhone didn’t join the car’s Wi-Fi | It got the Wi-Fi details but stayed off that Wi-Fi. Wi-Fi Direct is another link to try. | **Use Wi-Fi Direct once** | Try again; Check the Wi-Fi password; Use a USB cable |
| CAR_WIFI_SETUP_FAILED: Wi-Fi Direct | This screen couldn’t start its Wi-Fi link | Turn Wi-Fi off and on here. CarLink tries again when you come back. | **Open Wi-Fi** | Try again; Use a USB cable |
| CAR_WIFI_SETUP_FAILED: Wi-Fi Direct, this screen has none | This screen couldn’t start its Wi-Fi link | This screen has no Wi-Fi Direct, so wireless needs its hotspot. | **Try again** (goes on to the car’s hotspot) | Use a USB cable |
| CAR_WIFI_SETUP_FAILED: car hotspot | This screen couldn’t start its Wi-Fi link | Its hotspot didn’t start. Wi-Fi Direct works without the hotspot. | **Use Wi-Fi Direct once** | Open Wi-Fi; Try again; Use a USB cable |
| WIFI_DIRECT_TAKEN | Another Wi-Fi Direct link is still open | Close it to connect. If that doesn’t help, restart the stereo. | **Close it and try again** | Open Wi-Fi; Try again; Use a USB cable |
| WIFI_OFF | Wi-Fi is off | The picture travels over Wi-Fi. This screen doesn’t need to be on a network. | **Turn on** | Use a USB cable; Try again |
| LOCATION_OFF | Location is off | While Location is off, Android hides nearby phones and Wi-Fi networks. | **Open settings** | Use a USB cable; Try again |
| PERMISSIONS | Permissions needed | CarLink needs Nearby devices and Location to connect your phone. | **Allow** | Open CarLink’s app page; Use a USB cable; Try again |
| OVERLAY | Allow CarLink to open over other apps | So CarPlay can appear as soon as your phone connects. | **Allow** | Open CarLink’s app page; Try again |
| VPN_CONSENT | Allow the CarPlay connection | Wired CarPlay runs over a private link. Android asks once to allow it. | **Allow** | Connect wirelessly; Try again |
| MIC_PRIVACY | Microphone access is off | Android blocks phones on USB while it is off. Turn it on, then plug in again. | **Open settings** | Connect wirelessly; Try again |
| CAMERA_PRIVACY | Camera access is off | Android blocks this phone on USB while it is off. Turn it on, then plug in again. | **Open settings** | Connect wirelessly; Try again |
| USB: CarPlay started and dropped | The USB connection keeps dropping | This USB port may be too weak to charge the iPhone. Less charging may help. | **Choose less charging** | Try again; Connect wirelessly; Check the cable |
| USB | USB connection failed | Unlock the phone and accept its prompt, then plug it in again. | **Try again** | Connect wirelessly; Check the cable |
| LINK_TOO_WEAK: wireless | The connection was interrupted | Keep the phone close to this screen, then try again. | **Try again** | Use Wi-Fi Direct once; Use a USB cable |
| LINK_TOO_WEAK: on the cable | The connection was interrupted | Unplug the phone and plug it in again, or try another cable. | **Try again** | Connect wirelessly; Check the cable |
| PICTURE_DECODER | This screen couldn’t show the picture | The phone connected, but the video chip couldn’t play the picture. A lighter one may work. | **Use Light picture** | Picture settings; Try again |
| PICTURE_DECODER: Picture is Light already | This screen couldn’t show the picture | The phone connected, but the video chip couldn’t play the picture. Other picture settings may work. | **Picture settings** | Try again |
| CARPLAY_AUTH_MISSING | CarPlay can’t sign in | This build of CarLink lacks the files CarPlay needs, so no iPhone can connect. Diagnostics has the details. | **Diagnostics** | Another phone |
| CARPLAY_AUTH_FAILED | CarPlay couldn’t sign in | The sign-in check failed on this screen. Try it once more. | **Try again** | Use a USB cable |
| MFI_CHIP_SILENT | This device’s MFi chip doesn’t answer | Your iPhone is fine. Restart this device, or turn off “Use this device’s MFi chip” in Settings › Connection › Show advanced. | **Try again** | Another phone; Diagnostics |
| EXTERNAL_BLUETOOTH | Wireless isn’t available on this stereo yet | Its Bluetooth is a separate module that phones can’t use for this. Try a USB cable. | **Use a USB cable** | Use this screen’s Bluetooth |
| EXTERNAL_MODULE: FYT stereo with its Car Link app | The stereo’s Bluetooth is busy or blocked | Its own Car Link 2.0 may be using it. Freeze it, and CarLink connects again. To unfreeze it: Settings › Connection. | **Freeze Car Link 2.0** | Use a USB cable; Try again; Use this screen’s Bluetooth |
| EXTERNAL_MODULE: other stereos | Couldn’t reach the stereo’s Bluetooth module | Wireless through this module is experimental and didn’t work here. Try a USB cable. | **Use a USB cable** | Try again; Use this screen’s Bluetooth |
| HEAD_UNIT_SERVER_OFF | Start Android Auto’s head unit server | Android Auto needs it to run on this screen. CarLink tries again when you come back. | **Open Android Auto settings** | Show the steps; Try again |
| HEAD_UNIT_SERVER_STUCK | Restart Android Auto’s head unit server | It is stuck on an earlier connection. CarLink tries again when you come back. | **Open Android Auto settings** | Show the steps; Try again |
| ENGINE | Couldn’t connect | CarPlay stopped unexpectedly. If it keeps happening, send a report. | **Try again** | Use a USB cable; Forget and pair again |
| (none): Android Auto on this screen | Couldn’t connect | Android Auto stopped unexpectedly. If it keeps happening, send a report. | **Try again** | Another phone |
| PHONE_REFUSED_WIFI: car hotspot, after Wi-Fi Direct failed too | Your phone couldn’t join the Wi-Fi | On the phone, turn Wi-Fi off and on, then try again. If that fails, check the Wi-Fi password. | **Try again** | Check the Wi-Fi password; Use a USB cable |
| PHONE_NEVER_REACHED_CAR: car hotspot, after Wi-Fi Direct failed too | Couldn’t connect over Wi-Fi | Your phone got the Wi-Fi details but never opened CarPlay. Turn its Wi-Fi off and on, then try again. | **Try again** | Check the Wi-Fi password; Use a USB cable |
