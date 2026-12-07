package com.songbook.app;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Song list from a file (v3.9): the user picks an Excel (.xls / .xlsx) or CSV file, this reads its first sheet into
 * rows of text, and the page turns them into the song list. The list the page builds is saved in the app's files
 * (songlist.json) and used instead of the built-in one at every start.
 * JS (AndroidSongs): get(), pick(), takeRows(), save(json), reset()
 * The page is told when a picked file has been read: window.__songFile(name, rowCount, error).
 * MainActivity.onActivityResult forwards to onResult().
 */
public class SongFile {
    static final int REQ = 31;
    static final int MAX_ROWS = 200000;
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static volatile SongFile inst;

    private final Activity act;
    private final WebView web;
    private volatile String rowsJson = "";

    public SongFile(Activity a, WebView w) { act = a; web = w; inst = this; }

    private File listFile() { return new File(act.getFilesDir(), "songlist.json"); }

    private void js(final String code) {
        try { web.post(new Runnable() { public void run() { web.evaluateJavascript(code, null); } }); } catch (Throwable ignored) { }
    }

    /** The saved song list (the page's own JSON), or "" for the built-in one. */
    @JavascriptInterface
    public String get() {
        try {
            File f = listFile();
            if (!f.exists()) return "";
            return new String(readAll(new java.io.FileInputStream(f)), UTF8);
        } catch (Throwable t) { return ""; }
    }

    @JavascriptInterface
    public boolean save(String json) {
        try {
            File f = listFile(), tmp = new File(f.getPath() + ".tmp");
            FileOutputStream o = new FileOutputStream(tmp);
            o.write(json.getBytes(UTF8));
            o.close();
            return tmp.renameTo(f) || (f.delete() && tmp.renameTo(f));
        } catch (Throwable t) { return false; }
    }

    @JavascriptInterface
    public boolean reset() { File f = listFile(); return !f.exists() || f.delete(); }

    /** Rows of the last file read, as a JSON array of arrays; cleared after reading. */
    @JavascriptInterface
    public String takeRows() { String r = rowsJson; rowsJson = ""; return r; }

    @JavascriptInterface
    public void pick() {
        act.runOnUiThread(new Runnable() { public void run() {
            try {
                Intent i = new Intent("android.intent.action.OPEN_DOCUMENT");
                i.addCategory("android.intent.category.OPENABLE");
                i.setType("*/*");
                i.putExtra("android.intent.extra.MIME_TYPES", new String[]{
                        "application/vnd.ms-excel", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                        "text/csv", "text/comma-separated-values", "text/plain", "text/tab-separated-values", "application/octet-stream"});
                act.startActivityForResult(i, REQ);
            } catch (Throwable t) {
                js("window.__songFile&&window.__songFile('',0," + JSONObject.quote("Could not open the file picker: " + t) + ")");
            }
        } });
    }

    /** From MainActivity.onActivityResult. */
    public static void onResult(Activity a, int req, int res, Intent data) {
        final SongFile s = inst;
        if (req != REQ || s == null) return;
        if (res != -1 || data == null || data.getData() == null) {               // RESULT_OK = -1
            s.js("window.__songFile&&window.__songFile('',0,'')");             // cancelled
            return;
        }
        final Uri uri = data.getData();
        new Thread(new Runnable() { public void run() { s.readUri(uri); } }, "songbook-songfile").start();
    }

    private void readUri(Uri uri) {
        String name = "", err = null;
        int n = 0;
        try {
            name = displayName(uri);
            InputStream in = act.getContentResolver().openInputStream(uri);
            byte[] b = readAll(in);
            List<String[]> rows = parse(b, name);
            n = rows.size();
            rowsJson = toJson(rows);
        } catch (Throwable t) {
            err = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
        }
        js("window.__songFile&&window.__songFile(" + JSONObject.quote(name) + "," + n + "," + (err == null ? "''" : JSONObject.quote(err)) + ")");
    }

