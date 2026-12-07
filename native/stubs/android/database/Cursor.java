package android.database;
public interface Cursor { boolean moveToFirst(); int getColumnIndex(String c); String getString(int i); void close(); }
