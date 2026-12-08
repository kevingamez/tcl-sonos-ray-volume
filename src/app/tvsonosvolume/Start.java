package app.tvsonosvolume;

import android.app.Activity;
import android.os.Bundle;

/** Only exists to take the app out of the "stopped" state: Android does not bind services of apps that were never opened. */
public class Start extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        finish();
    }
}
