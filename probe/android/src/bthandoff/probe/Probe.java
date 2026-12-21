package bthandoff.probe;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertisingSet;
import android.bluetooth.le.AdvertisingSetCallback;
import android.bluetooth.le.AdvertisingSetParameters;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * What an Android process can do to other Bluetooth devices: list them, connect, disconnect, forbid or allow
 * reconnecting per profile, and send and receive a BLE advertisement. The same code runs as an ordinary app
 * (ProbeActivity) and as the shell or root user (Main, through app_process), so the two can be compared.
 */
public final class Probe {
    public interface Out {
        void line(String s);
    }

    /** Company ID 0xFFFF is reserved for tests; the payload starts with "BTHO". */
    static final int TEST_COMPANY = 0xFFFF;
    static final byte[] MAGIC = {'B', 'T', 'H', 'O'};
    /** A locally administered address no real device has. */
    static final String FAKE = "02:00:00:00:00:01";

    static final int[] PROFILES = {1, 2, 4, 22};
    static final int POLICY_FORBIDDEN = 0;
    static final int POLICY_ALLOWED = 100;

    private final Context ctx;
    private final BluetoothAdapter adapter;
    private final String[] args;
    private final Out out;
    private final Runnable done;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<Integer, BluetoothProfile> proxies = new TreeMap<>();
    private int pending;
    private boolean started;

    private Probe(Context ctx, BluetoothAdapter adapter, String[] args, Out out, Runnable done) {
        this.ctx = ctx;
        this.adapter = adapter;
        this.args = args;
        this.out = out;
        this.done = done;
    }

    public static void start(Context ctx, BluetoothAdapter adapter, String[] args, Out out, Runnable done) {
        new Probe(ctx, adapter, args, out, done).begin();
    }

    static String profileName(int p) {
        switch (p) {
            case 1: return "HEADSET";
            case 2: return "A2DP";
            case 4: return "HID_HOST";
            case 22: return "LE_AUDIO";
            default: return "PROFILE_" + p;
        }
    }

    static int profileByName(String s) {
        for (int p : PROFILES) if (profileName(p).equalsIgnoreCase(s)) return p;
        return Integer.parseInt(s);
    }

    private void begin() {
        out.line("# uid=" + Process.myUid() + " sdk=" + Build.VERSION.SDK_INT + " release=" + Build.VERSION.RELEASE
                + " device=" + Build.MANUFACTURER + " " + Build.MODEL + " pkg=" + ctx.getOpPackageName());
        if (adapter == null) {
            out.line("no Bluetooth adapter");
            done.run();
            return;
        }
        BluetoothProfile.ServiceListener listener = new BluetoothProfile.ServiceListener() {
            @Override
            public void onServiceConnected(int profile, BluetoothProfile proxy) {
                proxies.put(profile, proxy);
                if (--pending == 0) run();
            }

            @Override
            public void onServiceDisconnected(int profile) {}
        };
        for (int p : PROFILES) {
            try {
                if (adapter.getProfileProxy(ctx, listener, p)) pending++;
                else out.line("proxy " + profileName(p) + ": not available");
            } catch (Throwable e) {
                out.line("proxy " + profileName(p) + ": " + err(e));
            }
        }
        if (pending == 0) run();
        else handler.postDelayed(this::run, 4000);
    }

    private void run() {
        if (started) return;
        started = true;
        String cmd = args.length > 0 ? args[0] : "info";
        try {
            switch (cmd) {
                case "info": info(); break;
                case "perms": perms(); break;
                case "state": state(device(args[1])); break;
                case "connect": connect(true); break;
                case "disconnect": connect(false); break;
                case "policy": policy(); break;
                case "adv": advertise(Integer.parseInt(args.length > 1 ? args[1] : "10")); return;
                case "scan": scan(Integer.parseInt(args.length > 1 ? args[1] : "10")); return;
                default: out.line("unknown command " + cmd);
            }
        } catch (Throwable e) {
            out.line("failed: " + err(e));
        }
        finish();
    }

    private void finish() {
        for (Map.Entry<Integer, BluetoothProfile> e : proxies.entrySet()) {
            try {
                adapter.closeProfileProxy(e.getKey(), e.getValue());
            } catch (Throwable ignored) {
            }
        }
        done.run();
    }

    private BluetoothDevice device(String mac) {
        return adapter.getRemoteDevice(mac.toUpperCase());
    }