    private String displayName(Uri uri) {
        Cursor c = null;
        try {
            c = act.getContentResolver().query(uri, new String[]{"_display_name"}, null, null, null);
            if (c != null && c.moveToFirst()) { String s = c.getString(0); if (s != null) return s; }
        } catch (Throwable ignored) {
        } finally { try { if (c != null) c.close(); } catch (Throwable ignored) { } }
        try { String s = uri.getLastPathSegment(); return s == null ? "" : s; } catch (Throwable t) { return ""; }
    }

    // ========================================================================================== parsing (no Android)
    static byte[] readAll(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int r;
        try { while ((r = in.read(buf)) > 0) { o.write(buf, 0, r); if (o.size() > 64 << 20) throw new java.io.IOException("The file is too big (over 64 MB)."); } }
        finally { in.close(); }
        return o.toByteArray();
    }

    /** First sheet of an .xls / .xlsx file, or a CSV / text file, as rows of trimmed cells. */
    public static List<String[]> parse(byte[] b, String name) throws Exception {
        if (b.length >= 8 && (b[0] & 255) == 0xD0 && (b[1] & 255) == 0xCF && (b[2] & 255) == 0x11 && (b[3] & 255) == 0xE0) return Xls.read(b);
        if (b.length >= 4 && b[0] == 'P' && b[1] == 'K' && b[2] == 3 && b[3] == 4) return readXlsx(b);
        return readCsv(b);
    }

    static String toJson(List<String[]> rows) {
        StringBuilder sb = new StringBuilder(rows.size() * 48).append('[');
        for (int i = 0; i < rows.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append('[');
            String[] r = rows.get(i);
            for (int k = 0; k < r.length; k++) { if (k > 0) sb.append(','); sb.append(JSONObject.quote(r[k] == null ? "" : r[k])); }
            sb.append(']');
        }
        return sb.append(']').toString();
    }

    static List<String[]> fromGrid(TreeMap<Integer, TreeMap<Integer, String>> grid) {
        List<String[]> out = new ArrayList<String[]>();
        for (TreeMap<Integer, String> row : grid.values()) {
            if (row.isEmpty()) continue;
            String[] r = new String[row.lastKey() + 1];
            boolean any = false;
            for (int i = 0; i < r.length; i++) { String v = row.get(i); r[i] = v == null ? "" : v.trim(); if (r[i].length() > 0) any = true; }
            if (any) out.add(r);
            if (out.size() >= MAX_ROWS) break;
        }
        return out;
    }

    static String numText(double d) {
        if (d == Math.rint(d) && Math.abs(d) < 1e15) return Long.toString((long) d);
        return Double.toString(d);
    }

