#!/bin/zsh
# Instala la app en la TV y deja todo listo para que arranque sola.
# Uso: ./instalar.sh IP_DE_LA_TV
set -euo pipefail
cd "${0:A:h}"
TV="${1:?Uso: ./instalar.sh IP_DE_LA_TV}"
ADB=${ADB:-$(command -v adb || echo ~/Library/Android/sdk/platform-tools/adb)}
PKG=app.tvsonosvolume
SVC=$PKG/$PKG.VolService

$ADB connect "$TV:5555"
a() { $ADB -s "$TV:5555" "$@"; }
a get-state >/dev/null || { echo "La TV no aceptó la conexión. Revisa que aceptaste el aviso de depuración en pantalla."; exit 1; }

[[ -f volumen-sonos.apk ]] || ./build.sh
a install -r volumen-sonos.apk

# Android no activa servicios de una app que nunca se abrió: se abre una vez, sin pantalla.
a shell am start -W -n $PKG/.Start >/dev/null

# Activa el servicio de accesibilidad sin quitar los que ya estaban activos.
cur=$(a shell settings get secure enabled_accessibility_services | tr -d '\r')
if [[ -z "$cur" || "$cur" == "null" ]]; then new=$SVC
elif [[ "$cur" == *$SVC* ]]; then new=$cur
else new="$cur:$SVC"; fi
a shell settings put secure enabled_accessibility_services "$new"
a shell settings put secure accessibility_enabled 1

# Las TCL bloquean al encender las apps que no tienen permiso de inicio automático.
# Se pasa la gestión de TCL Guard a manual, se da el permiso y se guarda en disco para que sobreviva al reinicio.
a shell settings put system app_auto_boot_auto_management 0
a shell appops set $PKG AUTO_START allow
a shell appops write-settings

sleep 3
if a shell dumpsys accessibility | grep -q "label=Volumen Sonos"; then
  echo "Listo. Pon la salida de audio de la TV en Óptico y prueba el volumen."
else
  echo "La app quedó instalada pero el servicio no arrancó. Corre el script otra vez."
  exit 1
fi
