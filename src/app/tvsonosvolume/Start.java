package app.tvsonosvolume;

import android.app.Activity;
import android.os.Bundle;

/** Solo existe para sacar la app del estado "detenida": Android no enlaza servicios de apps que nunca se abrieron. */
public class Start extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        finish();
    }
}