    // --- commands

    private void info() {
        out.line("adapter: " + call(adapter, "getName") + " state=" + call(adapter, "getState"));
        Set<BluetoothDevice> bonded;
        try {
            bonded = adapter.getBondedDevices();
        } catch (Throwable e) {
            out.line("bonded devices: " + err(e));
            return;
        }
        List<String> lines = new ArrayList<>();
        for (BluetoothDevice d : bonded) lines.add(describe(d));
        Collections.sort(lines);
        for (String l : lines) out.line(l);
    }

    private String describe(BluetoothDevice d) {
        StringBuilder b = new StringBuilder();
        b.append("device ").append(d.getAddress()).append(" \"").append(call(d, "getName")).append("\"");
        b.append(" type=").append(call(d, "getType"));
        try {
            b.append(" class=0x").append(Integer.toHexString(d.getBluetoothClass().getMajorDeviceClass()));
        } catch (Throwable e) {
            b.append(" class=?");
        }
        b.append(" isConnected=").append(call(d, "isConnected"));
        for (int p : proxies.keySet()) {
            BluetoothProfile proxy = proxies.get(p);
            b.append(" ").append(profileName(p)).append("[state=").append(call(proxy, "getConnectionState", d))
                    .append(" policy=").append(call(proxy, "getConnectionPolicy", d)).append("]");
        }
        return b.toString();
    }

    private void state(BluetoothDevice d) {
        out.line(describe(d));
    }

    /** Which calls this process may make, tried on an address no device has, so nothing changes. */
    private void perms() {
        BluetoothDevice fake = device(FAKE);
        out.line("perm getBondedDevices: " + call(adapter, "getBondedDevices"));
        out.line("perm device.isConnected: " + call(fake, "isConnected"));
        out.line("perm device.connect: " + call(fake, "connect"));
        out.line("perm device.disconnect: " + call(fake, "disconnect"));
        for (int p : proxies.keySet()) {
            BluetoothProfile proxy = proxies.get(p);
            String n = profileName(p);
            out.line("perm " + n + ".getConnectedDevices: " + call(proxy, "getConnectedDevices"));
            out.line("perm " + n + ".connect: " + call(proxy, "connect", fake));
            out.line("perm " + n + ".disconnect: " + call(proxy, "disconnect", fake));
            out.line("perm " + n + ".getConnectionPolicy: " + call(proxy, "getConnectionPolicy", fake));
            out.line("perm " + n + ".setConnectionPolicy: " + call(proxy, "setConnectionPolicy", fake, POLICY_ALLOWED));
        }
        BluetoothLeAdvertiser adv = adapter.getBluetoothLeAdvertiser();
        out.line("perm LE advertiser: " + (adv == null ? "none" : "present")
                + " extended=" + call(adapter, "isLeExtendedAdvertisingSupported")
                + " maxData=" + call(adapter, "getLeMaximumAdvertisingDataLength"));
    }

    /** connect|disconnect MAC [PROFILE|device] */
    private void connect(boolean on) {
        BluetoothDevice d = device(args[1]);
        String which = args.length > 2 ? args[2] : "device";
        String m = on ? "connect" : "disconnect";
        if (which.equals("device")) {
            out.line("device." + m + ": " + call(d, m));
        } else {
            int p = profileByName(which);
            out.line(profileName(p) + "." + m + ": " + call(proxies.get(p), m, d));
        }
    }

    /** policy MAC PROFILE allowed|forbidden */
    private void policy() {
        BluetoothDevice d = device(args[1]);
        int p = profileByName(args[2]);
        int v = args[3].equals("forbidden") ? POLICY_FORBIDDEN : POLICY_ALLOWED;
        out.line(profileName(p) + ".setConnectionPolicy " + args[3] + ": " + call(proxies.get(p), "setConnectionPolicy", d, v));
    }

