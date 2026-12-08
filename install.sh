#!/bin/zsh
# Installs the app on the TV and sets everything up so it starts on its own.
# Usage: ./install.sh TV_IP
set -euo pipefail
cd "${0:A:h}"
TV="${1:?Usage: ./install.sh TV_IP}"
ADB=${ADB:-$(command -v adb || echo ~/Library/Android/sdk/platform-tools/adb)}
PKG=app.tvsonosvolume
SVC=$PKG/$PKG.VolService

$ADB connect "$TV:5555"
a() { $ADB -s "$TV:5555" "$@"; }
a get-state >/dev/null || { echo "The TV refused the connection. Make sure you accepted the debugging prompt on screen."; exit 1; }

[[ -f sonos-ray-volume.apk ]] || ./build.sh
a install -r sonos-ray-volume.apk

# Android does not enable services of an app that was never opened: open it once, it has no screen.
a shell am start -W -n $PKG/.Start >/dev/null

# Enable the accessibility service without removing the ones already enabled.
cur=$(a shell settings get secure enabled_accessibility_services | tr -d '\r')
if [[ -z "$cur" || "$cur" == "null" ]]; then new=$SVC
elif [[ "$cur" == *$SVC* ]]; then new=$cur
else new="$cur:$SVC"; fi
a shell settings put secure enabled_accessibility_services "$new"
a shell settings put secure accessibility_enabled 1

# TCL TVs block apps without the auto start permission at boot.
# Switch TCL Guard to manual management, grant the permission and write it to disk so it survives a reboot.
a shell settings put system app_auto_boot_auto_management 0
a shell appops set $PKG AUTO_START allow
a shell appops write-settings

sleep 3
if a shell dumpsys accessibility | grep -q "label=Sonos Ray Volume"; then
  echo "Done. Set the TV audio output to Optical and try the volume buttons."
else
  echo "The app is installed but the service did not start. Run the script again."
  exit 1
fi
