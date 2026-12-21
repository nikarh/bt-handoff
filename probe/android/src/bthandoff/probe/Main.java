package bthandoff.probe;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.AttributionSource;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Looper;
import android.os.Process;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;

/**
 * The probe as the shell user (adb, or Shizuku) or root:
 * {@code CLASSPATH=/data/local/tmp/probe.jar app_process / bthandoff.probe.Main <command> ...}
 */
public final class Main {
    public static void main(String[] args) throws Exception {
        Looper.prepareMainLooper();
        Context ctx = new ShellContext(systemContext());
        Constructor<BluetoothManager> c = BluetoothManager.class.getDeclaredConstructor(Context.class);
        c.setAccessible(true);
        BluetoothAdapter adapter = c.newInstance(ctx).getAdapter();
        if (adapter == null) {
            // BluetoothManager gives no adapter when the context's package manager says there is no Bluetooth.
            java.lang.reflect.Method create =
                    BluetoothAdapter.class.getDeclaredMethod("createAdapter", AttributionSource.class);
            create.setAccessible(true);
            adapter = (BluetoothAdapter) create.invoke(null, ctx.getAttributionSource());
        }
        Probe.start(ctx, adapter, args.length == 0 ? new String[] {"info"} : args, System.out::println, () -> {
            System.out.flush();
            System.exit(0);
        });
        Looper.loop();
    }

    private static Context systemContext() throws Exception {
        Class<?> at = Class.forName("android.app.ActivityThread");
        // Registers the service managers of the mainline modules (Bluetooth among them), as an app process does.
        at.getDeclaredMethod("initializeMainlineModules").invoke(null);
        Constructor<?> ctor = at.getDeclaredConstructor();
        ctor.setAccessible(true);
        Object thread = ctor.newInstance();
        Field current = at.getDeclaredField("sCurrentActivityThread");
        current.setAccessible(true);
        current.set(null, thread);
        Field system = at.getDeclaredField("mSystemThread");
        system.setAccessible(true);
        system.setBoolean(thread, true);
        return (Context) at.getDeclaredMethod("getSystemContext").invoke(thread);
    }

    /** A context that names the caller as itself (shell or root) to the Bluetooth service. */
    static final class ShellContext extends ContextWrapper {
        private final String pkg = Process.myUid() == 0 ? "root" : "com.android.shell";

        ShellContext(Context base) {
            super(base);
        }

        @Override
        public String getPackageName() {
            return pkg;
        }

        @Override
        public String getOpPackageName() {
            return pkg;
        }

        @Override
        public AttributionSource getAttributionSource() {
            return new AttributionSource.Builder(Process.myUid()).setPackageName(pkg).build();
        }

        @Override
        public Context getApplicationContext() {
            return this;
        }
    }
}
