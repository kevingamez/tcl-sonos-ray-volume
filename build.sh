#!/bin/zsh
# Compila el APK sin Gradle, con el SDK de Android y el Java de Android Studio.
set -euo pipefail
cd "${0:A:h}"
# Por defecto usa las rutas de Android Studio en macOS. ANDROID_HOME y JAVA_HOME las cambian.
SDK=${ANDROID_HOME:-~/Library/Android/sdk}
BT=$SDK/build-tools/36.0.0
JAR=$SDK/platforms/android-35/android.jar
export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
JBR="$JAVA_HOME/bin"
export PATH="$JBR:$PATH"

rm -rf build && mkdir -p build/gen build/classes
$BT/aapt2 compile --dir res -o build/res.zip
$BT/aapt2 link -o build/base.apk -I $JAR --manifest AndroidManifest.xml build/res.zip \
  --java build/gen --min-sdk-version 26 --target-sdk-version 35
"$JBR/javac" -source 11 -target 11 -nowarn -Xlint:-options -classpath $JAR -d build/classes \
  src/app/tvsonosvolume/*.java build/gen/app/tvsonosvolume/R.java
$BT/d8 --lib $JAR --min-api 26 --output build build/classes/app/tvsonosvolume/*.class
(cd build && zip -q base.apk classes.dex)
$BT/zipalign -f 4 build/base.apk build/aligned.apk
[[ -f debug.keystore ]] || "$JBR/keytool" -genkeypair -keystore debug.keystore -storepass android \
  -keypass android -alias debug -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Volumen Sonos" >/dev/null 2>&1
PATH="$JBR:$PATH" $BT/apksigner sign --ks debug.keystore --ks-pass pass:android --out volumen-sonos.apk build/aligned.apk
echo "listo: $(pwd)/volumen-sonos.apk"
