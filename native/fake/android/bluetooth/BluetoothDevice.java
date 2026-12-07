package android.bluetooth;
public class BluetoothDevice implements android.os.Parcelable { String n,a; int m; public BluetoothDevice(String n,String a,int m){this.n=n;this.a=a;this.m=m;} public String getName(){return n;} public String getAddress(){return a;} public BluetoothClass getBluetoothClass(){return new BluetoothClass(m);}
  // BtRemote test: bondState (11 = pairing, 12 = paired), failsLeft = connect() failures before it works
  public volatile int bondState=12; public volatile int failsLeft=0;
  public int getBondState(){return bondState;}
  public BluetoothSocket createRfcommSocketToServiceRecord(java.util.UUID u){System.out.println("createRfcommSocket "+a+" "+u);return new BluetoothSocket(this);} }
