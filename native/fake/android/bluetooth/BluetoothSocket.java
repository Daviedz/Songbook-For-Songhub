package android.bluetooth;
import java.io.*;
public class BluetoothSocket {
  final BluetoothDevice d; volatile boolean closed;
  BluetoothSocket(BluetoothDevice d){this.d=d;}
  public void connect() throws IOException { if(d.failsLeft>0){d.failsLeft--;System.out.println("connect FAILS (bond "+d.bondState+")");throw new IOException("read failed, socket might closed or timeout");} System.out.println("connect OK (bond "+d.bondState+")"); }
  public InputStream getInputStream(){ byte[] j="{\"type\":\"welcome\"}".getBytes(); ByteArrayOutputStream b=new ByteArrayOutputStream(); b.write(0); b.write(0);b.write(0);b.write(0);b.write(j.length); b.write(j,0,j.length);
    final byte[] f=b.toByteArray(); return new InputStream(){int p=0; public int read() throws IOException { if(p<f.length)return f[p++]&255; while(!closed){try{Thread.sleep(50);}catch(InterruptedException e){} } throw new IOException("closed"); } }; }
  public OutputStream getOutputStream(){return new OutputStream(){public void write(int x){}};}
  public void close(){closed=true;} }
