# Volumen de la Sonos Ray con el control de una TV TCL

Una app pequeña para Google TV que hace que el control de una TV TCL suba y baje el volumen de una Sonos Ray conectada por cable óptico. También reemplaza el aviso de la TCL por una barra que muestra el volumen real de la Ray.

Probado en una **TCL 65A400 Pro** con Google TV, Android 14, y una **Sonos Ray**.

## El problema

La Sonos Ray solo se conecta a la TV por cable óptico. Por ese cable viaja el audio, pero no las órdenes de volumen. Por eso el control de la TV no puede cambiar el volumen de la Ray.

En las TCL con Google TV pasa algo más. Cuando la salida está en óptico, la TV deja el volumen fijo y cada vez que aprietas el botón muestra el aviso *"Audio output through optical fibers does not support volume adjustment"* junto a una barra desactivada. Los foros de Sonos y de TCL lo reportan como un problema conocido sin solución oficial. El control de TCL tampoco puede aprender códigos infrarrojos de otros equipos.

## Cómo lo resuelve

Aunque la salida esté en óptico, la TCL sigue moviendo su volumen interno cuando aprietas el botón. Solo que no lo aplica al sonido. La app aprovecha eso:

1. Escucha cada cambio del volumen interno de la TV.
2. Le manda ese mismo volumen a la Ray por la red Wi‑Fi, con la API local que usan los parlantes Sonos.
3. Dibuja su propia barra exactamente encima de la barra desactivada y del aviso de la TCL. Así lo único que ves es el volumen real de la Ray.

El silencio también se copia. Si silencias la TV, se silencia la Ray.

Si cambias la salida de audio a los parlantes de la TV, la app no hace nada y vuelve la interfaz normal de la TCL.

## Lo que se ve en pantalla

- **A la derecha**, en el lugar de la barra de la TCL, una barra vertical con el número de volumen arriba y un parlante abajo.
- **Abajo**, en el lugar del aviso, una píldora que dice "Sonos Ray" con el volumen y una barra.
- Las dos desaparecen solas a los pocos segundos, cuando también se va el aviso de la TCL.

## Requisitos

