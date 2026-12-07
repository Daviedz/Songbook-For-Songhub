package com.songbook.app;

import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * SongHub 5.x "Bluetooth remote": the phone connects to SongHub's Bluetooth server (an RFCOMM serial link) and speaks
 * the same messages as the Wi-Fi remote, so the queue, now playing and every control work over Bluetooth too.
 * Frames in both directions: [type:1][length:4, big endian][payload]; type 0 = text (JSON), type 1 = binary opcodes.
 * It looks like a WebSocket to the page, so the page reuses window.__kws: open(id), msg(id, text), close(id, reason).
 * JS calls: AndroidBr.available(), ready(), pairNew(), connect(id, address), sendText(id, s), sendBytes(id, "1,2,3"), close(id)
 * v3.8: when a device finishes pairing the page is told at once (window.__brBonded) so it can connect before Android
 * drops the idle new pairing; connect() waits for a pairing in progress and tries 3 times.
 */
public class BtRemote {
    private static final UUID SVC = UUID.fromString("5f0d7b6a-3c1e-4a8f-9b52-0c6e8d4a1f37");
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final String P_CONNECT = "android.permission.BLUETOOTH_CONNECT";

    private final Activity act;
    private final WebView web;
    private volatile Conn cur;

    private static class Conn {
        final int id;
        volatile BluetoothSocket sock;
        volatile OutputStream out;
        volatile boolean open, closed;
        final ExecutorService writer = Executors.newSingleThreadExecutor();
        Conn(int id) { this.id = id; }
    }

    private boolean asked;

    public BtRemote(Activity activity, WebView web) {
        this.act = activity; this.web = web;
        try {                                           // pairing finished -> tell the page
            BroadcastReceiver r = new BroadcastReceiver() {
                public void onReceive(Context ctx, Intent i) {
                    try {
                        if (i.getIntExtra("android.bluetooth.device.extra.BOND_STATE", 0) != 12) return;   // BOND_BONDED
                        BluetoothDevice d = (BluetoothDevice) (Object) i.getParcelableExtra("android.bluetooth.device.extra.DEVICE");
                        if (d == null) return;
                        String nm = ""; try { nm = String.valueOf(d.getName()); } catch (Throwable ignored) { }
                        js("window.__brBonded&&window.__brBonded(" + JSONObject.quote(d.getAddress()) + "," + JSONObject.quote(nm) + ")");
                    } catch (Throwable ignored) { }
                }
            };
            IntentFilter f = new IntentFilter("android.bluetooth.device.action.BOND_STATE_CHANGED");
            if (Build.VERSION.SDK_INT >= 33) act.getApplicationContext().registerReceiver(r, f, 4);   // RECEIVER_NOT_EXPORTED
            else act.getApplicationContext().registerReceiver(r, f);
        } catch (Throwable ignored) { }
    }

    /** true when the paired devices can be listed (Android 12+: "Nearby devices" allowed); asks once if not. */
    @JavascriptInterface
    public boolean ready() {
        try {
            if (Build.VERSION.SDK_INT < 31 || act.checkSelfPermission(P_CONNECT) == 0) return true;
            if (!asked) { asked = true; act.requestPermissions(new String[]{P_CONNECT}, 22); }
        } catch (Throwable ignored) { }
        return false;
    }

    /** Opens Android's Bluetooth settings to pair the SongHub device. */
    @JavascriptInterface
    public void pairNew() {
        act.runOnUiThread(new Runnable() { public void run() {
            try { act.startActivity(new Intent("android.settings.BLUETOOTH_SETTINGS")); } catch (Throwable ignored) { }
        } });
    }

    private void js(final String code) {
        try { web.post(new Runnable() { public void run() { web.evaluateJavascript(code, null); } }); } catch (Throwable ignored) { }
    }

    @JavascriptInterface
    public boolean available() {
        try { return BluetoothAdapter.getDefaultAdapter() != null; } catch (Throwable t) { return false; }
    }

