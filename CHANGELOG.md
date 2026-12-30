# Changelog

CarLink's releases, newest first. Versions follow `major.minor.patch`; each one is a release on
[GitHub](https://github.com/F-e-n-y-x/CarLink/releases) with its APK. The text under each version
is what the in-app update popup shows.

## [Unreleased]

- **Freeze Car Link 2.0 (FYT stereos):** when the stereo's own Car Link 2.0 blocks the Bluetooth module, the failure screen has a **Freeze** button that turns it off and connects again. The switch in Settings › Connection is now called "Freeze the stereo's Car Link 2.0". Without ADB or root, CarLink explains how to turn on ADB on the stereo. Thanks to @wipika for the idea (#126).
- **New setting, "Turn on Bluetooth":** for stereos that start with Bluetooth off. It works up to Android 12L; newer versions don't let apps do this. Off by default (#255).
- **"Keep Bluetooth music disconnected"** now also works when CarPlay's sound plays through the car's own Bluetooth. If you hear CarPlay through this stereo's Bluetooth, keep it off, or there is no sound (#202).
- **CarPlay in a launcher card (experimental):** with "Fit CarPlay to a split screen" on too, CarPlay fits the card and the full screen without reconnecting, once it has been in both. That now includes stereos whose home screen reports the card as a split screen, where it still reconnected after every start (#244).
- **Calls on FYT stereos:** when the stereo's own Bluetooth phone link comes back during CarPlay, CarLink disconnects it again (up to three times), so the first call should stay in CarPlay. After a call, CarPlay no longer takes the sound for a music stream that never plays, which could keep the stereo's own music app silent. The log now shows the stereo's audio source and whether the stereo told CarLink that it started (#126).
- **Shared logs** now say when a stereo's Bluetooth runs through the maker's own module behind Android (HCT/Microntek units), to find out why wireless CarPlay fails there (#258).
- **"Smooth video" (experimental, CarPlay)** now says what it does: it shows frames at the iPhone's own pace, so moving the map can look more even, but touches respond a little later. It works as before and is still off by default.
- **CarPlay on an upright phone or tablet:** a larger interface size no longer asks the iPhone for a picture so narrow that it answers "CarPlay does not support this display resolution". On a tall phone all sizes therefore look the same upright; in landscape nothing changes. By @layatai.
- **Car hotspot stuck after sleep:** with "Switch the car hotspot on" enabled, CarLink restarts the stereo's hotspot once when Android says it is on but it doesn't work, instead of failing every CarPlay try. This is for wireless CarPlay over the car hotspot, on stereos where CarLink has switched the hotspot on before. Not yet confirmed on a stereo. Based on work by @faizannazir for DiPlay.
- **The next drive starts by itself again (FYT and Joying stereos):** when the last drive ended with "couldn't connect", for example because the parked car lost the phone, CarLink now connects when the car is switched on instead of waiting for a tap (#132).
- **Stereos without Wi-Fi Direct:** with **Wi-Fi Direct** chosen as the connection method, CarLink now goes on to the car's hotspot and says that wireless needs it, instead of failing the same way every time (#179).
- **Smaller app:** the unused Car App library is removed.
- When CarLink restarts in the background while Android Auto keeps showing the picture (small stereos run out of memory), a phone's Bluetooth or opening CarLink no longer cuts that picture to start again. By @kthejoker20.
- CarPlay over the car hotspot no longer asks you to type the hotspot's name and password when CarLink can read them from the stereo; it uses them, as Android Auto already did. By @kthejoker20.
- A CarPlay session that was slow to close can no longer come back by itself after you press Disconnect. By @kthejoker20.
- After you disconnect wireless Android Auto, plugging in a phone or connecting CarPlay no longer runs an extra Android Auto stop first for Wi-Fi it had already released. By @kthejoker20.
- On stereos that stay in call mode after a hands-free call (MT8163), directions stay audible when Android Auto reconnects by itself after a very short wireless drop; before, they went silent until the next call. By @kthejoker20.
- "Turning on the car hotspot…" is no longer cancelled when Bluetooth or Wi-Fi changes at the same moment, which left "the car hotspot is off" on Home. By @kthejoker20.
- Removing a USB stick or dashcam no longer clears the "Switch to…?" offer for a phone that arrived over Bluetooth. By @kthejoker20.
- **Libraries:** Conscrypt 2.10.0, Kotlin 2.5.0 and Guava 33.8.0. Conscrypt's fix for CVE-2026-132784 is included, but CarLink was not affected by it.

## [1.1.2] - 2026-12-28

- **Android Auto start:** two starts at the same moment no longer disturb each other. By @0nezar0.
- **Android Auto and the car's radio:** when the stereo's radio or another app takes over the sound for good and tells Android so, the phone pauses instead of playing on unheard, and Play works again afterwards. An app that takes the sound back every time is left alone. By @jkaberg and @savaha.
- **Android Auto directions:** the end of a spoken direction is cut off less often. By @kod47 and @jkaberg.
- **Position in CarPlay:** the iPhone gets the car's position also when the stereo's clock is wrong. By @chery-coder.
- **CarPlay on Same Wi-Fi:** during a session, a Wi-Fi drop of less than about 3 seconds no longer makes CarLink restart CarPlay when the stereo gets the same address back. By @chery-coder.
- **CarPlay reconnecting behind another app** starts at the full size, so coming back to CarPlay no longer reconnects it a second time. By @jkaberg.
- **The stereo's own Car Link 2.0 (FYT stereos):** a switch in Settings › Connection turns it off and on again, so wireless can use the stereo's Bluetooth module. It uses the stereo's own ADB or root, and shows the steps where neither is available. If the stereo turns it back on after that, CarLink tells you. CarLink also connects while that app is force-stopped, for stereos without a Disable button, but some stereos open it again by themselves.
- **Steering-wheel buttons:** "Ignore a button" makes a button do nothing in CarPlay and Android Auto, for a car that already acts on it by itself (#245).
- **New advanced setting, "Keep CarPlay in the launcher card" (experimental):** for stereo home screens that show apps in small cards (#244).
- **Floating button:** after the first drive, Home says clearly when the button needs "Display over other apps" (#97).
- **CarPlay over the car's hotspot** can also start on stereos whose Android has no Wi-Fi service, when Android shows the hotspot as a wireless network connection. Where it reaches Android through a wired one, it still doesn't work. By @jkaberg.
- **60 fps in CarPlay:** with **Custom**, and with **Best** on screens smaller than 1080p, CarLink no longer lowers 60 to 30 only because the stereo's video chip doesn't list it (#174, #202).
- **Android Auto in the background:** a wireless session should no longer end after 15 seconds when the phone has nothing to send, for example with the picture hidden and no music (#174, #100). By @0nezar0.
- **Wireless connections get a fair chance:** CarLink lets a wake call to an Android phone finish before it gives up, so an unreachable phone is reported after about 54 seconds instead of 30 (#68, #137), tries once more when an iPhone doesn't join the Wi-Fi (#97), and doesn't give up on an iPhone after two very quick Bluetooth errors (#156, #165).
- **Problem reports** keep more of the reason of a failure.
- **New advanced setting, "Keep Bluetooth music disconnected":** CarLink doesn't connect the stereo's Bluetooth music again after CarPlay ends (#202).
- **New language:** Brazilian Portuguese by @andrecards.
- **CarPlay over USB** also opens on stereos that refuse to start an app's screen for a plugged-in phone (#126).
- **ADB over network on another port:** what CarLink does through the stereo's own ADB, such as allowing wired CarPlay without a prompt or reading the car hotspot's name and password, now also works on stereos that don't use the usual port 5555. By @alxrxs.

## [1.1.1] - 2026-12-27

- **New languages:** French and Spanish by @Drazozo, Slovenian by @thehijacker. Choose the language on the first setup screen or in Settings.
- **Stable or Beta:** choose in Settings › About which versions you get. Beta offers new versions earlier. It replaces "Get test versions".
- **Day and night, "System":** Android Auto can follow Android's dark theme, for stereos that switch it with the headlights (#227).
- **CarPlay music after a pause** goes on with a shorter gap (#97).
- **Steering-wheel Back button in CarPlay:** pressed when there is nothing left to go back to, it no longer opens CarLink's Settings. The CarLink icon in CarPlay still does.
- **Very wide stereo screens** (such as 1920x720) are no longer taken for a tablet when the stereo has auto-rotate on. CarPlay gets a picture in the shape of the screen, not a much larger square one that a slow stereo can't keep up with. Android Auto may look larger there; its size setting changes that.
- **New advanced setting, "Disconnect Bluetooth music":** for wireless CarPlay whose music pauses by itself or plays in the wrong place. It is off by default and doesn't work on every stereo.
- **Wi-Fi Direct already in use:** when another connection blocks wireless, CarLink says so and can close it for you.
- **Android Auto's head unit server stuck:** the restart steps now say what to do when restarting it isn't enough, with a button to the page that has Force stop (#221). By @Drazozo.
- **CarPlay with the device's own MFi chip,** for some AI boxes and stereos: Settings › Connection › Show advanced › Use this device's MFi chip. Off by default, and shown only where CarLink may open the device's I2C buses. If the chip stops answering, CarLink signs with its own files where it has them (#39). By @burakCokyildirim.
- **"CarPlay navigation" widget** on the stereo's home screen: it now says CarLink instead of DiPlay while CarPlay is not connected.
- **Picture size:** the CarPlay and Android Auto sizes now say that they apply at the next connection, while a phone is connected.
- **Setup:** Continue and Allow stay in view on small upright screens, and a fade shows when a page goes on below.
- **Update checks:** a check without internet no longer counts. CarLink tries again after 5 minutes instead of 6 hours, also while it stays open.

## [1.1.0] - 2026-12-24

**CarLink has a new look, helps you when a connection fails, and works with more stereos.** It is the biggest update so far.

**New**
- **New design** for Home, Settings, setup and Diagnostics. Setup and Settings are shorter.
- **When a connection fails,** CarLink says what happened and puts the most likely fix on the blue button.
- **Small floating button** over CarPlay and Android Auto: switch phones, dim the screen or change the picture size. Drag it where you like.
- **Two phones:** switch between an iPhone and an Android phone. Each keeps its own size. If a phone has the wrong type, CarLink says so.
- **Steering-wheel buttons:** more of them can be learned, also on stereos that report them in their own way, and for a control knob.
- **Smaller downloads:** one file per processor type.
- **Ready for translations.** CarLink is still in English; you can add your language on GitHub.

**Better connections**
- **Same Wi-Fi** works on some more routers. CarLink asks for a missing Wi-Fi password.
- **Wireless Android Auto** reconnects by itself after an interruption.
- **Wireless CarPlay music** has fewer gaps on weak Wi-Fi. For difficult stereos there is a new audio delay, Very high.
- **iPhone on the cable:** found more reliably after the car starts, and better on Android 7 stereos.
- **Car hotspot:** CarLink can switch it on by itself on more Android versions.

**For certain stereos**
- **FYT:** CarPlay stays on screen during calls and no longer reconnects when the stereo's bars appear. CarLink helps when the stereo's own app blocks the phone.
- **ZLink and Topway:** wireless CarPlay through the stereo's own Bluetooth on some models, and a button to pause zLink.
- **BYD:** Apple Maps and Google Maps can use the car's battery level.
- **Wide screens, and screens with a fixed bar:** Android Auto gets the right size, so taps land where you touch.

**Privacy and security**
- Logs you share no longer contain the car's position, street names, callers or song titles.
- Other apps on the stereo can no longer send key presses to Android Auto or stop your connection.

**Good to know**
- Tested on an Android 16 tablet with an iPhone 12 mini and a Galaxy S25 Ultra, by cable and wirelessly. Many of the fixes for certain stereos have **not** been tried on those stereos yet.
- Something moved in Settings? Expert options are now under **Advanced** at the end of each page.
- If something doesn't work, please open an issue on GitHub with the log: Settings › Diagnostics › **Share log**.

Thank you to everyone who sent code, logs and photos, especially thehijacker, burakCokyildirim, eyeslow, j0hann3sk, kthejoker20, 0nezar0 and BARDIA156.

### All changes

- A phone set to the wrong type: CarLink says "This looks like an iPhone" (or an Android phone) as soon as you pick a type that doesn't fit, and after 10 seconds instead of 30 when it doesn't answer. The Phones list no longer says "Connected" while a phone is still connecting or not answering, and tapping a phone that isn't answering starts a new try.
- CarLink can now be translated. It stays English until someone adds a language: docs/TRANSLATING.md explains how, one pull request per language (#196). Once there is one, Settings › General gets a Language choice (the same as the system, or one of the languages), which CarPlay's and Android Auto's own screens follow too.
- New screen after a failed connection: one line says what happened, one short sentence what to do, the most likely fix is the blue button with Back next to it, and "Other things to try" lists the rest. Each failure now offers something else than trying the same thing again, the sentence says why the blue button may help, and the connection line stays in view on 7-inch stereos.
- "Use Wi-Fi Direct once" replaces "Use Wi-Fi Direct" after a failure: it is for that attempt only and your connection type stays. Before, the button changed the setting without saying so. Once connected, Home says so and offers "Keep using it".
- Choosing Same Wi-Fi or Car hotspot while its password is missing now asks for it right away, on Home and in Settings; the choice is saved together with the password. With no connection under way it only saves; a wireless connection that failed starts again, for the car hotspot once the stereo has the new password. A connection over the cable is left alone.
- When wired CarPlay keeps dropping, less iPhone charging can be chosen right on the failure screen. When this screen can't show the picture, "Use Light picture" sets it, says so and connects again.
- FYT stereos: when the stereo's own Car Link app may be holding the Bluetooth module, a button opens that app's page to disable it, and CarLink tries again when you come back.
- After a failed connection "Report this problem" is one row that shows the code for your phone at full size. On a screen with a web browser it also has "Open GitHub here".
- Home after a failed connection: the step that failed now says what failed in plain words ("No link", "Didn't join", "Blocked"), instead of showing the setting ("On") in red.
- Fewer questions on top of each other: the update offer and "Finish setup" wait while Home is connecting or shows a failure, and picking another phone in the Phones list asks "Switch to …?" once, on Home.
- While CarPlay waits for the iPhone, tapping Bluetooth, Network or Phones at the bottom now opens that list. Before, it only went back to Home.
- Wi-Fi password: Save can only be tapped when the entry can work, an open Wi-Fi needs no password, and a wrong network name can be corrected right there (it replaces the old one). If the phone can't join a network that was saved without a password, Home asks for the password first. Setup now offers "Add password" too when a phone's first connection waits for it.
- When CarLink turns on Direct video output on your tap, or Android Auto needs the phone's Bluetooth switched off and on, Home says so in a line that stays until you close it, instead of a short message that is easily missed.
- Settings: "Pair a phone" opens the step-by-step pairing, and the stereo's Bluetooth settings have their own row. Rows show what the chosen value means, a setting that also changes another one says so, and with a phone connected the ones that wait for the next connection carry a tag. "Switch the car hotspot on" shows when Android's permission for it is missing, with a button to give it. "Connect over Bluetooth automatically" is now called "Connect automatically", as on Home.
- Easier to read and tap in the car: explanations are no longer in the faintest grey, and small choices are as tall as other buttons. In a split screen and on a phone held sideways, Home fits more: the buttons are no longer cut off, nor is the connection line unless a message is showing. When a first connection in setup fails, its fix is in view without scrolling.
- Missing CarPlay files no longer offer "Try again", which could only fail the same way.
- Android Auto now saves the car's position every 10 minutes or 10 km instead of about once a second while driving, which spares a slow stereo's storage. With "Send car location" off, GPS stops after one position (used for day and night by sunset) instead of running for the whole drive.
- Wireless Android Auto: when its engine crashes or Android closes it for lack of memory after the picture has shown, CarLink now reconnects by itself after 10 seconds instead of showing a failure that needs a tap.
- Android Auto no longer stays on "Starting…" without end when its engine hangs before the connection starts: CarLink now tries once more and then shows a failure with Try again, usually within a minute. If the engine can't take your settings, CarLink no longer starts it with the settings from the last connection.
- CarPlay on Android 14 and newer: leaving CarLink just as CarPlay starts could crash the app; CarPlay now starts anyway. In that case the microphone and the car's location may not work while another app is in front, until you have opened CarPlay's screen again.
- Same Wi-Fi can't work while the stereo is on the hotspot of the phone that should connect, because a phone can't join its own hotspot. When CarLink is sure of it (an iPhone's hotspot with that iPhone's name), it says so before starting and offers Wi-Fi Direct in one tap. When it only may be so, for example with an Android phone, it starts as before and says it after a failure (#183).
- Stereos with a separate Bluetooth module: a phone that connected through the module and was also paired with Android's own Bluetooth no longer stops connecting after the next app start. CarLink now remembers over which Bluetooth each phone really connected, so two phones can use different ones. When a phone doesn't answer there, CarLink tries the other Bluetooth once in the same start: this screen's own if the phone is paired with it, or the module on ZLink and ZJ stereos. There, a phone that isn't paired with this screen while another one is goes to the module at once. If your phone is already stuck, you don't have to forget it. Forgetting a phone, or switching "Always use the stereo's Bluetooth" off, also clears what CarLink learned. The "Your phone didn't answer" card now offers this screen's Bluetooth when the module was used. Your own choice on Home always wins (#183).
- On AC8227L stereos, setup, Settings and Diagnostics now warn about the stereo's own built-in Android Auto and CarPlay apps, which may take the phone before CarLink can. The advice for such apps now also says what to do when Android doesn't let you disable them: force-stop them.
- Share log and Copy full log now start with a short summary in plain English: the stereo's real Android version, the last connection tries and how each ended, changed settings, Wi-Fi state, other CarPlay and Android Auto apps on the stereo, why CarLink's processes last ended (Android 11 and newer) and which period the log covers. It contains no network names, phone names or passwords. Many problems can then be looked into without ADB commands.
- DS can now be chosen as the car brand during setup or in Settings › Car › Car brand. Like every make except BYD it is only a label.
- "Switch the car hotspot on" (Settings › Connection) now also works on Android 11 to 15 without ADB: "Modify system settings" for CarLink is enough. ADB stays the fallback where Android refuses, as Android 16 does (#186, burakCokyildirim).
- CarPlay over Same Wi-Fi: on a router that offers WPA2 and WPA3 together, the iPhone was told WPA3 and then never opened the connection; it is now told WPA2, which made it connect on the reporter's router (some networks still fail for another reason). With a WPA3-only router, allow CarLink's location permission so it can tell (#184, burakCokyildirim).
- Floating button: setup's "Display over other apps" step now says it is what shows the floating button over CarPlay and Android Auto. If it is still missing after your first connection while the floating switcher is on, Home asks for it, with Allow and Not now (Not now is remembered; turning the floating switcher off also hides it). While Home still shows "Finish setup", that card comes first.
- Privacy: when the car's hotspot didn't match the saved one, the connection log recorded its real network name, and some Android Auto lines recorded the phone's Bluetooth name. The messages known to carry network names, phone names or serial numbers are now masked when CarLink shares the log or shows it in Diagnostics, also in older saved logs, and so are the names and Wi-Fi passwords CarLink knows wherever they appear in the shared lines (a name that is an everyday word, such as "Home" or "Video", is hidden only where a message is known to carry a name).
- Privacy: CarLink no longer writes the car's position, street names from navigation, callers' names and numbers, or song titles sent by the iPhone to its logs. Before, Android Auto's log recorded the last known coordinates, and the detailed CarPlay lines in Android's own log (logcat, partly included when you share the log) recorded the position sent to the iPhone, the roads of the route, calls and what was playing. Positions in older log files are now hidden when you share the log or read it in Diagnostics.
- An Android phone paired while setup was for an iPhone (or the other way round) is no longer saved as the wrong type for good. CarLink used to save setup's "I use an iPhone" as your own choice for that phone, so it started CarPlay on an Android phone again and again, and nothing the phone showed could correct it. Now setup's choice only counts until the phone shows what it is (its Bluetooth services, a clear name such as "Galaxy S25", or a working connection); a type you choose for one phone still always wins. Test builds since 4 December may already have saved a wrong type this way. It looks the same as a type you chose, so CarLink doesn't change it by itself: tap the button Home shows when that phone doesn't connect, or change the type in the Phones list.
- When a phone doesn't answer over Bluetooth and it shows that it is the other type, CarLink stops trying the wrong one. If the type was only a guess, it switches by itself and Home says so ("Connecting with Android Auto: this phone is an Android phone"). If you chose the type, Home and the setup say "This looks like an Android phone" (or "an iPhone") with one button to switch and connect. A name any phone could have, such as "Honor" or "S25", never makes CarLink switch by itself; it only brings up that button. After two failures in a row Home and the setup also offer "Wrong phone type?".
- The Phones list can now change a phone's type (iPhone or Android phone): tap the pencil next to its Delete button.
- Failure messages now always name the right phone. When Android Auto couldn't connect over Wi-Fi, Home could say "Your iPhone didn't open CarPlay over Wi-Fi"; messages for an Android phone no longer mention an iPhone or CarPlay, and messages for an iPhone no longer mention Android Auto, except when CarLink asks you to switch between them (#183).
- Wired CarPlay that starts and is then lost: Home now suggests setting "iPhone charging over USB" to Low (Settings › Connection › Advanced), which cured it on one stereo. The hint shows when a connection fails after CarPlay had started, was lost and the iPhone came back on the cable, and while connecting after that happened twice within 10 minutes. CarLink's own USB restart of an iPhone that doesn't start CarPlay counts too; pulling the cable, an unanswered prompt or a missing picture alone doesn't. Not once Low is set (#97).
- CarLink's own screens now follow the headlights when Appearance is Follow the car, on stereos that report them (FYT, Joying, Changan/Coagent and those with a SETTING_SCREEN_ILL setting). They followed only Android's own dark mode before, which still decides until the stereo has reported its lights both on and off once, so a first drive at night looks as before. A change counts after 2 seconds, so a short tunnel doesn't flicker the screen. The status and navigation bar icons now follow CarLink's theme too (#125).
- Stereos that have no Wi-Fi Direct: CarLink again remembers this after the first refusal, so Automatic uses the car hotspot from the next connection on instead of trying Wi-Fi Direct each time. An engine update had changed the message CarLink looked for. Android Auto's refusal is now remembered too, not only CarPlay's. A Wi-Fi Direct that is only busy or fails for another reason is still tried again (#11).
- Security: other apps on the stereo can no longer send key presses straight to the Android Auto screen (the stereo key receivers stay open for wheel-key apps), and can no longer connect to the CarPlay dashboard-map service meant for other launchers (it was already refused, since CarLink never offered the switch that allows it).
- Licence: the maneuver icons CarLink sends to BYD head-up displays are now its own set, based on Google's Material Symbols (Apache License 2.0), with the same directions as before. The previous icons were under a noncommercial licence that can't be shipped in an AGPL app. About › Licenses now shows the Apache License 2.0 instead of that licence.
- Security: other apps on the stereo can no longer make CarLink stop the running CarPlay or Android Auto session and remove its Wi-Fi Direct connection, or start an automatic connection to a Bluetooth phone of their choosing, by opening CarLink's Home screen with special extras. Home now acts on those requests only when they come from CarLink itself.
- Setup's Size step now sets the size for both CarPlay and Android Auto when the two are the same when the phone connects, or while no phone is connected, so a size chosen during setup with an iPhone also fits a later Android phone. When they differ, or either is Custom, it changes only the connected phone's size; this is decided again only if a different kind of phone connects. A line under the choices always says which (#170 follow-up, thehijacker).
- Wired CarPlay on Android 7.1 stereos whose system fails to set up the USB network, so CarLink's answer never reaches the iPhone (seen on a PX3 unit): with Root mode on (Settings › Connection › Advanced), CarLink now adds the missing network route itself and removes it when the connection ends. We found no way to do this without root; with Root mode off, the report now says that the route is missing. To be confirmed on the reporter's stereo (#175, reported by lasseholland).
- CarPlay: when the stereo's video chip fails without ever showing a picture, CarLink now changes to Android's software video decoder and starts with it on later connections, at most at 75 % size and 30 fps, until the app or the stereo's firmware is updated. A stereo whose video chip has shown CarPlay before changes only after three failures in a row, and keeps the software decoder only when that happened in two runs of CarLink in a row. Settings › Display › Advanced has a new CarPlay switch, Software video decoder: it shows when CarLink switched it on by itself, and switching it off tries the video chip again. So can choosing another picture size, when the chip had only refused the old one. To be confirmed on the reporter's stereo (#175, reported by lasseholland).
- Wired CarPlay on Android 7 stereos: CarLink now closes a USB connection's network promptly when it ends, so the next connection does not find it still there, and the report notes any network left over from an earlier connection (#175, reported by lasseholland).
- Opening CarLink from a steering-wheel app that doesn't open it the way the stereo's app list does (such as FYT's Mod Config App) while CarPlay or Android Auto is connected now also goes straight back to CarPlay or Android Auto instead of stopping on Home. CarLink's report now also notes how each app opened it, to help with any app that still stops on Home (#176, reported by wipika).
- Wired CarPlay diagnostics: when CarLink resets the iPhone's USB because CarPlay has not started 8 seconds after plugging in, the report now first records what went over the USB network and whether the iPhone's USB status notifications could be read, which the reset used to cut off (#175, reported by lasseholland).
- Wired CarPlay: when the iPhone's USB network is already up before CarLink asks it to start CarPlay and the iPhone then stays silent, CarLink now asks once more after 10 seconds instead of waiting out the 30-second limit (upstream DiPlay 23788bd3, PR #1463).
- CarPlay: before the iPhone has proved its pairing, CarLink now refuses only the requests that would change the session, as upstream DiPlay does since PR #1425. CarLink used to refuse every other request as well, which could keep an older iPhone that asks for the accessory's authentication early from connecting. Two narrow cases are now refused too: a plaintext request slipped in behind the last pairing message, or begun before encryption and finished after it (upstream DiPlay PR #1425).
- FYT stereos: CarLink now takes the stereo's audio source (pausing the radio or Bluetooth music) only once CarPlay or Android Auto has actually connected, and gives it back to what was playing before when the session ends. Until now every start took it, even one that failed at once, and it was never given back, so the radio could stay switched off after CarPlay ended or never connected (reported by Lahoya3416 (#126)).
- Wireless CarPlay and Android Auto on stereos that switch Wi-Fi off when the car is turned off: CarLink now waits for Wi-Fi instead of reporting "the connection dropped" and using up its retries while Wi-Fi is off. When Wi-Fi comes back after the car starts, it connects again at once on a fresh connection, instead of waiting about 30 seconds first (#167, reported by matytakacs).
- Mazda can now be chosen as the car brand during setup or in Settings › Car › Car brand. Like every make except BYD it is a label: the phone and both engines see the same generic profile as before (by eyeslow, #178).
- Opening CarLink from the stereo's app list or a steering-wheel button while CarPlay or Android Auto is connected now goes straight back to CarPlay or Android Auto, instead of stopping on Home with "Return to CarPlay". Home is still one tap away on the CarLink button in CarPlay or Android Auto, or on the floating CarLink button (#176, requested by wipika).
- Diagnostics and Home now say plainly when the stereo's Bluetooth module has a socket but Android blocks apps from it, instead of reading as if nothing answered (#154, reported by BARDIA156).
- Wireless Android Auto through a stereo's ZJ Bluetooth socket: when the socket breaks ("Broken pipe"), CarLink now reconnects at once instead of waiting out 15 seconds (#154, reported by BARDIA156).
- Wireless CarPlay: when the iPhone sends back only part of the music Wi-Fi lost, CarLink now waits for it once instead of once per missing piece, so the music no longer stops to refill on a weak link (#97, thehijacker).
- CarPlay with Picture set to Best, Balanced or Light no longer asks for a bigger picture than the screen's video decoder can play. On a stereo whose decoder can't carry the full screen (seen on a FYT UIS7862S with a 2000x1200 screen), Best stayed black; it now uses the largest size the decoder carries, at 30 frames a second where 60 is too much, as Automatic already did. If the decoder still keeps failing on wireless CarPlay, Home now says the screen couldn't show the picture and suggests Picture: Automatic, instead of "The connection was interrupted" and advice about Wi-Fi (reported by wipika (#126)).
- Changing an Advanced picture setting (such as Direct video output) while Picture is Automatic no longer leaves CarPlay black. Picture turns Custom, and Custom used to keep sizes and HEVC left over from an earlier preset that the screen's decoder couldn't play; it now starts from what Automatic was using on this screen, for CarPlay and Android Auto, and a Custom CarPlay size, frame rate or HEVC choice the decoder says it can't play runs at what it can for that connection, while your saved Custom values stay as you set them (reported by wipika (#126)).
- CarPlay audio delay has a new choice, Very high, for stereos whose Wi-Fi stops for more than a second now and then: wireless music is buffered 3 s instead of 1 s, so those stops are no longer heard. Music then starts about 3 s after you press play, but pausing on the iPhone or the CarPlay screen still stops it at once. What had not been heard yet when you pause is kept and played first when you press play again, also after a long pause; after a skip or a seek while paused, or another track, you hear what you chose. This also works when Siri or a phone call interrupts the music. When you pause several times in a row, quiet moments in what was kept are shortened a little, so the delay does not grow; music without quiet moments may skip a fraction of a second after about six pauses in a row. Over USB, Very high is the same as High (#97, thehijacker).
- Android Auto on a stereo that keeps a bar no app can cover (for example a climate bar on a portrait 1200x1920 screen) is now told the size of the room that is really left, from the first connection, instead of the full screen, which squeezed its picture. This fixes the size only: the almost empty picture reported in #174 is still being looked into (#174, reported by fitzysean1123-ux).
- Android Auto with Picture set to Balanced or Light now fits screens of another shape than its picture: on a 1920x720 screen, for example, a third of the picture lay outside the screen and taps landed beside what you touched. Android Auto's "Stretch to fill" setting is gone, as the picture now always fills the screen in the right shape (#174).
- CarPlay and Android Auto now each keep their own interface size, so switching between an iPhone and an Android phone no longer means changing it every time. Change it from the floating panel's Picture size while connected (it applies to the connected side only), or under Settings › Display. Both start with the size you had (#97).
- Android phones that connect through a stereo's own Bluetooth module (ZLink-type) are now saved in your phone list under their own name, and an Android Auto session no longer shows your iPhone's name (#97, by thehijacker).
- Wireless CarPlay: music and audiobooks lost on Wi-Fi for a moment are now asked for again from the iPhone, so short Wi-Fi dropouts are often no longer heard. This happens at every CarPlay audio delay, but only above Normal does the music also wait a moment for them, so it works best on High (#97, by thehijacker).
- New: on stereos with the stock zLink app (ZLink/Topway units), the setup's warning before pairing and Diagnostics now offer Pause zLink, which pauses zLink with its own command instead of opening its app info, and Settings › Connection has "Pause the stereo's zLink". zLink took the USB port about 3 seconds after an iPhone was plugged in, so wired CarPlay failed (likely #97). Off unless you turn it on; turn it off again before uninstalling CarLink if you want zLink back (thanks j0hann3sk).
- Android Auto: going back to CarLink's Home during a session no longer leaves the video decoder writing to a closed screen.
- Wireless CarPlay now works through the stereo's own Bluetooth module on ZLink-type stereos that pass the phone's data through a ZJ socket (seen on a Topway/Unisoc Ford head unit with ZLink 5). Until now only Android Auto could go that way there. It is on by default with Settings › Connection › Show advanced › "Wireless through the stereo's Bluetooth module (experimental)"; pair the iPhone with the stereo's own Bluetooth and turn off the stereo's ZLink or TLink app first (#97).
- Android Auto on this screen: when Android Auto's head unit server takes CarLink's connection and never answers, Home now says so and shows how to restart the server, instead of a general "stopped unexpectedly" that Try again could not fix (#162, reported by fitzysean1123-ux).
- CarPlay over Same Wi-Fi: when CarLink is the first app on screen after the stereo wakes, it no longer stops at "not on the Same Wi-Fi network" because the stereo's Ethernet or Wi-Fi has not got its address yet. CarLink now waits for the network to come up (for up to 3 minutes) and then connects by itself, with no tap needed (#144, reported by gongloo).
- The floating CarLink button now goes all the way to the left or right edge where you drop it. It used to stop well short of the driver's side to keep clear of CarPlay's dock, so a button you had parked next to the dock may now sit at the very edge; drag it back if it covers an icon (#130, reported by gongloo).
- The floating CarLink button now also goes all the way up to the top of the screen while CarPlay or Android Auto fills the screen and the stereo's bars are hidden. On Home, and wherever a bar is showing, it still stays clear of the bars (#130, reported by gongloo).
- The floating panel's Dimmer levels (Off · 1 · 2 · 3) no longer spill out of their buttons on stereos with a larger font size (#130).
- Settings opened from CarPlay's or Android Auto's CarLink tile: Back now goes to CarLink's Home (to disconnect or switch phones) instead of straight back to the picture. "Return to CarPlay" on Settings and on Home still goes back in one tap (#130).
- Turning off CarPlay's Efficient video (HEVC), or changing Android Auto's Video codec or Video surface, now stays as you set it: with Picture on Automatic it was set back at the next connection. Changing one now turns Picture to Custom, as the other picture settings already did (Picture is one setting for CarPlay and Android Auto, so Automatic then stops setting both).
- On the first start on a stereo that tells CarLink the driver sits on the right, changing any other setting no longer saves the driving side as left.
- Settings backups made after choosing a custom picture size in the switcher can be restored again (the restore refused the whole file), and Settings › Display shows that custom CarPlay width, for example 235 mm, instead of a bare number. A backup from another CarLink version that names a setting this one does not have, or holds a value it cannot take, now restores everything else instead of failing.
- Settings backups now also keep the CarPlay audio delay, the volume levels, the microphone level, Call audio plays as, Resume music, the switcher's custom size and a driving side you chose (a restored left-hand drive no longer gives way to the side the stereo reports). Restoring a backup made before this leaves those settings as they are.
- Restoring a backup made without passwords no longer gives the car hotspot or the first Same Wi-Fi network the password of a different network saved on this screen: a network the backup changes takes the password this screen saved for that name, or none, so CarLink asks for it.
- With two phones of the same name (listed as "iPhone · …FA:43"), Home now knows which one is projecting: it is no longer offered under Switch phone, and tapping it in Phones takes you back to the projection instead of asking "Switch to …?", which over a cable ended the working cable connection and started a wireless one for the same phone. The floating switcher's phone list and Forget and re-pair tell them apart the same way. Over a cable CarLink can't tell which of the two is plugged in, so while one is on the cable both show as connected and the other can't be switched to.
- Updates: pressing Cancel and then Download & install straight away no longer fails the new download as unreadable (the stopped download used to delete the new one's file when it finally gave up). An update allowed in "Install unknown apps" while CarLink waits for the session to end now installs once, and Cancel stops it, instead of a second install or a failure showing up later.
- Wireless Android Auto: when your phone did connect back but the Bluetooth handshake then failed on this screen, and the retry heard nothing more, Home now says "Bluetooth connection failed" instead of "Your phone didn't answer" (#109).
- Settings › Connection › Show advanced: when Home's Bluetooth choice is "This screen's Bluetooth", the "Wireless through the stereo's Bluetooth module (experimental)" switch has no effect, and it now says so under the switch, with where to change it (Home › Bluetooth). A shared log also marks that switch as overridden by Home's choice (#132).
- A phone plugged in while a stereo or tablet is still starting up, before its screen lock is passed, no longer crashes CarLink: CarLink's settings cannot be read yet then, so CarLink waits and connects the phone still on the cable once the device is unlocked (from buckydajunior's fork).
- Only an iPhone starts CarPlay over USB now. Other Apple devices, like Apple's USB-C headphone adapter or a wired keyboard, no longer open CarLink's CarPlay screen and retry for ever. On FYT stereos, CarLink's iPhone check can no longer crash CarLink while the stereo's USB is still starting after ignition (#141, reported by kthejoker20).
- Diagnostics › Share log now ends with CarLink's own lines from Android's system log, from both of its processes, with names, addresses and identifiers hidden. A crash or a freeze that stopped CarLink before it could write to its own logs now leaves its trace in the log you share. Android lets an app read only its own lines, so the stereo's own messages are not in it.
- A wired iPhone left plugged in across ignition is found again: after start-up, a wake or Home, CarLink looks at the USB list for up to 30 seconds until a phone shows up, and a failed wired attempt for an iPhone still on the cable is tried once more on a wake or when Home opens (not after Disconnect, and not within a minute of a failure). A phone unplugged and plugged straight back in while its picture was up now connects again by itself instead of waiting for another replug (both from buckydajunior's fork).
- Stereos whose own system restarts during Wi-Fi Direct (seen on an MT8163 unit, 15 to 45 seconds into every Wi-Fi Direct attempt) no longer loop: after two such restarts within a day, Automatic stops using Wi-Fi Direct there, for CarPlay and Android Auto, and uses the car hotspot; Home's dialog opens Settings › Connection for its name and password. If Wi-Fi Direct is your own choice, the first restart already pauses automatic connecting and asks, and "Use car hotspot" switches you to it. A firmware update lifts the block by itself; Diagnostics shows since when Wi-Fi Direct is skipped, and Diagnostics and the failure screen offer Try Wi-Fi Direct again.
- Android Auto directions with "Separate audio streams" no longer go silent after a Bluetooth call on stereos that stay in call mode once the call ends (seen on an MT8163 unit): CarLink sets the mode back to normal, and if the stereo will not let it, puts its own audio mode over the stuck one until the next call starts or the session ends, so directions play where they usually do.
- On a stereo with its own Bluetooth module, the "wireless isn't available" screen now names only what is really blocked: where Android Auto still goes wirelessly through the module and only CarPlay can't (ZLink-type stereos, #129), it says "Wireless CarPlay isn't available on this stereo yet". It no longer promises that a cable works the same (on some ZLink stereos the stereo's own app competes for a wired iPhone), and it has a "Use this screen's Bluetooth" button that opens Home's Bluetooth choice; picking a Bluetooth there tries the connection again by itself.
- A shared log and a GitHub report now say which Bluetooth you chose on Home, whether "Always use the stereo's Bluetooth" and "Wireless through the stereo's Bluetooth module" are on, and which way the next wireless connection goes and why. The log also shows your Bluetooth pairings as they are when you share it, says how old the stereo Bluetooth check below it is, and names whether the stereo's own phone apps (FYT's Car Link, ZLink, Car Link 2.0) are on or turned off, so you are asked fewer questions after reporting a problem.
- While an iPhone connects, the Settings button on the connecting screen now opens Settings (Back returns to the connecting progress) instead of Home's front page. The attempt keeps running either way.
- Failures now say what actually happened. An iPhone that never joined the car's Wi-Fi is no longer blamed for having Wi-Fi off, a Wi-Fi problem on this screen no longer tells you to unlock your phone, and Location, Bluetooth, Wi-Fi, VPN and pairing problems each get their own message and fix. Every failure and blocked screen now has a Back button (and the Back key does the same) that returns to Home without connecting again. Same Wi-Fi on another network names both networks and offers to add the current one.
- Wired iPhone: when Android's Microphone access (or Camera access) switch in Quick settings is off, Android blocks phones on USB and the Allow dialog came back for ever. Home now says "Microphone access is off" with a button to the privacy settings, and Diagnostics lists it. CarLink also waits for the system's own USB chooser instead of opening over it, so "Always" can be ticked, and the system log no longer fills with USB permission errors.
- First-time setup is new: Hello, what this screen is in (car, two-wheeler, tablet or mobile, with an optional brand), which phone you will connect, one "Let CarLink find your phone" permission group, pairing, the first connection (the overlay and the CarPlay cable link are asked only there, only when missing) and the real first picture. Microphone, notifications and background running come after the first connection. Anything skipped or refused becomes one "Finish setup" card on Home. The questions CarLink can already answer from facts (this device, the phones it knows) arrive pre-selected.
- A missing microphone or notifications permission no longer puts Home into its Allow state or blocks a connection, and a cable connection is no longer blocked by missing Bluetooth, Wi-Fi or Location permissions: only the permissions a wireless connection really needs block it.
- CarLink now works out what your phone is from facts instead of guesses: the Bluetooth services it publishes (iPhone or Android Auto), its USB ids, and what it says itself in a CarPlay or Android Auto session (name, model, iOS version). A stronger source replaces a weaker one and a generic name never replaces a real one. Diagnostics has a Detected card listing this device (head unit, tablet or phone, with the evidence) and each phone with where every fact came from.
- Updates: an Install manually button opens the downloaded and checked update in Android's own installer screen, for stereos that block CarLink's automatic install without a word (nothing happened after the check). It shows while CarLink waits for Android's install screen and when the install failed or was cancelled. The automatic install is still tried first, and a file that fails its checks is still deleted (from 0nezar0's Changan fork).
- Android Auto closes a dropped connection at once again from the second connection after CarLink started. Until now only the first connection did: in later ones, a phone that dropped out or left Android Auto kept its old link open until CarLink stopped the session, and a reconnect to Android Auto's head unit server could find it still taken (from 0nezar0's Changan fork).
- New: on FYT stereos, the stereo's own call screen no longer covers CarPlay during a call. While CarPlay runs (over the cable or wirelessly), CarLink disconnects the stereo's own Bluetooth link to the phone (calls and music; the phone stays paired) and reconnects it when CarPlay ends, also after CarLink was closed or crashed. Calls stay in CarPlay. Where the stereo has zLink installed, CarLink also tells the stereo CarPlay runs the way zLink does, which can send the wheel's voice and call keys to CarPlay; on other FYT stereos, learn those buttons in Settings › Car. Settings › Connection › "Act as zLink for the stereo" (on by default, FYT only; #126, reported by wipika and Lahoya3416; thanks j0hann3sk).
- On those FYT stereos the voice and call keys can now be learned while CarPlay runs (Settings › Car › Steering-wheel buttons), and what you learned wins: a key learned as CarLink controls opens the switcher and never answers a call or reaches the iPhone, and a key learned as another action does that action. A press the stereo also sends as a key acts once.
- Fixed: on FYT stereos, CarPlay no longer reconnects when you come back from the stereo's home screen and its bars make CarPlay's window a little taller; the picture scales instead (thanks j0hann3sk).
- The floating switcher is now a small round button you can move anywhere over CarPlay or Android Auto: hold it for a moment, then drag. It rests where you let go, slides just clear of CarPlay's dock, Android Auto's bar and the screen edges (on the side your driving-side setting puts them), and remembers its spot for CarPlay and Android Auto separately. It shows the running phone (an iPhone or the Android robot) and one dot: green connected, amber reconnecting, red when the picture stopped. It fades after 4 seconds, never fully.
- The switcher's panel uses Home's look and parts: this connection (phone, engine, path, time), Switch phone, Dimmer (Off, 1, 2, 3 in one tap), Picture size (sizes, plus Smaller and Larger that change the picture now), Stereo apps and CarLink, then Disconnect. It opens beside the button without darkening the map, never scrolls, and closes after 8 seconds, on Back, on the button or on a tap outside (that tap no longer also presses the map). Switch and Disconnect now ask first. Connection type and Night mode left the switcher; they stay on Home and in Settings.
- A second phone plugged in during a session now asks "Switch to …?" beside the button instead of in the middle of the screen, with a line that runs down over the 30 seconds before it counts as Not now; touches elsewhere go to the map and do not answer it.
- A steering-wheel button can now be learned as CarLink controls (Settings › Car › Steering-wheel buttons): it opens and closes the switcher's panel over CarPlay or Android Auto, also where the floating button is off, with the knob or arrows moving through it. It never reaches the phone.
- The CarLink controls wheel button now also works on stereos that send their wheel buttons as messages instead of key presses (FYT, Microntek, Topway and similar), over Android Auto and, where the stereo sends them to the playing app, over CarPlay. It never reaches the phone there either, and one press opens or closes the panel once even when the stereo sends it twice.
- Steering-wheel buttons can now be learned on stereos that send them only as messages instead of key presses (Microntek and similar units, NWD, Winca, FlyAudio, Eryanet, Joying), and those learned buttons (media, voice, calls, the knob and arrows, CarLink controls) now work over CarPlay too, not only over Android Auto. A press the stereo sends both ways acts once.
- Smaller download: each release now also has one APK per processor type (arm64-v8a for most stereos and tablets, armeabi-v7a for older 32-bit stereos, x86 for Intel stereos) next to the one that fits all, and its native libraries are stored compressed. CarLink's own updater downloads the APK that matches the stereo.
- Home has a new look ("Flow Pro"): a thin status strip with the time, the state and one question with one main button on the left, a line under it that shows where Bluetooth, the network, the phone and the picture stand (a problem turns red at its place), a panel on the right that follows the state (your phones and a Connect automatically switch; the live steps with how long each took; the report code, Diagnostics and the other fixes after a failure; the phone, engine, path, time and Switch phone while connected), and a bar along the bottom for Bluetooth, Network, Phones, Diagnostics and Settings, each showing its value.
- Settings, the setup, Diagnostics, About and Home's sheets and dialogs have the same new look as Home: an icon rail (Connection, Display, Sound & voice, Car, General, then Diagnostics and About) beside flat rows, and choices with a few short options (day and night, driving side, where sound plays, text size, screen type, visual effects, audio delay, call audio, frame rate and more) are now one-tap buttons in the row instead of a sheet.
- Settings is shorter: 27 rows by default instead of 37. Each category ends in Advanced, which holds every engine option with a CarPlay | Android Auto tab, so no screen has more than 18 rows; "Show advanced" is gone. The picture settings people change most (resolution, 60 fps, HEVC, the CarPlay width) are in Display › Resolution, frame rate and video.
- Moved in Settings: Navigation's Send car location is now in Car; Appearance (CarLink's own screens), CarLink text size and Screen type are in Display, next to CarPlay's and Android Auto's day and night and interface size, so each has one place (#95); the media, directions and call levels are one Volume levels row; Back up and Restore are one row; CarPlay audio delay and Call audio plays as are in Sound › Advanced; Android Auto's Back button setting is in Car › Advanced; Root mode, Switch the car hotspot on and Android Auto on this screen are in Connection › Advanced; Diagnostics and About are at the foot of the rail, and the version (seven taps unlock Lab) is on About.
- Settings hides rows that cannot apply: Root mode where the stereo has no root (it stays while on), Android Auto on this screen where Android Auto cannot run its car mode (tablets), Switch the car hotspot on and the car hotspot details when the connection method does not use the hotspot, and Same Wi-Fi's network unless Same Wi-Fi is chosen. Nothing was removed, and backups and reports keep the same keys.
- "Start with the car" is now "Start when the car turns on", first in Settings › Connection. When ZLink, FYT's Car Link or a similar app is installed and would take the phone first, Settings › Connection and the setup's access step name it with a Turn off button that opens its app info.
- The setup is shorter: the car brand and the interface size are one step (five steps instead of six), and the welcome says in one line what CarLink is.
- Diagnostics shows what needs attention first, folds the passed checks into one row, and has Report on GitHub at the top. An update offer no longer opens over the setup, Settings or Diagnostics; it waits for Home or About (a download you started still shows).
- Changing screens is a short fade instead of a slide, and no animation at all with lite rendering or Remove animations.
- Home now shows the path the running connection really uses (for example the car hotspot after a fallback), and its connected time is right even when Home was opened in the middle of a session.
- Home can be driven with a steering-wheel knob or D-pad: the hero, the panel and the bottom bar are three focus areas, the next step is focused first, and the focused item has a clear ring.
- CarPlay's waiting screen shows the real Bluetooth state and phones instead of a fixed "On" and "1 phone".
- Diagnostics › Share log now carries the last day of CarPlay engine logs, every run of it (up to 20,000 lines per source), instead of only the newest 400 lines: a failed wireless try is still in the log after a long session that followed. Copy full log reads the same log but still trims it to fit the clipboard (from pphan93's fork).
- The smallest text on a car screen (status labels, the state pill, the dial's captions) is now 24 sp, the size CarLink sets as the minimum for a car; phones keep their usual sizes.
- Back on the first step of the setup now just leaves it: the setup shows again at the next start. Before, a stray Back ended it for good (only Settings › Set up again brought it back). The close button still skips it.
- The Automatic connection method's description now says what it does: Wi-Fi Direct, or the car hotspot when its details are saved, never Same Wi-Fi. It used to say "same Wi-Fi first", which Automatic never picks.
- On a stereo with its own Bluetooth module, Home's Ready screen without a known phone now has an Add a new phone button: it opens the phones list, which offers to connect a new iPhone or Android phone through the module. Before, it showed only text.
- Every failure on Home now offers the same buttons: its fix (where there is one), Try again and Diagnostics, next to the report's QR code. Before, some failures showed only the fix, others no Try again or no Diagnostics.
- Home's "Turn on Bluetooth" now asks Android to turn Bluetooth on (one tap in the system dialog) instead of opening the Bluetooth settings page; the settings page opens only where that dialog is missing.
- BYD: **Settings › Car › Share battery with the phone** (#115). Apple Maps in CarPlay warns at a low charge and offers chargers, and Google Maps in Android Auto treats the car as electric: charge on arrival, charging stops with charging time, and updates while driving. Choose the car model (or let CarLink learn the battery size) and the charging plugs. Off by default.
- Android Auto: the head unit now answers the phone's ping with the phone's timestamp, and acknowledges one video or audio message once instead of once per fragment.
- Steering-wheel buttons (Settings › Car) can now be learned for Left and Right (a navigation knob's turns), Up, Down, Select, Back and Home, for CarPlay and Android Auto (#106). Learn Back by pressing the car's Back button on the Back row: it no longer cancels there.
- Updated the CarPlay engine (DiPlay, 2026-11-29): wireless CarPlay no longer drops after about 50 seconds
  while its screen is hidden, as long as the iPhone is still sending sound or picture; music that goes
  silent while the stream is still running is rebuilt on its own; "Call audio plays as: Media" now uses
  DiPlay's own call media output; a wired start that was blocked after an unplug can be retried; the
  CarPlay picture keeps its size across split screen and the video player; and the stereo's own
  Bluetooth is paused without adb on more head units.
- Updated the CarPlay engine again (DiPlay, 2026-11-30): on Android 7 head units a wireless CarPlay link
  that has died is now noticed within about 20 seconds and ends the session, instead of freezing on the
  last picture for minutes; music that the car refused to start (its own Bluetooth music or a call still held the sound)
  starts again when the sound comes back (#1229), and wired music holds its level after a stall as it
  starts; the threads that carry wired CarPlay's traffic run at a higher priority, which may help wired
  CarPlay that lags on slow stereos. The diagnostic report now says why the picture stream ended and
  how long wired traffic waited.
- Android Auto over USB, "SSL Encrypt failed: SSL_write" after the phone says "Connected to your
  vehicle" (#96): the cause is not known yet. A failed write now ends the attempt at once, so the retry
  starts sooner, and a TLS failure is logged with its reason. Also fixed from open-headunit: extra
  encrypted messages a phone sends right after the link opens are handled, and a half-read answer left over
  from the phone's previous session is no longer mistaken for the new one.
- Updated the Android Auto engine (DiAuto, upstream e11553c91). Fixed: on Android 7 screens the wireless
  hotspot could be reported as running when it had no address, so the phone never found it. The
  diagnostic report also keeps the connection's own evidence now, which helps when sending a report.
- Wireless Android Auto now recovers by itself after a drop. Once a wireless link has shown a picture, a failure is retried on the same path after a 10 s pause, up to four times, before Try again is offered; a minute of stable picture starts the count again, and so does the earlier "three drops and out" rule. The pause re-checks Wi-Fi and permissions first, and Disconnect cancels it.
- A drop now says what happened ("the Android Auto stream timed out", "stopped before the first picture") instead of "the wireless link was too weak", which was a guess; the failure screen reads "Wireless projection was interrupted". Old start-up problems no longer count against the next reconnect once a picture has come.
- New setting, Settings › Connection › "Always use the stereo's Bluetooth", shown on stereos with their own Bluetooth module. On a stereo where the iPhone is also paired with this screen's Bluetooth, CarLink could judge the module a likely false positive and dial the iPhone over Android's radio, which cannot carry CarPlay. With the setting on (or after picking the stereo's Bluetooth on Home) CarLink keeps using the module, also after a restart. Off leaves the decision to CarLink.
- Fixed: on a stereo with its own Bluetooth module, Home could stay on "Plug in your phone" after the first Bluetooth check ran before the module was up; Home now follows the re-taken check. (A wireless start blocked in that window already starts again by itself once the check changes.)
- Home now says "Turning on the car hotspot…" while CarLink switches the car hotspot on for a start, instead of showing the "car hotspot is off" error with a settings button; the error only appears if switching it on fails.
- With a steering-wheel knob or D-pad, Home's Phones list returns to the phone you were on when you cancel a Switch or Forget question, as Settings' lists already do.
- A learned steering-wheel knob (Left and Right learned, Up and Down not) now walks CarLink's own screens item by item, so a knob that only turns can reach every button (#106). A four-way pad keeps its directions.
- The APK is about 0.2 MB smaller: files only the engines' own screens use (a test tone, backup pages, a map picker), which CarLink never shows, are left out.
- The update popup no longer shows "What's new" twice when the release notes start with that heading.

## [1.0.18] - 2026-11-23

- UI polish from a full-app check: the floating ball's "Wireless · Wi-Fi Direct" badge has its own row
  and no longer wraps, and "Extra large" is no longer cut to "Extra" on a phone; the long failure screens
  fit a car screen; Report a problem gives its details more room (the header's close button replaces
  Cancel); the paused card in Settings › Connection stacks on a phone; setup no longer shows the
  plugged-in phone twice; "0.3 s" and "Phone · CarPlay" no longer break mid-value.
- Fixed: wireless CarPlay started again right after a stop could sit on "Linking over Wi-Fi" for
  10 s and fail once before connecting. When the iPhone joins the car's Wi-Fi but does not open
  CarPlay within 3 s, CarLink now asks it to start once more.
- The floating ball no longer reconnects by itself when a size cannot change live (a CarPlay width wider than
  the one the session started with): it saves the size and offers **Reconnect with the new size**.
- New Lab option for CarPlay calls over USB, "Calls at phone-call rate": calls and their microphone
  use 8-32 kHz audio as stock CarPlay stereos do, for stereos where the other person hears you
  choppy or robotic.
- The floating switcher has a Custom size, in percent for both CarPlay and Android Auto (100% is
  Small), with −10, −5, +5 and +10 steps and no 250 mm limit. It is saved as Settings' Custom size
  and applies live where the session can (#83).
- Joying (QZD) stereos: CarPlay and Android Auto directions and the voice assistant now play on the
  streams the stereo treats as navigation and voice, so they mix over music instead of being muted
  with it; CarPlay calls use the stereo's call stream when its settings name one.
- Fixed: CarPlay directions over USB sounded like a phone call (#83). The iPhone picked 8 kHz audio
  for them; CarLink now asks for a higher rate. If directions go silent on your stereo, turn off
  Settings › Sound & voice › Show advanced › Clear navigation voice over USB.
- CarPlay's "Screen width reported to iPhone" (Advanced) now has 10 mm steps from 120 to 200 mm,
  so a size between the Large and Medium presets can be picked (#83).
- Navigation volume now goes up to +12 dB (Settings › Sound & voice), for CarPlay and Android Auto;
  boosted sound has its loudest peaks softened instead of clipped (#83).
- Fixed: on a phone, Home's dial no longer cuts off the connection step ("Reaching phone",
  "Phone answered") under the CarPlay or Android Auto name while connecting.
- Fixed: the delete button next to each phone in Home's Phones list is as large as the other car
  buttons (76 dp on a head unit), so it is easier to hit while parked.
- The head unit's Back button now goes back inside Android Auto instead of opening the menu to
  leave it (#72), also on Android 13 and later. Turn it off in Settings › Car › Back button goes back in Android Auto; the
  two-finger swipe from the left edge still opens the menu. Home stays the system's.
- Android Auto's audio buffer and audio queue can be set under Settings › Sound & voice › Show
  advanced (smaller = less music delay, larger = less stutter; from the next connection). Defaults
  are unchanged (#86).
- FYT and Joying stereos: with Day and night on Automatic, CarPlay and Android Auto turn dark when
  the car's lights come on, following the stereo's own light signal.
- The stereo's voice key can open Siri or Google Assistant during a session: CarLink now answers the
  voice-command request Joying stereos send (pick CarLink when the stereo asks which app to use).
  With no session it passes the press on to the screen's own assistant.
- FYT and Joying stereos: when the car is switched on, CarLink connects the last phone as soon as
  Bluetooth is back, even if the previous drive ended only minutes ago (the stop rules still apply).
- FYT and Joying stereos: Driving side starts from the side the stereo reports, until you choose one.
- Fixed: steering-wheel media buttons can be learned during Android Auto (Settings › Car ›
  Steering-wheel buttons › Learn), and keys the stereo sends as media buttons are learned too (#81,
  thanks @dorsi90).
- Updated the Android Auto engine (DiAuto, upstream a5340bb39). Fixed: wireless Android Auto stopped
  answering the phone after the car's Bluetooth dropped its listeners (for example after a phone was
  unpaired) until the app was restarted.
- Fixed: wireless Android Auto could stay waiting when the phone was already on this screen's
  Bluetooth hands-free link before Android Auto started listening; the phone is now woken over it.
- Fixed: on a BYD split screen, a wireless Android Auto picture that no longer fits its window is
  reconnected for the new window instead of staying stretched.
- Fixed: the Android Auto picture after returning from another app recovers on a real keyframe
  (upstream's version of the earlier fix), and the system bar margin is kept on the first
  connection after the app starts.
- Fixed: BYD head-up display, cluster guidance and turn card no longer go blank during a merge
  without a side (upstream DiAuto PR #88).

- FYT stereos: an iPhone plugged in while CarLink is open is now found (the firmware sends the
  plug-in only to its own Car Link app). When a session starts, CarLink asks FYT's Car Link app to
  let go of the phone, becomes the stereo's audio source so the steering-wheel media buttons and
  the knob reach CarPlay or Android Auto, and hides FYT's floating button until the session ends.
- Joying/QZD stereos (com.car.service, e.g. QCM6125): CarLink takes the stereo's audio source while
  a session runs, so the radio stops and the steering-wheel media buttons reach CarPlay or Android
  Auto, and hands the previous source back when the session ends.
- Fixed: wireless CarPlay over the car's own hotspot stalled at "Picture" on head units whose hotspot
  has no IPv6 (#93, thanks @0nezar0). On the car hotspot CarLink now offers and listens on IPv4 only,
  and the log says whether the hotspot interface carries IPv6.

- Updated the CarPlay engine (DiPlay, 2026-11-22): wireless CarPlay keeps working when one of the
  screen's addresses cannot take a connection, a screen without Wi-Fi Direct no longer retries it,
  silent Bluetooth links are retried on adapters that already carried data, and fixes for music
  skips and the wired music clock.

- Fixed: an iPhone with a custom Bluetooth name could be taken for an Android phone and get Android
  Auto instead of CarPlay (#89, #90). CarLink now treats a phone as Android only when it offers
  Android Auto's own Bluetooth service, and asks otherwise.
- Fixed: wireless CarPlay could restart every 10 to 20 s during navigation, when the iPhone sent a
  burst of route updates at once (upstream DiPlay fix).
- Fixed: a late close from a replaced CarPlay video stream no longer ends the running session
  (thanks @buckydajunior).
- New: CarPlay's Same Wi-Fi can reach the router over a wired network (a USB Ethernet adapter) instead
  of this screen's Wi-Fi (#87). Settings › Connection, with Same Wi-Fi chosen and Show advanced on:
  Over a wired network (Ethernet). The iPhone still joins the Wi-Fi.
- Fixed: wireless CarPlay music no longer gets extra silence after a Wi-Fi hiccup that already
  stalled it; lost music is filled in only while the sound is still playing.
- Fixed: wireless CarPlay over some car hotspots timed out on every attempt because the iPhone
  chose an address the car could not answer; CarLink now offers the hotspot's IPv4 address instead.

## [1.0.17] - 2026-11-18

- New: Connection method › Head unit server, a backup for wireless Android Auto when Bluetooth or
  Wi-Fi Direct fails (#70). This screen joins the phone's hotspot; turn on "Start head unit server"
  in Android Auto's developer settings first (again after every phone restart). If the server gets
  stuck, Home says how to restart it.
- New: music turns down while a CarPlay direction speaks, CarPlay's own music and other apps on the
  screen alike (#83). Settings › Sound & voice › Lower music during directions, on by default.
- New: Interface size › Extra large, and all sizes are bigger: the old Small was too small to use
  (#83). On a phone or tablet held upright, Android Auto stops at the largest size that keeps its
  full layout, and the floating switcher says so.
- New: Ford in the car brand list (#33).
- Better: with Picture on Automatic, CarPlay uses HEVC (sharper at the same data rate) where the
  screen's decoder handles it, and falls back to H.264 on a screen where HEVC shows no picture.
- Better: Report a problem says when the same report was already sent, and offers the update first
  when a newer CarLink is out.
- Fixed: Android Auto on a phone or tablet held upright: the map could be tapped but not dragged at
  the larger sizes.
- Fixed: a phone or tablet set to the BYD brand kept Android Auto's music on the phone.
- Fixed: a wired Android Auto phone whose USB link blinked ended in "unplug and plug in again";
  CarLink now restarts the link itself. Changing the size no longer reconnects after such a blink.
- Fixed: wireless was refused on a stereo whose Bluetooth module started after CarLink, until
  CarLink was restarted (thanks @pphan93). With only iPhones known, CarPlay no longer waits for
  Android Auto's engine to warm up (thanks @pphan93).
- Fixed: wireless Android Auto stopped listening for the phone after a Bluetooth error.
- Fixed: a stereo's wake signal no longer covers a running CarPlay or Android Auto picture with
  Home; Autochips quick-boot stereos start CarLink on wake; the Android Auto exit menu no longer
  crashes when the session ends (thanks @0nezar0, #84).
- Security: the CarPlay engine is hardened against malformed data from the phone (upstream DiPlay
  fixes), and Android Auto's message parser is updated (CVE-2024-7254, thanks @0nezar0).

## [1.0.16] - 2026-11-12

- New: change the interface size (Small, Medium, Large) from the floating switcher, live, in
  both CarPlay and Android Auto on a phone or tablet: no reconnect.
- New: Settings › Screen type (Automatic, Car stereo, Phone or tablet). Choose by hand if CarPlay
  shows black bars or the picture turns when it shouldn't.
- Fixed: head units with a 4G modem or a battery reading were taken for a phone, so CarPlay got a
  square picture with black bars and ignored the safe area (#33, #65). The turning layout is now
  used only with a real motion sensor and auto-rotate on.
- Fixed: CarPlay and Android Auto now look the same size side by side on a phone or tablet, and
  the floating switcher is no longer oversized while Android Auto runs. Large is a little larger.
- New: sharper Android Auto on tablets whose decoder carries it (2560x1440 HEVC).
- New Sound settings: CarPlay audio delay, sound and microphone levels, "Call audio plays as"
  Media for head units that play calls too quietly, resume music after connecting, and a call
  audio test in Diagnostics.
- New: setup asks how big CarPlay and Android Auto should look; Home names the step a
  connection failed on and offers Forget and re-pair; settings can be backed up and restored.
- New: the floating switcher has quick toggles for night mode, a screen dimmer and the stereo's
  launcher.
- Faster: CarPlay and Android Auto restart sooner over USB, and a wired CarPlay start that is
  stuck for 8 s resets the iPhone's USB once.
- Fixed: Android Auto over Wi-Fi Direct no longer waits up to 2 minutes when the screen reports
  "busy" (#40); its Wi-Fi Direct group is kept across a restart.
- Fixed: wireless CarPlay offers every hotspot address (#42), keeps its Wi-Fi link when the
  iPhone closes Bluetooth, and plays out-of-order audio packets in order.
- Better bug reports: the scanned report carries a failure summary.
- Settings › About can offer test versions (off by default).

## [1.0.15] - 2026-11-10

- Fixed: on Android 17, Home kept saying "Permissions needed" for wireless CarPlay, because its
  Allow button never asked for the new Local network permission (#38). Wireless Android Auto now
  asks for it on Android 17 too.
- Fixed: on a phone or tablet used as the screen, turning it no longer drops CarPlay to Home
  for 10-50 s; CarPlay turns with the screen.
- Fixed: CarPlay could lag behind touches on fast screens; it now runs at 60 fps where the
  hardware carries it.
- Fixed: on a phone or tablet used as the screen, Android Auto drew a phone-sized layout with
  oversized icons; it is now laid out like a car display, as CarPlay is.
- New: on a phone or tablet used as the screen, Android Auto now turns with the screen without
  reconnecting (it used to reconnect, and sometimes failed to).
- Faster and lighter on low-end head units: CarPlay uses far less video memory, Android Auto's
  buffers are smaller, and the app starts a little faster. On units with 1.5 GB of memory or
  less, CarPlay is capped at 1280x720, Android Auto uses direct video output, its engine is not
  kept running in the background, and the floating switcher starts off (Settings can turn it on).
- Fixed: when this screen cannot set up its Wi-Fi Direct link, Android Auto now says so and
  tries the next connection instead of "your phone didn't answer" (#40).
- Fixed: a green CarPlay screen on phones such as the Huawei P20 Lite (#26).
- New: CarLink now runs on Intel (x86) head units such as FYT/SYU SC9853i stereos (thanks
  j0hann3sk).
- Fixed, from DiPlay: wired CarPlay could stall when the iPhone repeated its first link message;
  the call microphone could stay silent after it failed to restart; the CarPlay picture could be
  lost after leaving split screen or closing a video; music now plays at the car's own sample
  rate; Bluetooth wake retries; and safer handling of malformed data from the phone.

## [1.0.14] - 2026-11-10

- New: Settings › Connection › Show advanced › "Switch the car hotspot on". When wireless needs
  the stereo's hotspot and it is off, CarLink switches it on and connects (#36). It needs
  "Modify system settings" for CarLink; some stereos only allow it with debugging approved.
- Fixed: an iPhone could be taken for an Android phone and sent to Android Auto every time,
  for example after pairing with a custom name or on stereos with a Bluetooth module. Home now
  asks when it isn't sure (thanks pphan93).
- Fixed: wireless Android Auto said "Wireless isn't available on this stereo yet" on some
  stereos without a real Bluetooth module (thanks pphan93).
- Fixed: CarLink closed with an error when the phone disconnected on some Android 15 tablets
  (thanks MrKeltron).
- Fixed: a crash on Android 8 when a CarPlay connection ended right as it started (thanks
  j0hann3sk).

## [1.0.13] - 2026-11-07

- Fixed: Android Auto on a screen that can rotate still showed a portrait picture after turning
  the screen to landscape (1.0.11's fix never triggered). CarLink now reconnects in the new
  orientation.
- Fixed: wireless CarPlay through a stereo's Bluetooth module was blocked with "choose an iPhone",
  although the iPhone pairs with the module, not with Android.
- Fixed: on stereos that turn Wi-Fi off while their hotspot is on, the car hotspot connection
  was blocked with "Wi-Fi is off".
- Wired CarPlay no longer stays on "Getting CarPlay ready" on head units that miss the iPhone
  reconnecting in CarPlay mode (from DiPlay).
- Android Auto ends a corrupted connection at once instead of after a long freeze (from
  open-headunit).

## [1.0.12] - 2026-11-06

- New (experimental): wireless CarPlay on FYT stereos whose Bluetooth is a separate module. Turn
  on Settings › "Use the stereo's Bluetooth module" and disable the stereo's own "Car Link" app
  (com.syu.carlink) first. If it doesn't connect, please share the log from Diagnostics.

## [1.0.11] - 2026-11-06

- Fixed: Android Auto on a screen that can rotate (a tablet or phone used as the display) was
  stretched and could not be tapped correctly after turning the screen. Now CarLink reconnects
  in the new orientation a moment after the screen turns.
- Fixed: a crash in Android Auto on head units that report no Bluetooth service.

## [1.0.10] - 2026-11-05

- Fixed: CarLink could not be installed ("App not installed", "duplicate permissions") on a
  screen that also has the Open Headunit app.
- Stereos without Wi-Fi Direct: CarLink notices it, stops retrying Wi-Fi Direct and uses the
  screen's hotspot instead. If the hotspot is off, Home says so right away.
- Stereos with a Bluetooth module that has no service CarLink can reach: Home now says up front
  that wireless CarPlay isn't available, instead of retrying every 30 seconds.
- Diagnostics: the log now shows each start-up and phone Bluetooth signal the screen sends, to
  find out why CarLink doesn't open by itself on some head units.

## [1.0.9] - 2026-11-04

- Fixed: 1.0.8 closed right after opening on Android 7 head units. If CarLink 1.0.8 does not open
  on your stereo, download and install this version by hand; your settings are kept.
- Fixed: when CarLink was missing a permission, wireless CarPlay kept retrying several times a
  second instead of waiting for you to allow it.

## [1.0.8] - 2026-11-04

- Stereos with an external Bluetooth module: wireless Android Auto and CarPlay can now go through
  the stereo's module. It is detected and turned on automatically. Tap the Bluetooth chip on Home
  to choose between the module and the screen's own Bluetooth.
- Two phones at once: when an iPhone and an Android phone both try to connect, Home asks which one
  to use instead of guessing.
- Phone list: a delete icon on each phone (forgets and unpairs it), an "Add a new phone" row, and
  phones with the same name told apart.
- A failure on Home shows a QR code: scan it with your phone to open a ready-filled GitHub issue
  with the details and log.
- Faster starts: wireless Android Auto and CarPlay, re-plugged USB phones, and quicker recovery
  when a wired iPhone drops and comes back.
- Android Auto on this screen (experimental, Settings › Connection, Show advanced) where Android
  Auto is installed and allows it.
- iPhone charging over USB (Settings › Connection, Show advanced): offer less current if wired
  CarPlay drops after a few seconds.
- Diagnostics names more problems: another projection or mirroring app, the stereo's clock, low
  storage, another VPN, the stereo joined to the phone's own hotspot, and Unisoc UMS512 chips.
- A phone that is no longer paired no longer blocks every automatic start.
- Faster CarPlay encryption on Android 7.1-8.1, CarPlay and Android Auto engine fixes from upstream.

## [1.0.7] - 2026-10-27

- Wireless CarPlay: a stuck start or an iPhone that left is noticed in seconds, and a slow first
  join is no longer cut off early.
- Turning on Location, Bluetooth or Wi-Fi from quick settings retries a blocked start right away.
- Smoother CarPlay on slow head units (wired picture path runs ahead of other work).
- Stereos with an external Bluetooth/Wi-Fi module: Home says "plug in your phone" up front.
- iPads and iPods are no longer treated as iPhones (iPadOS has no CarPlay).
- Android Auto engine fixes from open-headunit: steadier USB and wireless handshakes, fewer
  broken frames after a stride change or GL context loss, and better 5 GHz fallback.
- CarPlay engine updated to the latest DiPlay.
- "Report a problem" now names the phone and session, shows a timeline and settings, hides
  serials and MAC addresses, and can copy the full log.


<!-- more -->

## [1.0.6] - 2026-10-20

- Faster connections: USB Android Auto in about 1.3 s (was 3.2 s), wireless Android Auto in about 3 s.
- Fixed an Android Auto video glitch where the map and app bar broke up for a moment.
- A phone that was already plugged in, or still in an old Android Auto session, now connects
  without unplugging it.
- The USB permission prompt no longer comes back on every plug once "Always" was ticked.
- Setup: "Allow all" goes through every permission, asks for everything up front, shows the real
  problem with a one-tap fix, and has "Use another phone".
- Home asks for a missing Wi-Fi password right there, and offers hotspot settings or Wi-Fi Direct
  when the car hotspot is off.
- The car hotspot name and password are filled in from the stereo and can be changed in Settings.
- Tapping CarLink's tile in Android Auto or CarPlay opens CarLink's Settings; the phone stays
  connected and Return goes back.
- A plugged-in phone stays on the cable; CarLink no longer starts wireless for it.
- Slow head units get Direct video output and a lighter CarPlay picture automatically.
- CarPlay shows CarLink's icon instead of BYD's on other car brands.
- Root mode for rooted stereos (Settings › Connection, Show advanced): no permission popups, and
  Wi-Fi low-latency mode while a phone is connected.

## [1.0.5] - 2026-10-20

- USB Android Auto opens its screen again without "display over other apps" (broken since 1.0.3).
- A phone that was already plugged in when CarLink opened now connects, for CarPlay and Android Auto.
- Unplugging a phone clears its "Allow" or error screen, and plugging it in again after Disconnect
  connects it.
- The VPN "Allow" button for wired CarPlay works.
- Wireless Android Auto 17.8: CarLink completes the hands-free Bluetooth link the phone now
  requires before it starts.
- Steering-wheel buttons: Settings › Car › Steering-wheel buttons lets you press a button and use
  it for the voice assistant, answering or ending a call, play/pause, next or previous, in both
  CarPlay and Android Auto.
- Android Auto keeps its full layout with media controls on short screens when the screen density
  is automatic, and offers a widescreen layout option for ultrawide screens.
- After a CarPlay call ends, music and navigation sound come back reliably.
- If Android loses a phone's pairing, Home says so and opens Bluetooth settings to pair again.
- A warning when the stereo's own phone link may take the microphone during a call.

## [1.0.4] - 2026-10-19

- CarPlay on iOS 27 with sound but a black screen: CarLink now offers "Direct video output" (also in
  Settings › Display › Advanced) and can turn it on and reconnect in one tap.
- Wireless Android Auto on stereos whose Bluetooth is a separate module (FYT, ZLink and similar),
  as an experimental option under Settings › Connection › Show advanced.
- CarLink opens when the car's ignition wakes the stereo, not only after a full reboot.
- Android 17: Android Auto keeps its sound and microphone when it starts while another app is open.
- Both engines updated (CarPlay engine DiPlay 0.2.21, Android Auto engine DiAuto 0.3.12): wired
  CarPlay retries by itself, music controls respond on time again, steadier Wi-Fi Direct, and
  exiting Android Auto on the phone no longer reconnects it.

## [1.0.3] - 2026-10-19

- CarLink no longer refuses to connect when "Display over other apps" isn't allowed. That
  permission is only needed for the floating switcher, which falls back to an in-app prompt.
- Motorcycles: Indian two-wheeler makes (Hero, Honda, TVS, Bajaj, Royal Enfield and more) in the
  brand picker.
- Shared logs and GitHub reports leave out routine screen switches, so the useful lines fit.

## [1.0.2] - 2026-10-15

- Faster and smoother on low-end stereos: CarLink now also checks the graphics chip and CPU speed,
  so stereos with a weak GPU get the lighter look automatically (cold start about 35% faster on a
  test setup like a Unisoc UIS8581A stereo).
- Pre-compiled start-up code for a quicker first launch.
- The connecting animations redraw without rebuilding the screen.
- On stereos with little memory and no Android phone set up, the Android Auto engine is no longer
  started in advance, saving memory.

## [1.0.1] - 2026-10-15

- Stereos whose Bluetooth is a separate module (common on FYT and similar units) are now
  recognised. CarLink says plainly that wireless isn't available there yet and to use a USB
  cable, instead of asking you to re-pair, and Diagnostics shows what it found.
- Report on GitHub: one tap in Diagnostics, or on a failed connection, opens a new issue with
  the error, device details and the relevant log lines already filled in.
- CarPlay engine updated (DiPlay 0.2.19): H.264 video on stereos without a hardware HEVC
  decoder, steadier music, clearer Bluetooth errors.
- The CarPlay menu matches CarLink's light or dark theme, has larger buttons and no longer shows
  settings CarLink manages for you.
- Passwords are now removed from shared logs as well as addresses.

## [1.0.0] - 2026-10-10

The first public release of CarLink: CarPlay and Android Auto in one app for Android car
stereos, tablets and phones used as the car's display.

- Plug in or connect your phone: an iPhone gets CarPlay, an Android phone gets Android Auto.
  CarLink tells them apart by itself.
- Works over USB and wirelessly. Wireless connections use Wi-Fi Direct by default, with no router
  or hotspot needed; the car's own hotspot and the same Wi-Fi network are options.
- One Home screen with one status and one action, a step-by-step view while connecting, and a
  plain-language explanation with a one-tap fix when something is wrong.
- Settings shared by both engines (picture, interface size, day and night, driving side, sound,
  connection method), plus every engine option under Show advanced.
- A floating switcher over CarPlay and Android Auto to change phones or return to CarLink.
- First-time setup that walks through permissions, your car's brand (popular makes sold in India,
  and more; BYD adds its DiLink extras) and pairing your phone.
- Diagnostics with device checks and a shareable connection log.
- Large, glanceable controls on car screens; phone and tablet sizes elsewhere; dark and light.
  A lighter look for slow head units.
- A 16 MB download that starts quickly on low-end stereos.
- Updates itself from GitHub Releases: it asks before downloading and checks every download
  before installing it.

CarPlay is experimental and not Apple-certified: it may stop working after an iOS update.