    // ---------------------------------------------------------------- CSV
    static List<String[]> readCsv(byte[] b) throws Exception {
        int off = b.length >= 3 && (b[0] & 255) == 0xEF && (b[1] & 255) == 0xBB && (b[2] & 255) == 0xBF ? 3 : 0;
        String t;
        if (b.length >= 2 && (b[0] & 255) == 0xFF && (b[1] & 255) == 0xFE) t = new String(b, 2, b.length - 2, "UTF-16LE");
        else if (b.length >= 2 && (b[0] & 255) == 0xFE && (b[1] & 255) == 0xFF) t = new String(b, 2, b.length - 2, "UTF-16BE");
        else {
            try {
                CharBuffer cb = UTF8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(b, off, b.length - off));
                t = cb.toString();
            } catch (CharacterCodingException e) { t = new String(b, off, b.length - off, "windows-1252"); }   // Excel's "CSV" on Windows
        }
        int nl = t.indexOf('\n');
        String first = nl < 0 ? t : t.substring(0, nl);
        char sep = ',';
        int best = -1;
        for (char c : new char[]{',', ';', '\t', '|'}) {
            int k = 0;
            boolean q = false;
            for (int i = 0; i < first.length(); i++) { char x = first.charAt(i); if (x == '"') q = !q; else if (x == c && !q) k++; }
            if (k > best) { best = k; sep = c; }
        }
        List<String[]> out = new ArrayList<String[]>();
        List<String> row = new ArrayList<String>();
        StringBuilder cell = new StringBuilder();
        boolean q = false;
        for (int i = 0; i <= t.length(); i++) {
            char c = i < t.length() ? t.charAt(i) : '\n';
            if (q) {
                if (c == '"') { if (i + 1 < t.length() && t.charAt(i + 1) == '"') { cell.append('"'); i++; } else q = false; }
                else cell.append(c);
            } else if (c == '"') q = true;
            else if (c == sep) { row.add(cell.toString().trim()); cell.setLength(0); }
            else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < t.length() && t.charAt(i + 1) == '\n') i++;
                row.add(cell.toString().trim()); cell.setLength(0);
                boolean any = false;
                for (String s : row) if (s.length() > 0) { any = true; break; }
                if (any) out.add(row.toArray(new String[0]));
                row = new ArrayList<String>();
                if (out.size() >= MAX_ROWS) break;
            } else cell.append(c);
        }
        return out;
    }

    // ---------------------------------------------------------------- XLSX
    private static final Pattern SI = Pattern.compile("<si>(.*?)</si>", Pattern.DOTALL);
    private static final Pattern T = Pattern.compile("<t(?:\\s[^>]*)?>(.*?)</t>", Pattern.DOTALL);
    private static final Pattern RPH = Pattern.compile("<rPh\\b.*?</rPh>", Pattern.DOTALL);
    private static final Pattern ROW = Pattern.compile("<row\\b[^>]*?(?:/>|>(.*?)</row>)", Pattern.DOTALL);
    private static final Pattern CELL = Pattern.compile("<c\\b([^>]*?)(?:/>|>(.*?)</c>)", Pattern.DOTALL);
    private static final Pattern ATTR_R = Pattern.compile("\\br=\"([A-Z]+)\\d*\"");
    private static final Pattern ATTR_T = Pattern.compile("\\bt=\"(\\w+)\"");
    private static final Pattern V = Pattern.compile("<v>(.*?)</v>", Pattern.DOTALL);
    private static final Pattern ENT = Pattern.compile("&(#x[0-9a-fA-F]+|#\\d+|amp|lt|gt|quot|apos);");

    static String unxml(String s) {
        if (s.indexOf('&') < 0) return s;
        Matcher m = ENT.matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String e = m.group(1), r;
            if (e.startsWith("#x")) r = new String(Character.toChars(Integer.parseInt(e.substring(2), 16)));
            else if (e.startsWith("#")) r = new String(Character.toChars(Integer.parseInt(e.substring(1))));
            else r = e.equals("amp") ? "&" : e.equals("lt") ? "<" : e.equals("gt") ? ">" : e.equals("quot") ? "\"" : "'";
            m.appendReplacement(sb, Matcher.quoteReplacement(r));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    static String texts(String xml) {
        Matcher t = T.matcher(RPH.matcher(xml).replaceAll(""));
        StringBuilder sb = new StringBuilder();
        while (t.find()) sb.append(unxml(t.group(1)));
        return sb.toString();
    }

    static List<String[]> readXlsx(byte[] b) throws Exception {
        ZipInputStream z = new ZipInputStream(new java.io.ByteArrayInputStream(b));
        String shared = null, sheet = null;
        int sheetNo = Integer.MAX_VALUE;
        ZipEntry e;
        while ((e = z.getNextEntry()) != null) {
            String n = e.getName();
            Matcher m = Pattern.compile("xl/worksheets/sheet(\\d+)\\.xml").matcher(n);
            if (n.equals("xl/sharedStrings.xml")) shared = new String(readNoClose(z), UTF8);
            else if (m.matches() && Integer.parseInt(m.group(1)) < sheetNo) { sheetNo = Integer.parseInt(m.group(1)); sheet = new String(readNoClose(z), UTF8); }
        }
        z.close();
        if (sheet == null) throw new Exception("No sheet found in this Excel file.");
        List<String> sst = new ArrayList<String>();
        if (shared != null) { Matcher m = SI.matcher(shared); while (m.find()) sst.add(texts(m.group(1))); }
        TreeMap<Integer, TreeMap<Integer, String>> grid = new TreeMap<Integer, TreeMap<Integer, String>>();
        Matcher rm = ROW.matcher(sheet);
        int rowNo = 0;
        while (rm.find()) {
            TreeMap<Integer, String> row = new TreeMap<Integer, String>();
            grid.put(rowNo++, row);
            if (rm.group(1) == null) continue;
            Matcher cm = CELL.matcher(rm.group(1));
            int col = -1;
            while (cm.find()) {
                String at = cm.group(1), body = cm.group(2);
                Matcher r = ATTR_R.matcher(at);
                if (r.find()) { col = 0; for (char ch : r.group(1).toCharArray()) col = col * 26 + (ch - 'A' + 1); col--; } else col++;
                if (body == null) continue;
                Matcher tt = ATTR_T.matcher(at);
                String type = tt.find() ? tt.group(1) : "n", val;
                if (type.equals("inlineStr")) val = texts(body);
                else {
                    Matcher v = V.matcher(body);
                    if (!v.find()) continue;
                    val = unxml(v.group(1));
                    if (type.equals("s")) { int k = Integer.parseInt(val.trim()); val = k >= 0 && k < sst.size() ? sst.get(k) : ""; }
                    else if (type.equals("n")) { try { val = numText(Double.parseDouble(val)); } catch (NumberFormatException ignored) { } }
                }
                row.put(col, val);
            }
            if (grid.size() > MAX_ROWS) break;
        }
        return fromGrid(grid);
    }

    private static byte[] readNoClose(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int r;
        while ((r = in.read(buf)) > 0) o.write(buf, 0, r);
        return o.toByteArray();
    }

    // ---------------------------------------------------------------- XLS (Excel 97-2003: BIFF8 inside an OLE2 file)
    static class Xls {
        static int u16(byte[] b, int p) { return (b[p] & 255) | (b[p + 1] & 255) << 8; }
        static int i32(byte[] b, int p) { return (b[p] & 255) | (b[p + 1] & 255) << 8 | (b[p + 2] & 255) << 16 | (b[p + 3] & 255) << 24; }

        static List<String[]> read(byte[] f) throws Exception { return cells(workbook(f)); }

        /** The "Workbook" stream of the OLE2 compound file. */
        static byte[] workbook(byte[] f) throws Exception {
            int ss = 1 << u16(f, 0x1E), mss = 1 << u16(f, 0x20);
            int nFat = i32(f, 0x2C), dirStart = i32(f, 0x30), cutoff = i32(f, 0x38), miniFatStart = i32(f, 0x3C), difStart = i32(f, 0x44);
            List<Integer> fatSecs = new ArrayList<Integer>();
            for (int i = 0; i < 109 && fatSecs.size() < nFat; i++) fatSecs.add(i32(f, 0x4C + 4 * i));
            int dif = difStart, guard = 0;
            while (fatSecs.size() < nFat && dif >= 0 && guard++ < 10000) {              // more FAT sectors listed in DIFAT sectors
                int base = (dif + 1) * ss;
                for (int i = 0; i < ss / 4 - 1 && fatSecs.size() < nFat; i++) fatSecs.add(i32(f, base + 4 * i));
                dif = i32(f, base + ss - 4);
            }
            int[] fat = new int[fatSecs.size() * (ss / 4)];
            for (int k = 0; k < fatSecs.size(); k++) { int base = (fatSecs.get(k) + 1) * ss; for (int i = 0; i < ss / 4; i++) if (base + 4 * i + 4 <= f.length) fat[k * (ss / 4) + i] = i32(f, base + 4 * i); }
            byte[] dir = chain(f, fat, dirStart, ss, -1);
            int rootStart = -1; long rootSize = 0; int wbStart = -1; long wbSize = -1;
            for (int p = 0; p + 128 <= dir.length; p += 128) {
                int nl = u16(dir, p + 0x40), type = dir[p + 0x42];
                if (nl < 2 || nl > 64) continue;
                String name = new String(dir, p, nl - 2, "UTF-16LE");
                if (type == 5) { rootStart = i32(dir, p + 0x74); rootSize = i32(dir, p + 0x78) & 0xFFFFFFFFL; }
                else if (type == 2 && (name.equals("Workbook") || name.equals("Book")) && wbStart < 0) { wbStart = i32(dir, p + 0x74); wbSize = i32(dir, p + 0x78) & 0xFFFFFFFFL; }
            }
            if (wbStart < 0) throw new Exception("This .xls file has no worksheet data.");
            if (wbSize >= cutoff) return chain(f, fat, wbStart, ss, wbSize);
            byte[] mini = chain(f, fat, rootStart, ss, rootSize);                       // small stream: lives in the mini stream
            byte[] mfb = chain(f, fat, miniFatStart, ss, -1);
            int[] mfat = new int[mfb.length / 4];
            for (int i = 0; i < mfat.length; i++) mfat[i] = i32(mfb, 4 * i);
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            int s = wbStart; guard = 0;
            while (s >= 0 && s < mfat.length && o.size() < wbSize && guard++ < 1000000) { int off = s * mss; o.write(mini, off, Math.min(mss, mini.length - off)); s = mfat[s]; }
            byte[] r = o.toByteArray();
            return r.length > wbSize ? java.util.Arrays.copyOf(r, (int) wbSize) : r;
        }

        static byte[] chain(byte[] f, int[] fat, int start, int ss, long size) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            int s = start, guard = 0;
            while (s >= 0 && s < fat.length && guard++ < 10000000) {
                int off = (s + 1) * ss;
                if (off >= f.length) break;
                o.write(f, off, Math.min(ss, f.length - off));
                if (size >= 0 && o.size() >= size) break;
                s = fat[s];
            }
            byte[] r = o.toByteArray();
            return size >= 0 && r.length > size ? java.util.Arrays.copyOf(r, (int) size) : r;
        }

        /** Reads across CONTINUE records (SST strings may be split over them). */
        static class Seg {
            final List<byte[]> parts; int part, pos;
            Seg(List<byte[]> p) { parts = p; }
            boolean end() { while (part < parts.size() && pos >= parts.get(part).length) { part++; pos = 0; } return part >= parts.size(); }
            int u8() { end(); return parts.get(part)[pos++] & 255; }
            int u16() { return u8() | u8() << 8; }
            int i32() { return u16() | u16() << 16; }
            void skip(int n) { while (n-- > 0) u8(); }
            String chars(int n, boolean wide) {
                StringBuilder sb = new StringBuilder(n);
                while (sb.length() < n) {
                    if (pos >= parts.get(part).length) { part++; pos = 0; if (part >= parts.size()) break; wide = (u8() & 1) != 0; }   // new CONTINUE: fresh flags byte
                    sb.append(wide ? (char) u16() : (char) u8());
                }
                return sb.toString();
            }
            String str() {
                int n = u16(), fl = u8();
                int runs = (fl & 8) != 0 ? u16() : 0, ext = (fl & 4) != 0 ? i32() : 0;
                String s = chars(n, (fl & 1) != 0);
                skip(4 * runs + ext);
                return s;
            }
        }

        static String rk(int v) {
            double d = (v & 2) != 0 ? (double) (v >> 2) : Double.longBitsToDouble(((long) (v & 0xFFFFFFFC)) << 32);
            if ((v & 1) != 0) d /= 100;
            return numText(d);
        }

        static String shortStr(byte[] b, int p, boolean lenIs16) {          // LABEL / STRING record text (BIFF8)
            int n = lenIs16 ? u16(b, p) : (b[p] & 255);
            int q = p + (lenIs16 ? 2 : 1), fl = b[q++];
            StringBuilder sb = new StringBuilder(n);
            for (int i = 0; i < n && q < b.length; i++) { if ((fl & 1) != 0) { sb.append((char) u16(b, q)); q += 2; } else sb.append((char) (b[q++] & 255)); }
            return sb.toString();
        }

        static List<String[]> cells(byte[] w) throws Exception {
            List<String> sst = new ArrayList<String>();
            TreeMap<Integer, TreeMap<Integer, String>> grid = new TreeMap<Integer, TreeMap<Integer, String>>();
            int p = 0, depth = 0, sheets = 0;
            boolean inSheet = false;
            int[] pendFormula = null;
            while (p + 4 <= w.length) {
                int type = u16(w, p), len = u16(w, p + 2);
                int d = p + 4;
                if (d + len > w.length) break;
                p = d + len;
                if (type == 0x0809) {                                                   // BOF
                    depth++;
                    int kind = u16(w, d + 2);
                    if (kind == 0x10 && depth == 1) { sheets++; inSheet = sheets == 1; }
                    continue;
                }
                if (type == 0x000A) { depth--; if (inSheet && depth == 0) break; continue; }   // EOF
                if (type == 0x00FC && sheets == 0) {                                     // SST (+ CONTINUE records)
                    List<byte[]> parts = new ArrayList<byte[]>();
                    parts.add(java.util.Arrays.copyOfRange(w, d, d + len));
                    while (p + 4 <= w.length && u16(w, p) == 0x003C) { int l2 = u16(w, p + 2); parts.add(java.util.Arrays.copyOfRange(w, p + 4, p + 4 + l2)); p += 4 + l2; }
                    Seg s = new Seg(parts);
                    s.i32();
                    int unique = s.i32();
                    for (int i = 0; i < unique && !s.end(); i++) sst.add(s.str());
                    continue;
                }
                if (!inSheet || depth != 1) continue;
                int row = len >= 2 ? u16(w, d) : 0, col = len >= 4 ? u16(w, d + 2) : 0;
                String val = null;
                switch (type) {
                    case 0x00FD: { int k = i32(w, d + 6); val = k >= 0 && k < sst.size() ? sst.get(k) : ""; break; }   // LABELSST
                    case 0x0204: val = shortStr(w, d + 6, true); break;                                                // LABEL
                    case 0x0203: val = numText(Double.longBitsToDouble(java.nio.ByteBuffer.wrap(w, d + 6, 8).order(java.nio.ByteOrder.LITTLE_ENDIAN).getLong())); break;
                    case 0x027E: val = rk(i32(w, d + 6)); break;                                                       // RK
                    case 0x00BD: {                                                                                     // MULRK
                        int n = (len - 6) / 6;
                        for (int i = 0; i < n; i++) put(grid, row, col + i, rk(i32(w, d + 4 + 6 * i + 2)));
                        break;
                    }
                    case 0x0006: {                                                                                     // FORMULA: cached result
                        if (u16(w, d + 12) == 0xFFFF) { if (w[d + 6] == 0) pendFormula = new int[]{row, col}; }
                        else val = numText(Double.longBitsToDouble(java.nio.ByteBuffer.wrap(w, d + 6, 8).order(java.nio.ByteOrder.LITTLE_ENDIAN).getLong()));
                        break;
                    }
                    case 0x0207: if (pendFormula != null) { put(grid, pendFormula[0], pendFormula[1], shortStr(w, d, true)); pendFormula = null; } break;
                    default: break;
                }
                if (val != null) put(grid, row, col, val);
                if (grid.size() > MAX_ROWS) break;
            }
            return fromGrid(grid);
        }

        static void put(TreeMap<Integer, TreeMap<Integer, String>> g, int r, int c, String v) {
            TreeMap<Integer, String> row = g.get(r);
            if (row == null) { row = new TreeMap<Integer, String>(); g.put(r, row); }
            row.put(c, v);
        }
    }

    // desktop test: java -cp ... com.songbook.app.SongFile <file>
    public static void main(String[] a) throws Exception {
        for (String fn : a) {
            long t = System.currentTimeMillis();
            List<String[]> rows = parse(readAll(new java.io.FileInputStream(fn)), fn);
            System.out.println(fn + ": " + rows.size() + " rows in " + (System.currentTimeMillis() - t) + " ms");
            for (int i = 0; i < Math.min(4, rows.size()); i++) System.out.println("  " + java.util.Arrays.toString(rows.get(i)));
            if (rows.size() > 4) System.out.println("  last " + java.util.Arrays.toString(rows.get(rows.size() - 1)));
            if (a.length == 1 || fn.endsWith(".json-out")) { }
            if (System.getProperty("dump") != null) {
                java.io.Writer o = new java.io.OutputStreamWriter(new FileOutputStream(System.getProperty("dump")), UTF8);
                o.write(toJson(rows)); o.close();
            }
        }
    }
}