- Una TV TCL con Google TV. Las posiciones de la barra y del aviso están medidas en la 65A400 Pro. En otros modelos puede que haya que medirlas de nuevo, ver más abajo.
- Una Sonos Ray en la misma red que la TV.
- Una computadora con [Android Studio](https://developer.android.com/studio) instalado. Solo se usa su SDK y su Java para compilar e instalar. No hace falta abrir ningún proyecto.
- El cable óptico conectado y la salida de audio de la TV en **Óptico**.

## Instalación

### 1. Activar el modo desarrollador en la TV

1. En la TV ve a **Configuración → Sistema → Acerca de**.
2. Baja hasta **Compilación del SO de Android TV** y presiona el botón central del control 7 veces seguidas, hasta que diga que ya eres desarrollador.
3. Vuelve a **Configuración → Sistema → Opciones para desarrolladores** y activa **Depuración por USB** o **Depuración de red**, según lo que muestre tu TV.
4. Anota la IP de la TV. Está en **Configuración → Red e Internet**, entrando a tu red.

### 2. Descargar y compilar

Descarga este repositorio con el botón **Code → Download ZIP** o con `git clone`, entra a la carpeta y compila:

```bash
./build.sh
```

Esto genera `volumen-sonos.apk`. El script usa las rutas que deja Android Studio en macOS. Si tu SDK o tu Java están en otro lugar, define `ANDROID_HOME` y `JAVA_HOME` antes de correrlo.

### 3. Instalar en la TV

```bash
./instalar.sh 192.168.1.50
```

Cambia `192.168.1.50` por la IP de tu TV. La primera vez, la TV muestra un aviso para permitir la depuración desde tu computadora. Acéptalo y marca que lo recuerde.

El script hace todo lo necesario:

- Instala la app.
- Activa su servicio de accesibilidad. Android exige ese permiso para que una app pueda dibujar encima de la interfaz del sistema y para mantenerla siempre viva.
- Le da permiso para arrancar sola cuando prendes la TV. Las TCL bloquean eso por defecto con TCL Guard, así que el script pone la gestión de inicio automático de TCL Guard en manual y autoriza esta app.

### 4. Usarla

Pon la salida de audio de la TV en **Óptico** y usa los botones de volumen y silencio del control como siempre.

No hay nada que configurar. La primera vez que cambias el volumen, la app busca sola en la red un parlante cuyo modelo sea Sonos Ray y guarda su dirección. Si un día el router le cambia la IP a la Ray, la app la vuelve a buscar sola.

## Qué pasa si...

| Situación | Qué hace la app |
|---|---|
| Apagas y prendes la TV | Sigue funcionando |
| Desenchufas la TV o se reinicia | Arranca sola al prender |
| La Ray cambia de IP | La vuelve a buscar en la red |
| La Ray está apagada o sin red | La píldora dice "La Sonos Ray no responde" y el siguiente toque vuelve a intentar |
| Cambias la salida a los parlantes de la TV | No hace nada y vuelve la interfaz normal de la TCL |
| Ajustas el volumen desde la app Sonos | La Ray queda en ese valor hasta el siguiente toque del control, que la lleva al número de la TV |

## Limitaciones

- **El volumen de la TV manda.** La Ray siempre queda en el mismo número que la TV. Si la cambias desde la app Sonos, al siguiente toque del control vuelve al número de la TV.
- **Las posiciones están medidas en la 65A400 Pro a 1920×1080.** Si otro modelo o una actualización de la TCL mueve la barra o el aviso, se van a asomar por detrás. Para medirlas de nuevo, apaga la app, aprieta el volumen y corre `adb shell dumpsys window windows`. Busca las ventanas de `com.android.systemui` y copia sus `frame` en `TCL_SLIDER` y `TCL_TOAST` dentro de `VolService.java`.
- **Solo busca una Sonos Ray.** Si tienes otra barra Sonos con entrada óptica, cambia `RAY_MODEL` en `VolService.java` por el nombre de su modelo.
- **La app capta el volumen, no los botones.** Si la TV ya está en 0 o en 100 y aprietas de nuevo, la TV no avisa ningún cambio.
- **Una actualización del sistema de la TCL podría resetear los permisos.** Si la app deja de arrancar sola, vuelve a correr `./instalar.sh`.

## Cómo funciona por dentro

Todo está en dos archivos de Java dentro de `src/app/tvsonosvolume/`.

- **`VolService.java`** es un servicio de accesibilidad. Se registra para el aviso del sistema `VOLUME_CHANGED_ACTION`, lee el volumen de la TV y, si la salida es óptica, se lo manda a la Ray con una petición SOAP a `RenderingControl` en el puerto 1400. Para encontrar la Ray usa SSDP, el mismo descubrimiento de UPnP que usan los Sonos. Las dos piezas de la interfaz son ventanas de tipo `TYPE_ACCESSIBILITY_OVERLAY`, que quedan por encima de las ventanas de la TCL. Se crean transparentes al arrancar para que aparezcan en el mismo cuadro que la interfaz de la TCL. Si mantienes apretado el botón, solo se manda a la Ray el último valor.
- **`Start.java`** es una pantalla vacía que se cierra sola. Existe porque Android no activa servicios de una app que nunca se abrió.

No se usa Gradle. `build.sh` compila directo con las herramientas del SDK y el APK pesa unos 20 KB.

Algunos datos que salieron de revisar la TV y que explican el diseño:

- Las teclas de volumen las procesa el sistema de la TCL antes que cualquier app. Por eso no se pueden interceptar los botones y se lee el volumen.
- El aviso lo muestra la SystemUI de la TCL cuando el ajuste global `tcl_device_out_type` vale 32, que es la salida óptica. Ese mismo ajuste decide por dónde sale el audio, así que no sirve para esconder el aviso.
- El bloqueo de inicio automático lo hace `TclAppBoot` con un permiso propio de AppOps llamado `AUTO_START`.

## Desinstalar

```bash
adb connect IP_DE_LA_TV:5555
adb uninstall app.tvsonosvolume
```

Si quieres volver a dejar TCL Guard en gestión automática:

```bash
adb shell settings put system app_auto_boot_auto_management 1
```

## Aviso

Este proyecto no tiene relación con TCL ni con Sonos. Usa la API local de los parlantes Sonos y funciones estándar de Android. Úsalo bajo tu propio riesgo.

## Licencia

MIT. Ver [LICENSE](LICENSE).
