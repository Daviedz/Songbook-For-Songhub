package android.content;
public class Intent { public String a=""; public String x=""; public Intent(String a){this.a=a;} public Intent(Context c, Class<?> k){this.a=k.getSimpleName();}
  public Intent putExtra(String k,int v){x+=k+"="+v;return this;} public Intent putExtra(String k,String v){x+=v;return this;}
  public java.util.Map<String,Object> extras=new java.util.HashMap<>(); public Intent put(String k,Object v){extras.put(k,v);return this;}
  public int getIntExtra(String k,int d){Object v=extras.get(k);return v instanceof Integer?(Integer)v:d;} public android.os.Parcelable getParcelableExtra(String k){return (android.os.Parcelable)extras.get(k);}
  public String getStringExtra(String k){return x;} public Intent setFlags(int f){return this;} }
