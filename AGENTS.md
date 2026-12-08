# Instructions for AI agents

This file tells a coding agent how to install, verify and troubleshoot this app on a user's TCL Google TV. Read the [README](README.md) first for what the app does. Every step below was run on a real TCL 65A400 Pro with a Sonos Ray.

## Ground rules

- **Ask the user before** rebooting the TV, uninstalling anything, or changing TV settings beyond what `install.sh` does.
- **Some steps need the user's hands.** Turning on developer mode, accepting the debugging prompt and picking the audio output happen on the TV with the remote. Tell the user exactly what to press and wait.
- **Never change `tcl_device_out_type`.** It decides where the audio goes. Setting it to anything other than its current value moves the sound to the TV speakers. If you change it by mistake, set it back to `32` right away.
- **`adb shell input keyevent` is safe for tests.** Volume and mute key events change the TV volume like the remote does. They do not reach accessibility services, which is fine because the app reads the volume, not the keys.
- In zsh, do not store `adb -s HOST` in a variable and call `$ADB`. Word splitting does not happen. Use a function: `a() { adb -s "$TV:5555" "$@"; }`.

## What install.sh changes on the TV

Tell the user about these before running it:

1. Installs the package `app.tvsonosvolume`.
2. Enables its accessibility service, keeping any service that was already enabled.
3. Sets `settings put system app_auto_boot_auto_management 0`, which switches TCL Guard's auto start management from automatic to manual.
4. Grants the TCL AppOps permission `AUTO_START` to the app and writes AppOps to disk.

## Step 1. Check the tools

```bash
command -v adb || ls ~/Library/Android/sdk/platform-tools/adb
ls ~/Library/Android/sdk/build-tools/36.0.0/aapt2 ~/Library/Android/sdk/platforms/android-35/android.jar
"/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin/java" -version
```

`build.sh` needs build-tools 36.0.0, platform android-35 and a JDK. On a machine without Android Studio's default paths, set `ANDROID_HOME` and `JAVA_HOME`. If something is missing, ask the user to install Android Studio, or install the SDK pieces with `sdkmanager "build-tools;36.0.0" "platforms;android-35" "platform-tools"`.

## Step 2. Find the TV

Ask the user for the TV's IP, or discover it on macOS:

```bash
dns-sd -B _androidtvremote2._tcp local.   # stop with Ctrl-C after a few seconds
dns-sd -L "NAME_FROM_ABOVE" _androidtvremote2._tcp local.
```

On Linux use `avahi-browse -rt _androidtvremote2._tcp`. Then check that network debugging is on:

```bash
nc -z -G2 TV_IP 5555 && echo "adb port open"
```

If the port is closed, developer mode or network debugging is off. Walk the user through it: **Settings → System → About**, press the center button 7 times on **Android TV OS build**, then **Settings → System → Developer options** and turn on **USB debugging** or **Network debugging**.

## Step 3. Connect

```bash
adb connect TV_IP:5555
adb devices
```

If the device shows `unauthorized`, the TV is showing a prompt. Ask the user to accept it and tick "Always allow from this computer". Then poll until it shows `device`:

```bash
until adb devices | grep -q "TV_IP:5555[[:space:]]device$"; do sleep 2; done
```

## Step 4. Check that the TV is a match

```bash
a() { adb -s TV_IP:5555 "$@"; }
a shell getprop ro.product.model              # e.g. "Smart TV" on TCL
a shell getprop ro.build.version.release      # 14 was tested
a shell settings get global tcl_device_out_type
a shell dumpsys audio | grep -m1 -oE "Devices: [a-z_]+\([0-9a-f]+\)"
```

- `tcl_device_out_type` must exist. If it prints `null`, this is not a TCL with this SystemUI and the overlay positions will not match.
- `32` and `spdif(80000)` mean the output is optical. Anything else means the user still has to choose **Optical** as the audio output. Ask them to set it in the TV sound settings, under Audio output. Do not set it yourself.

## Step 5. Check that the Sonos Ray is reachable

```bash
dns-sd -B _sonos._tcp local.                  # lists Sonos speakers
curl -s http://RAY_IP:1400/xml/device_description.xml | grep -oE "<modelName>[^<]*"
```

The app looks for `<modelName>Sonos Ray</modelName>`. If the user has a different Sonos soundbar on optical, change `RAY_MODEL` in `src/app/tvsonosvolume/VolService.java`.

## Step 6. Build and install

```bash
./build.sh
./install.sh TV_IP
```

Expected last line: `Done. Set the TV audio output to Optical and try the volume buttons.` If it says the service did not start, run `./install.sh TV_IP` again. The first bind sometimes races with the install.

## Step 7. Verify it works

Compare the TV volume with the Ray volume after a volume press:

