package app.tvsonosvolume;

import android.accessibilityservice.AccessibilityService;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Copia el volumen de la TV a la Sonos Ray y tapa la UI de volumen de la TCL con la de la Ray.
 * La TCL se queda con las teclas de volumen antes que cualquier app, pero en salida óptica
 * igual mueve su volumen interno: eso es lo que se escucha y se copia.
 * Es un servicio de accesibilidad para que Android lo mantenga vivo y para poder dibujar
 * por encima de las ventanas del sistema.
 */
public class VolService extends AccessibilityService {
    // La Ray se busca sola en la red por su modelo. La IP encontrada se guarda y, si deja de responder, se vuelve a buscar.
    private static final String RAY_MODEL = "<modelName>Sonos Ray</modelName>";
    // valor de Settings.Global tcl_device_out_type con salida óptica, sacado de la SystemUI de la TCL
    private static final int TCL_OPTICAL = 32;

    // shortcut: posiciones de la barra y el aviso de la TCL medidas en una TCL 65A400 Pro con dumpsys window, en pantalla de 1920x1080.
    // Si otro modelo o una actualización de la TCL los mueve, hay que volver a medirlas.
    // Se tapan con 2 px de margen y el mismo centro de esquina, así no se asoma ni el antialias de la TCL.
    private static final int OUT = 2;
    private static final int[] TCL_SLIDER = {1750 - OUT, 340 - OUT, 88 + 2 * OUT, 400 + 2 * OUT};
    private static final float TCL_SLIDER_RADIUS = 6 + OUT;
    private static final int[] TCL_TOAST = {525 - OUT, 900 - OUT, 870 + 2 * OUT, 116 + 2 * OUT};
    private static final long TCL_TOAST_MS = 3500 + 400; // el aviso dura 3,5 s más su animación de salida

    private final ExecutorService net = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable hide = this::hideUi;
    private AudioManager audio;
    private SharedPreferences prefs;
    private volatile String rayIp;
    private int lastVol = -1;
    private Boolean lastMuted;
    private Slider slider;
    private Pill pill;

    // Lo que se quiere en la Ray y lo último que se le mandó. Si se mantiene apretado el botón,
    // los envíos pendientes se juntan y solo viaja el valor final.
    private volatile int wantVol = -1, wantMute = -1;
    private int sentVol = -1, sentMute = -1; // solo los toca el hilo de red

