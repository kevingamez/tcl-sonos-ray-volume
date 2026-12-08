# Sonos Ray volume with a TCL TV remote

A small Google TV app that lets the remote of a TCL TV raise and lower the volume of a Sonos Ray connected by optical cable. It also replaces the TCL warning with an overlay that shows the Ray's real volume.

Tested on a **TCL 65A400 Pro** running Google TV on Android 14, with a **Sonos Ray**.

Using an AI coding agent to set it up? Point it to [AGENTS.md](AGENTS.md), which has the exact commands, expected outputs and checks.

## The problem

The Sonos Ray only connects to a TV over optical. That cable carries audio, but not volume commands, so the TV remote cannot change the Ray's volume.

TCL Google TVs add another problem. When the output is set to optical, the TV locks its volume and every button press shows the message *"Audio output through optical fibers does not support volume adjustment"* next to a disabled slider. Sonos and TCL forums report it as a known issue with no official fix. The TCL remote also cannot learn infrared codes for other devices.

## How it works

Even with optical output, the TCL keeps moving its internal volume when you press the button. It just does not apply it to the sound. The app uses that:

1. It listens for every change of the TV's internal volume.
2. It sends the same volume to the Ray over Wi‑Fi, using the local API Sonos speakers expose.
3. It draws its own overlay exactly on top of the disabled TCL slider and the warning, so all you see is the Ray's real volume.

Mute is copied too. Mute the TV and the Ray mutes.

If you switch the audio output to the TV speakers, the app steps aside and the normal TCL UI comes back.

## What you see on screen

- **On the right**, in place of the TCL slider, a vertical bar with the volume number on top and a speaker icon at the bottom.
- **At the bottom**, in place of the warning, a pill that says "Sonos Ray" with the volume and a progress bar.
- Both disappear a few seconds later, right when the TCL warning goes away.

## Requirements

- A TCL TV with Google TV. The positions of the slider and the warning were measured on the 65A400 Pro. Other models may need them measured again, see below.
- A Sonos Ray on the same network as the TV.
- A computer with [Android Studio](https://developer.android.com/studio) installed. Only its SDK and its bundled Java are used to build and install. You do not need to open any project.
- The optical cable connected and the TV audio output set to **Optical**.

## Installation

### 1. Turn on developer mode on the TV

1. On the TV, go to **Settings → System → About**.
2. Scroll to **Android TV OS build** and press the center button of the remote 7 times, until it says you are a developer.
3. Go to **Settings → System → Developer options** and turn on **USB debugging** or **Network debugging**, whichever your TV shows.
4. Write down the TV's IP address. You can find it in **Settings → Network & Internet** by opening your network.

### 2. Download and build

Download this repository with **Code → Download ZIP** or with `git clone`, open the folder and build:

```bash
./build.sh
```

This creates `sonos-ray-volume.apk`. The script uses the paths Android Studio sets up on macOS. If your SDK or Java live somewhere else, set `ANDROID_HOME` and `JAVA_HOME` before running it.

### 3. Install on the TV

```bash
./install.sh 192.168.1.50
```

Replace `192.168.1.50` with your TV's IP. The first time, the TV shows a prompt to allow debugging from your computer. Accept it and tick the option to always allow it.

The script does everything needed:

- Installs the app.
- Enables its accessibility service. Android requires that permission for an app to draw above the system UI and to stay running.
- Allows it to start on its own when the TV turns on. TCL blocks that by default through TCL Guard, so the script switches TCL Guard's auto start management to manual and allows this app.

### 4. Use it

Set the TV audio output to **Optical** and use the volume and mute buttons on the remote as usual.

There is nothing to configure. The first time you change the volume, the app looks on the network for a speaker whose model is Sonos Ray and remembers its address. If your router ever gives the Ray a new IP, the app finds it again by itself.

## What happens if...

| Situation | What the app does |
|---|---|
| You turn the TV off and on | Keeps working |
| You unplug the TV or it restarts | Starts on its own at boot |
| The Ray gets a new IP | Finds it again on the network |
| The Ray is off or offline | The pill says "Sonos Ray is not responding" and the next press tries again |
| You switch the output to the TV speakers | Does nothing and the normal TCL UI comes back |
| You change the volume in the Sonos app | The Ray stays there until the next remote press, which sets it to the TV's number |

## Limitations

- **The TV volume is the source of truth.** The Ray always ends up at the same number as the TV. If you change it from the Sonos app, the next remote press brings it back to the TV's number.
- **Positions are measured on the 65A400 Pro at 1920×1080.** If another model or a TCL update moves the slider or the warning, they will peek out from behind. To measure them again, disable the app, press a volume button and run `adb shell dumpsys window windows`. Look for the `com.android.systemui` windows and copy their `frame` into `TCL_SLIDER` and `TCL_TOAST` in `VolService.java`.
- **It only looks for a Sonos Ray.** If you have another Sonos soundbar with optical input, change `RAY_MODEL` in `VolService.java` to that model name.
- **The app reads the volume, not the buttons.** If the TV is already at 0 or 100 and you press again, the TV reports no change.
- **A TCL system update could reset the permissions.** If the app stops starting on its own, run `./install.sh` again.

## Under the hood

Everything lives in two Java files in `src/app/tvsonosvolume/`.

- **`VolService.java`** is an accessibility service. It listens for the `VOLUME_CHANGED_ACTION` system broadcast, reads the TV volume and, when the output is optical, sends it to the Ray with a SOAP request to `RenderingControl` on port 1400. To find the Ray it uses SSDP, the same UPnP discovery Sonos uses. The two pieces of UI are `TYPE_ACCESSIBILITY_OVERLAY` windows, which sit above the TCL windows. They are created transparent at startup so they appear in the same frame as the TCL UI. While a button is held down, only the last value is sent to the Ray.
- **`Start.java`** is an empty screen that closes itself. It exists because Android does not enable services of an app that was never opened.

There is no Gradle. `build.sh` compiles directly with the SDK tools and the APK is about 20 KB.

A few findings from inspecting the TV that explain the design:

- The TCL system handles the volume keys before any app. That is why the app reads the volume instead of catching the buttons.
- The warning is shown by the TCL SystemUI when the global setting `tcl_device_out_type` is 32, which means optical output. That same setting decides where the audio goes, so it cannot be used to hide the warning.
- Auto start blocking is done by `TclAppBoot` through a custom AppOps permission called `AUTO_START`.

## Uninstall

```bash
adb connect TV_IP:5555
adb uninstall app.tvsonosvolume
```

To put TCL Guard back on automatic management:

```bash
adb shell settings put system app_auto_boot_auto_management 1
```

## Disclaimer

This project is not affiliated with TCL or Sonos. It uses the local API of Sonos speakers and standard Android features. Use it at your own risk.

## License

MIT. See [LICENSE](LICENSE).