    private void advertise(int seconds) {
        BluetoothLeAdvertiser adv = adapter.getBluetoothLeAdvertiser();
        if (adv == null) {
            out.line("adv: no advertiser");
            finish();
            return;
        }
        byte[] payload = new byte[MAGIC.length + 4];
        System.arraycopy(MAGIC, 0, payload, 0, MAGIC.length);
        int n = (int) (System.currentTimeMillis() / 1000);
        for (int i = 0; i < 4; i++) payload[MAGIC.length + i] = (byte) (n >>> (24 - 8 * i));
        AdvertisingSetParameters params = new AdvertisingSetParameters.Builder()
                .setLegacyMode(true).setConnectable(false).setScannable(false)
                .setInterval(AdvertisingSetParameters.INTERVAL_LOW)
                .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_HIGH).build();
        AdvertiseData data = new AdvertiseData.Builder().addManufacturerData(TEST_COMPANY, payload).build();
        AdvertisingSetCallback cb = new AdvertisingSetCallback() {
            @Override
            public void onAdvertisingSetStarted(AdvertisingSet set, int txPower, int status) {
                out.line("adv started: status=" + status + " txPower=" + txPower + " payload=" + hex(payload));
            }
        };
        try {
            adv.startAdvertisingSet(params, data, null, null, null, cb);
        } catch (Throwable e) {
            out.line("adv: " + err(e));
            finish();
            return;
        }
        handler.postDelayed(() -> {
            try {
                adv.stopAdvertisingSet(cb);
            } catch (Throwable ignored) {
            }
            out.line("adv stopped after " + seconds + "s");
            finish();
        }, seconds * 1000L);
    }

    private void scan(int seconds) {
        BluetoothLeScanner scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) {
            out.line("scan: no scanner");
            finish();
            return;
        }
        ScanFilter filter = new ScanFilter.Builder().setManufacturerData(TEST_COMPANY, MAGIC, new byte[] {-1, -1, -1, -1}).build();
        ScanSettings settings = new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .setLegacy(false).build();
        long t0 = System.currentTimeMillis();
        ScanCallback cb = new ScanCallback() {
            @Override
            public void onScanResult(int type, ScanResult r) {
                byte[] m = r.getScanRecord() == null ? null : r.getScanRecord().getManufacturerSpecificData(TEST_COMPANY);
                out.line("scan +" + (System.currentTimeMillis() - t0) + "ms from " + r.getDevice().getAddress()
                        + " rssi=" + r.getRssi() + " data=" + hex(m));
            }

            @Override
            public void onScanFailed(int code) {
                out.line("scan failed: " + code);
            }
        };
        try {
            scanner.startScan(Collections.singletonList(filter), settings, cb);
            out.line("scan started for " + seconds + "s");
        } catch (Throwable e) {
            out.line("scan: " + err(e));
            finish();
            return;
        }
        handler.postDelayed(() -> {
            try {
                scanner.stopScan(cb);
            } catch (Throwable ignored) {
            }
            out.line("scan stopped");
            finish();
        }, seconds * 1000L);
    }

    // --- reflection

    /** Calls a public or hidden method by name; the result, or why it failed. */
    static String call(Object target, String name, Object... a) {
        if (target == null) return "NO-PROXY";
        Method m = find(target.getClass(), name, a);
        if (m == null) return "NO-METHOD";
        try {
            m.setAccessible(true);
            Object r = m.invoke(target, a);
            return "OK " + (r instanceof List ? "list(" + ((List<?>) r).size() + ")"
                    : r instanceof Set ? "set(" + ((Set<?>) r).size() + ")" : String.valueOf(r));
        } catch (InvocationTargetException e) {
            return "ERR " + err(e.getCause());
        } catch (Throwable e) {
            return "ERR " + err(e);
        }
    }

    private static Method find(Class<?> c, String name, Object[] a) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            Method[] ms;
            try {
                ms = k.getDeclaredMethods();
            } catch (Throwable e) {
                continue;
            }
            for (Method m : ms) {
                if (!m.getName().equals(name) || m.getParameterTypes().length != a.length) continue;
                Class<?>[] t = m.getParameterTypes();
                boolean ok = true;
                for (int i = 0; i < t.length && ok; i++) {
                    ok = t[i] == int.class ? a[i] instanceof Integer : t[i].isInstance(a[i]);
                }
                if (ok) return m;
            }
        }
        return null;
    }

    static String err(Throwable e) {
        String msg = e.getMessage();
        if (msg != null && msg.indexOf('\n') >= 0) msg = msg.substring(0, msg.indexOf('\n'));
        return e.getClass().getSimpleName() + (msg == null ? "" : ": " + msg);
    }

    static String hex(byte[] b) {
        if (b == null) return "null";
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x));
        return s.toString();
    }
}
