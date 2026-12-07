import com.songbook.app.BtRemote;
import android.bluetooth.*;
// BtRemote (SongHub 5 remote): pairing-finished event, wait while pairing, retries after a failed first connect
public class R { public static void main(String[] a) throws Exception {
  android.app.Activity act=new android.app.Activity();
  BtRemote r=new BtRemote(act, new android.webkit.WebView());
  System.out.println("ready="+r.ready());
  BluetoothDevice d=BluetoothAdapter.getDefaultAdapter().getRemoteDevice("AA:BB:CC:00:00:28");
  System.out.println("== pairing finished event:");
  android.content.Context.lastReceiver.onReceive(act, new android.content.Intent("android.bluetooth.device.action.BOND_STATE_CHANGED")
      .put("android.bluetooth.device.extra.BOND_STATE",12).put("android.bluetooth.device.extra.DEVICE",d));
  System.out.println("== bonding event (11) is ignored:");
  android.content.Context.lastReceiver.onReceive(act, new android.content.Intent("x").put("android.bluetooth.device.extra.BOND_STATE",11).put("android.bluetooth.device.extra.DEVICE",d));
  System.out.println("== connect while still pairing, first 2 tries fail:");
  d.bondState=11; d.failsLeft=2;
  long t=System.currentTimeMillis();
  r.connect(1,"AA:BB:CC:00:00:28");
  Thread.sleep(1200); d.bondState=12; System.out.println("(pairing done after ~1.2 s)");
  Thread.sleep(4500);
  System.out.println("send after connect: "+r.sendText(1,"{\"action\":\"get_soundboard\"}")+"  (~"+(System.currentTimeMillis()-t)/1000+" s)");
  System.out.println("== 3 failures -> gives up with an error:");
  d.failsLeft=3; r.connect(2,"AA:BB:CC:00:00:28"); Thread.sleep(5500);
  r.close(2); System.exit(0);
}}
