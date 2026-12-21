package bthandoff.probe;

import android.app.Activity;
import android.bluetooth.BluetoothManager;
import android.os.Bundle;
import android.util.Log;

/**
 * The probe as an ordinary app:
 * {@code am start -W -n bthandoff.probe/.ProbeActivity --es args "perms"}, output in {@code logcat -s BtHandoffProbe}.
 */
public final class ProbeActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        String a = getIntent().getStringExtra("args");
        String[] args = a == null || a.trim().isEmpty() ? new String[] {"info"} : a.trim().split("\\s+");
        BluetoothManager bm = getSystemService(BluetoothManager.class);
        Probe.start(this, bm == null ? null : bm.getAdapter(), args, s -> Log.i("BtHandoffProbe", s), () -> {
            Log.i("BtHandoffProbe", "# done");
            finish();
        });
    }
}