    private final BroadcastReceiver onVolume = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            sync();
        }
    };

    @Override
    protected void onServiceConnected() {
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        prefs = getSharedPreferences("ray", MODE_PRIVATE);
        rayIp = prefs.getString("ip", null);
        IntentFilter f = new IntentFilter("android.media.VOLUME_CHANGED_ACTION");
        f.addAction("android.media.STREAM_MUTE_CHANGED_ACTION");
        // Android 13+ exige declarar si el receptor acepta broadcasts de afuera: son del sistema
        if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(onVolume, f, RECEIVER_EXPORTED);
        else registerReceiver(onVolume, f);
        lastVol = toSonos(); // al arrancar no se toca la Ray, solo se copia lo que cambie después
        lastMuted = audio.isStreamMute(AudioManager.STREAM_MUSIC);

        // Las ventanas se crean y dibujan ya, transparentes: así el primer toque no espera el primer dibujo
        // y el aviso de la TCL no alcanza a verse.
        slider = new Slider(this);
        pill = new Pill(this);
        slider.setAlpha(0f);
        pill.setAlpha(0f);
        add(slider, TCL_SLIDER);
        add(pill, TCL_TOAST);
    }

    static int toSonos(int vol, int max) {
        return max <= 0 ? 0 : Math.max(0, Math.min(100, Math.round(vol * 100f / max)));
    }

    private int toSonos() {
        return toSonos(audio.getStreamVolume(AudioManager.STREAM_MUSIC), audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
    }

    private boolean optical() {
        return Settings.Global.getInt(getContentResolver(), "tcl_device_out_type", 0) == TCL_OPTICAL;
    }

    private void sync() {
        int vol = toSonos();
        boolean muted = audio.isStreamMute(AudioManager.STREAM_MUSIC);
        boolean changed = vol != lastVol || lastMuted == null || muted != lastMuted;
        lastVol = vol;
        lastMuted = muted;
        // con los parlantes de la TV la TCL maneja todo sola: ni se tapa su UI ni se toca la Ray
        if (!optical()) {
            hideUi();
            return;
        }
        // la TCL muestra su aviso en cada toque, aunque el volumen no cambie (por ejemplo en 0 o 100)
        showUi(vol, muted, null);
        if (!changed) return;
        wantVol = vol;
        wantMute = muted ? 1 : 0;
        net.execute(this::flush);
    }

    private void flush() {
        int v = wantVol, m = wantMute;
        if (v == sentVol && m == sentMute) return; // ya lo mandó un envío anterior
        try {
            try {
                if (rayIp == null) throw new IOException("Todavía no se ha encontrado la Ray");
                push(v, m);
            } catch (IOException e) {
                Log.w("SonosVol", "La Ray no respondió en " + rayIp + ", buscándola en la red", e);
                if (!rediscover()) throw e;
                push(v, m);
            }
        } catch (IOException e) {
            Log.w("SonosVol", "La Ray no responde", e);
            ui.post(() -> showUi(v, m == 1, "La Sonos Ray no responde"));
        }
    }

    private void push(int v, int m) throws IOException {
        if (v != sentVol) {
            soap("SetVolume", "<DesiredVolume>" + v + "</DesiredVolume>");
            sentVol = v;
        }
        if (m != sentMute) {
            soap("SetMute", "<DesiredMute>" + m + "</DesiredMute>");
            sentMute = m;
        }
    }

    /** Busca la Ray por SSDP, el descubrimiento de UPnP que usa Sonos, y guarda su IP. */
    private boolean rediscover() {
        byte[] q = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\n"
                + "ST: urn:schemas-upnp-org:device:ZonePlayer:1\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
        Pattern location = Pattern.compile("(?im)^LOCATION:\\s*(\\S+)");
        Set<String> seen = new HashSet<>();
        try (DatagramSocket s = new DatagramSocket()) {
            InetAddress group = InetAddress.getByName("239.255.255.250");
            for (int i = 0; i < 2; i++) s.send(new DatagramPacket(q, q.length, group, 1900)); // UDP puede perder uno
            long until = System.currentTimeMillis() + 3000;
            byte[] buf = new byte[2048];
            while (System.currentTimeMillis() < until) {
                s.setSoTimeout((int) Math.max(1, until - System.currentTimeMillis()));
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                s.receive(p);
                Matcher m = location.matcher(new String(p.getData(), 0, p.getLength(), StandardCharsets.US_ASCII));
                // cada parlante Sonos responde varias veces: su descripción se revisa una sola vez
                if (!m.find() || !seen.add(m.group(1))) continue;
                if (get(m.group(1)).contains(RAY_MODEL)) {
                    rayIp = p.getAddress().getHostAddress();
                    prefs.edit().putString("ip", rayIp).apply();
                    Log.i("SonosVol", "Ray encontrada en " + rayIp);
                    return true;
                }
            }
        } catch (IOException e) {
            Log.w("SonosVol", "No se encontró una Sonos Ray en la red", e);
        }
        return false;
    }

    private static String get(String url) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(1000);
            c.setReadTimeout(1000);
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                return out.toString("UTF-8");
            } finally {
                c.disconnect();
            }
        } catch (IOException e) {
            return ""; // un parlante que no responde simplemente no es candidato
        }
    }

    private void soap(String action, String args) throws IOException {
        String svc = "urn:schemas-upnp-org:service:RenderingControl:1";
        String body = "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
                + "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:" + action + " xmlns:u=\"" + svc + "\">"
                + "<InstanceID>0</InstanceID><Channel>Master</Channel>" + args + "</u:" + action + "></s:Body></s:Envelope>";
        HttpURLConnection c = (HttpURLConnection) new URL("http://" + rayIp + ":1400/MediaRenderer/RenderingControl/Control").openConnection();
        c.setConnectTimeout(1500);
        c.setReadTimeout(1500);
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
        c.setRequestProperty("SOAPACTION", "\"" + svc + "#" + action + "\"");
        try (OutputStream o = c.getOutputStream()) {
            o.write(body.getBytes(StandardCharsets.UTF_8));
        }
        try (InputStream in = c.getInputStream()) {
            byte[] buf = new byte[1024];
            while (in.read(buf) > 0) { } // se lee la respuesta para que la conexión se pueda reusar
        } finally {
            c.disconnect();
        }
    }

    private void showUi(int vol, boolean muted, String error) {
        slider.set(muted ? 0 : vol, muted);
        pill.set(vol, muted, error);
        // entra sin animación: si hiciera fade, la UI de la TCL se vería por detrás un instante
        for (View v : new View[]{slider, pill}) {
            v.animate().cancel();
            v.setAlpha(1f);
        }
        ui.removeCallbacks(hide);
        ui.postDelayed(hide, TCL_TOAST_MS);
    }

    private void hideUi() {
        ui.removeCallbacks(hide);
        for (View v : new View[]{slider, pill}) {
            if (v != null && v.getAlpha() > 0f) v.animate().alpha(0f).setDuration(180);
        }
    }

    private void add(View v, int[] box) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(box[2], box[3],
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.x = box[0];
        lp.y = box[1];
        ((WindowManager) getSystemService(WINDOW_SERVICE)).addView(v, lp);
    }

    private static final int BG = Color.rgb(30, 30, 32);
    private static final int TRACK = Color.argb(46, 255, 255, 255);
    private static final int DIM = Color.argb(150, 255, 255, 255);

    /** Parlante como el de la TCL: caja redondeada con cono y tweeter, tachado si está en silencio. */
    static void drawSpeaker(Canvas c, Paint p, float cx, float cy, float h, boolean slashed, int color) {
        float w = h * 0.74f, s = Math.max(2f, h / 12f);
        RectF r = new RectF(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(s);
        p.setColor(color);
        c.drawRoundRect(r, s * 1.5f, s * 1.5f, p);
        c.drawCircle(cx, cy + h * 0.14f, h * 0.2f, p);
        p.setStyle(Paint.Style.FILL);
        c.drawCircle(cx, cy - h * 0.24f, s * 0.9f, p);
        if (slashed) {
            p.setStrokeWidth(s);
            p.setStrokeCap(Paint.Cap.ROUND);
            c.drawLine(cx - w * 0.75f, cy - h * 0.6f, cx + w * 0.75f, cy + h * 0.6f, p);
        }
        p.setStyle(Paint.Style.FILL);
    }

    static void bar(Canvas c, Paint p, RectF r, float l, float t, float rr, float b, float frac, boolean vertical) {
        float half = vertical ? (rr - l) / 2 : (b - t) / 2;
        p.setColor(TRACK);
        r.set(l, t, rr, b);
        c.drawRoundRect(r, half, half, p);
        if (frac <= 0) return;
        p.setColor(Color.WHITE);
        if (vertical) r.set(l, Math.min(b - 2 * half, b - (b - t) * frac), rr, b);
        else r.set(l, t, Math.max(l + 2 * half, l + (rr - l) * frac), b);
        c.drawRoundRect(r, half, half, p);
    }

    static Paint textPaint(float size) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        p.setFontFeatureSettings("tnum"); // los números no bailan al cambiar de 9 a 10
        p.setTextSize(size);
        return p;
    }

    /** Barra vertical que tapa la de la TCL, con el mismo esquema: arriba el nivel, abajo el parlante. */
    static final class Slider extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint num = textPaint(30);
        private final RectF r = new RectF();
        private int level;
        private boolean muted;

        Slider(Context c) {
            super(c);
            num.setTextAlign(Paint.Align.CENTER);
        }

        void set(int level, boolean muted) {
            this.level = level;
            this.muted = muted;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), cx = w / 2;
            p.setColor(BG);
            r.set(0, 0, w, h);
            c.drawRoundRect(r, TCL_SLIDER_RADIUS, TCL_SLIDER_RADIUS, p);

            num.setColor(muted ? DIM : Color.WHITE);
            c.drawText(String.valueOf(muted ? 0 : level), cx, 54, num);

            bar(c, p, r, cx - 4, 82, cx + 4, h - 92, muted ? 0 : level / 100f, true);
            drawSpeaker(c, p, cx, h - 46, 34, muted, muted ? DIM : Color.WHITE);
        }
    }

    /** Píldora que tapa el aviso de la TCL sobre la salida óptica. */
    static final class Pill extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint title = textPaint(28);
        private final Paint value = textPaint(28);
        private final RectF r = new RectF();
        private int level;
        private boolean muted;
        private String error;

        Pill(Context c) {
            super(c);
            value.setTextAlign(Paint.Align.RIGHT);
        }

        void set(int level, boolean muted, String error) {
            this.level = level;
            this.muted = muted;
            this.error = error;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), left = 112, right = w - 64;
            p.setColor(BG);
            r.set(0, 0, w, h);
            c.drawRoundRect(r, h / 2, h / 2, p);

            boolean off = muted || error != null;
            drawSpeaker(c, p, 70, h / 2, 34, off, off ? DIM : Color.WHITE);

            title.setColor(Color.WHITE);
            if (error != null) {
                c.drawText(error, left, h / 2 + 10, title);
                return;
            }
            float base = h / 2 - 2;
            c.drawText("Sonos Ray", left, base, title);
            value.setColor(muted ? DIM : Color.WHITE);
            c.drawText(muted ? "Silencio" : String.valueOf(level), right, base, value);
            bar(c, p, r, left, h / 2 + 18, right, h / 2 + 24, muted ? 0 : level / 100f, false);
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onDestroy() {
        unregisterReceiver(onVolume);
        WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (slider != null) wm.removeView(slider);
        if (pill != null) wm.removeView(pill);
        net.shutdownNow();
        super.onDestroy();
    }
}