    @JavascriptInterface
    public void connect(final int id, final String addr) {
        closeCur();
        final Conn c = new Conn(id);
        cur = c;
        new Thread(new Runnable() {
            public void run() {
                String err = null;
                try {
                    if (Build.VERSION.SDK_INT >= 31 && act.checkSelfPermission(P_CONNECT) != 0) {
                        try { act.requestPermissions(new String[]{P_CONNECT}, 22); } catch (Throwable ignored) { }
                        for (int i = 0; i < 120 && act.checkSelfPermission(P_CONNECT) != 0 && !c.closed; i++) Thread.sleep(500);
                        if (act.checkSelfPermission(P_CONNECT) != 0) throw new Exception("Allow \"Nearby devices\" for Songbook, then try again.");
                    }
                    BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
                    if (a == null || !a.isEnabled()) throw new Exception("Turn on Bluetooth first.");
                    BluetoothDevice d = a.getRemoteDevice(addr);
                    // still pairing (BOND_BONDING = 11)? wait for it, connecting in the middle fails
                    for (int i = 0; i < 60 && !c.closed && d.getBondState() == 11; i++) Thread.sleep(500);
                    BluetoothSocket s = null;
                    Exception last = null;
                    for (int tries = 0; tries < 3 && !c.closed; tries++) {      // right after pairing the first try can fail
                        try { a.cancelDiscovery(); } catch (Throwable ignored) { }
                        s = d.createRfcommSocketToServiceRecord(SVC);
                        c.sock = s;
                        try { s.connect(); last = null; break; }
                        catch (Exception e) { last = e; try { s.close(); } catch (Throwable ignored) { } s = null; Thread.sleep(1500); }
                    }
                    if (c.closed) { try { if (s != null) s.close(); } catch (Throwable ignored) { } return; }
                    if (s == null) throw last != null ? last : new Exception("Could not connect");
                    c.out = s.getOutputStream();
                    c.open = true;
                    js("window.__kws&&window.__kws.open(" + id + ")");
                    DataInputStream in = new DataInputStream(s.getInputStream());
                    while (!c.closed) {
                        int type = in.readUnsignedByte();
                        int len = in.readInt();
                        if (len < 0 || len > 33554432) throw new Exception("Bad frame length " + len);
                        byte[] buf = new byte[len];
                        in.readFully(buf);
                        if (type == 0) js("window.__kws&&window.__kws.msg(" + id + "," + JSONObject.quote(new String(buf, UTF8)) + ")");
                    }
                } catch (Throwable e) {
                    String m = e.getMessage();
                    if (m == null || m.length() == 0) m = e.getClass().getSimpleName();
                    err = m + " (is SongHub's Bluetooth remote turned on, and is the device paired?)";
                }
                if (!c.closed) {
                    c.closed = true;
                    closeQuiet(c);
                    js("window.__kws&&window.__kws.close(" + id + "," + JSONObject.quote(err == null ? "" : err) + ")");
                }
            }
        }).start();
    }

    private boolean send(final int id, final int type, final byte[] payload) {
        final Conn c = cur;
        if (c == null || c.id != id || !c.open || c.closed) return false;
        c.writer.execute(new Runnable() {
            public void run() {
                try {
                    OutputStream o = c.out;
                    byte[] f = new byte[payload.length + 5];
                    f[0] = (byte) type;
                    f[1] = (byte) (payload.length >>> 24);
                    f[2] = (byte) (payload.length >>> 16);
                    f[3] = (byte) (payload.length >>> 8);
                    f[4] = (byte) payload.length;
                    System.arraycopy(payload, 0, f, 5, payload.length);
                    o.write(f);
                    o.flush();
                } catch (Throwable e) {
                    closeQuiet(c);                     // the reader thread notices and reports the close to the page
                }
            }
        });
        return true;
    }

    @JavascriptInterface
    public boolean sendText(int id, String s) { return send(id, 0, s.getBytes(UTF8)); }

    @JavascriptInterface
    public boolean sendBytes(int id, String csv) {
        try {
            String[] p = csv.length() == 0 ? new String[0] : csv.split(",");
            byte[] b = new byte[p.length];
            for (int i = 0; i < p.length; i++) b[i] = (byte) Integer.parseInt(p[i].trim());
            return send(id, 1, b);
        } catch (Throwable t) { return false; }
    }

    @JavascriptInterface
    public void close(int id) {
        Conn c = cur;
        if (c != null && c.id == id) closeCur();
    }

    private void closeCur() {
        Conn c = cur;
        cur = null;
        if (c != null) { c.closed = true; closeQuiet(c); }
    }

    private static void closeQuiet(Conn c) {
        try { if (c.sock != null) c.sock.close(); } catch (Throwable ignored) { }
        try { c.writer.shutdownNow(); } catch (Throwable ignored) { }
    }
}
