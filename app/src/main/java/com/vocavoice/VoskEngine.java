package com.vocavoice;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;
import org.vosk.LibVosk;
import org.vosk.LogLevel;
import org.vosk.Model;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Vosk(오프라인 음성 인식) 모델 받기·불러오기, 내 단어장만 알아듣는 문법 만들기 */
public class VoskEngine {

    static final String[] URLS = {
            "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip",
            "https://huggingface.co/grimso/vosk-models/resolve/main/vosk-model-small-en-us-0.15.zip",
    };
    static final String[] COMMANDS = {"stop", "switch", "change mode", "yes", "no"};

    private static Model model;
    private static boolean busy;

    public interface Progress { void on(String msg, boolean done); }

    static File dir(Context c) { return new File(c.getFilesDir(), "vosk-en"); }

    /** 모델 폴더(am, conf 가 들어 있는 곳) */
    public static File modelRoot(Context c) {
        File d = dir(c);
        if (isModel(d)) return d;
        File[] kids = d.listFiles();
        if (kids != null) for (File k : kids) if (k.isDirectory() && isModel(k)) return k;
        return null;
    }

    private static boolean isModel(File d) { return new File(d, "am").isDirectory() && new File(d, "conf").isDirectory(); }

    public static boolean installed(Context c) { return modelRoot(c) != null; }

    public static synchronized Model model(Context c) throws IOException {
        if (model == null) {
            File root = modelRoot(c);
            if (root == null) throw new IOException("no model");
            LibVosk.setLogLevel(LogLevel.WARNINGS);
            model = new Model(root.getAbsolutePath());
        }
        return model;
    }

    /** 단어장 영어 단어 + 명령어만 알아듣게 하는 목록 (그 밖의 말은 [unk]) */
    public static String grammar(Vocab v) {
        Set<String> s = new LinkedHashSet<>();
        for (Vocab.Word w : v.words) {
            String p = w.en.toLowerCase(Locale.ROOT).replaceAll("[^a-z' ]", " ").replaceAll("\\s+", " ").trim();
            if (!p.isEmpty()) s.add(p);
        }
        for (String c : COMMANDS) s.add(c);
        JSONArray a = new JSONArray();
        for (String p : s) a.put(p);
        a.put("[unk]");
        return a.toString();
    }

    /** Vosk 결과 JSON → 후보 문장 목록 */
    public static List<String> parse(String json) {
        List<String> out = new ArrayList<>();
        try {
            JSONObject o = new JSONObject(json);
            JSONArray alts = o.optJSONArray("alternatives");
            if (alts != null) {
                for (int i = 0; i < alts.length(); i++) add(out, alts.getJSONObject(i).optString("text"));
            } else add(out, o.optString("text"));
        } catch (Exception ignored) {}
        return out;
    }

    private static void add(List<String> out, String t) {
        t = t.replace("[unk]", " ").replaceAll("\\s+", " ").trim();
        if (!t.isEmpty() && !out.contains(t)) out.add(t);
    }

    /* ---------- 모델 내려받기 (약 40MB) ---------- */
    public static void download(Context c, Progress p) {
        if (busy) return;
        busy = true;
        new Thread(() -> {
            File zip = new File(c.getCacheDir(), "vosk.zip");
            try {
                IOException last = null;
                boolean ok = false;
                for (String u : URLS) {
                    try { fetch(u, zip, p); ok = true; break; } catch (IOException e) { last = e; }
                }
                if (!ok) throw last != null ? last : new IOException("download");
                p.on("압축 푸는 중…", false);
                File tmp = new File(c.getFilesDir(), "vosk-tmp");
                deleteAll(tmp);
                unzip(zip, tmp);
                deleteAll(dir(c));
                if (!tmp.renameTo(dir(c))) throw new IOException("rename");
                if (!installed(c)) throw new IOException("모델 폴더를 찾지 못함");
                p.on("Vosk 모델 준비 완료 ✓", true);
            } catch (Exception e) {
                p.on("모델 받기 실패: " + e.getMessage(), true);
            } finally {
                zip.delete();
                busy = false;
            }
        }, "vosk-download").start();
    }

    private static void fetch(String u, File to, Progress p) throws IOException {
        HttpURLConnection con = (HttpURLConnection) new URL(u).openConnection();
        con.setInstanceFollowRedirects(true);
        con.setConnectTimeout(15000);
        con.setReadTimeout(60000);
        int code = con.getResponseCode();
        if (code >= 400) throw new IOException("HTTP " + code);
        long total = con.getContentLengthLong();
        try (InputStream in = con.getInputStream(); FileOutputStream o = new FileOutputStream(to)) {
            byte[] b = new byte[65536];
            long got = 0, lastShown = 0;
            int n;
            while ((n = in.read(b)) > 0) {
                o.write(b, 0, n);
                got += n;
                if (got - lastShown > 1_000_000) {
                    lastShown = got;
                    p.on(total > 0 ? "모델 받는 중… " + (got * 100 / total) + "%" : "모델 받는 중… " + (got / 1_000_000) + "MB", false);
                }
            }
        }
    }

    private static void unzip(File zip, File to) throws IOException {
        String base = to.getCanonicalPath() + File.separator;
        try (ZipInputStream z = new ZipInputStream(new java.io.FileInputStream(zip))) {
            ZipEntry e;
            byte[] b = new byte[65536];
            while ((e = z.getNextEntry()) != null) {
                File f = new File(to, e.getName());
                if (!f.getCanonicalPath().startsWith(base)) continue;   // 이상한 경로는 무시
                if (e.isDirectory()) { f.mkdirs(); continue; }
                f.getParentFile().mkdirs();
                try (FileOutputStream o = new FileOutputStream(f)) {
                    int n;
                    while ((n = z.read(b)) > 0) o.write(b, 0, n);
                }
            }
        }
    }

    static void deleteAll(File f) {
        if (!f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteAll(k);
        f.delete();
    }
}