```bash
a() { adb -s TV_IP:5555 "$@"; }
ray() { curl -s -m4 -H 'Content-Type: text/xml; charset="utf-8"' \
  -H 'SOAPACTION: "urn:schemas-upnp-org:service:RenderingControl:1#GetVolume"' \
  -d '<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:GetVolume xmlns:u="urn:schemas-upnp-org:service:RenderingControl:1"><InstanceID>0</InstanceID><Channel>Master</Channel></u:GetVolume></s:Body></s:Envelope>' \
  http://RAY_IP:1400/MediaRenderer/RenderingControl/Control | grep -oE "[0-9]+</CurrentVolume" | cut -d'<' -f1; }

a shell input keyevent KEYCODE_VOLUME_UP; sleep 2
a shell cmd media_session volume --stream 3 --get | grep -oE "volume is [0-9]+"
ray
```

Both numbers must match. The app discovers the Ray on the first press after install, and again only if the saved address stops answering. Right after a discovery the log shows it:

```bash
a logcat -d -s SonosVol:I | grep -oE "Ray found at .*"
```

Check the service is bound and the overlay looks right:

```bash
a shell dumpsys accessibility | grep -c "label=Sonos Ray Volume"   # must print 1
a shell input keyevent KEYCODE_VOLUME_UP; sleep 0.8; a shell screencap -p /sdcard/check.png
a pull /sdcard/check.png . && a shell rm /sdcard/check.png
```

In the screenshot you should see only the app's overlay: a dark vertical bar on the right and a dark pill at the bottom saying "Sonos Ray". If any part of a lighter pill or of a disabled slider shows around them, the positions do not match this TV. Go to step 9.

## Step 8. Verify it survives a reboot

Ask the user first. Then:

```bash
a reboot
# wait until it is back
until [ "$(adb -s TV_IP:5555 shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; do adb connect TV_IP:5555 >/dev/null; sleep 5; done
sleep 10; a shell dumpsys accessibility | grep -c "label=Sonos Ray Volume"   # must print 1
```

If it prints 0, look for the TCL boot blocker:

```bash
a logcat -d | grep "TclAppBoot" | grep tvsonosvolume
a shell appops get app.tvsonosvolume AUTO_START
```

`callee_does't_have_OP_AUTO_START_permission` with `AUTO_START: ignore` means the permission was not saved. Run `./install.sh TV_IP` again. It sets the permission and runs `appops write-settings`, which is what makes it survive the reboot.

## Step 9. Re-measure the overlay on another TV model

The TCL slider and warning positions are constants in `VolService.java`: `TCL_SLIDER`, `TCL_SLIDER_RADIUS` and `TCL_TOAST`. To measure them on a different TV:

```bash
a shell settings get secure enabled_accessibility_services     # save this value
a shell settings put secure enabled_accessibility_services '""' # temporarily turn the app off
a shell input keyevent KEYCODE_VOLUME_UP; sleep 0.8
a shell dumpsys window windows | grep -A40 "com.android.systemui" | grep -E "ty=|frame="
a shell screencap -p /sdcard/tcl.png && a pull /sdcard/tcl.png . && a shell rm /sdcard/tcl.png
a shell settings put secure enabled_accessibility_services "SAVED_VALUE"   # turn it back on
```

- The window with `ty=SYSTEM_ERROR` is the slider. Its `frame` is wider than what you see, so read the visible box from the screenshot. On the 65A400 Pro the window is `[1750,340][1870,740]` and the visible box is `x 1750 to 1838, y 340 to 740` with a 6 px corner radius.
- The window with `ty=SYSTEM_ALERT` is the warning pill. On the 65A400 Pro it is `[525,900][1395,1016]` with fully round ends.
- Put the visible boxes in the constants as `{x, y, width, height}`. The code adds a 2 px margin on every side so the TCL edges never peek out.
- Rebuild, reinstall and repeat the screenshot check from step 7.

## Troubleshooting

| Symptom | Cause and fix |
|---|---|
| `Bound services:{}` right after install | The bind raced with the install. Run `./install.sh TV_IP` again. |
| Not bound after reboot | TCL blocked it at boot. See step 8. |
| Volume changes on the TV but the Ray does not follow | Check `a logcat -d -s SonosVol:*`. "No Sonos Ray found" means the Ray is off, on another network, or is a different model. |
| The TCL warning still shows with nothing over it | The output is not optical, `tcl_device_out_type` is not `32`. The app intentionally does nothing on other outputs. |
| Parts of the TCL UI peek out around the overlay | Different model or firmware. Re-measure with step 9. |
| `adb` says `unauthorized` | The user has to accept the prompt on the TV. |

## Uninstall

```bash
a uninstall app.tvsonosvolume
a shell settings put system app_auto_boot_auto_management 1   # optional: TCL Guard back to automatic
```
