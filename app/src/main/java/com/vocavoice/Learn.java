package com.vocavoice;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;

/**
 * 발음 학습: “인식기가 이렇게 알아들으면 → 사실은 이 단어” 를 기억한다.
 * (인식기 자체를 훈련할 수는 없어서, 자주 틀리는 결과를 내 단어에 연결하는 방식)
 */
public class Learn {

    private static final Map<String, String> map = new HashMap<>();
    private static boolean loaded;

    /** 최근 들은 말: {모드(en/ko), 들은 말, 답한 단어(없으면 "")} */
    public static final LinkedList<String[]> recent = new LinkedList<>();

    private static File file(Context c) { return new File(c.getFilesDir(), "learn.txt"); }

    static String key(boolean en, String heard) {
        return (en ? "en:" : "ko:") + (en ? Vocab.normEn(heard) : Vocab.normKo(heard));
    }

    private static synchronized void load(Context c) {
        if (loaded) return;
        loaded = true;
        try {
            File f = file(c);
            if (!f.exists()) return;
            String s = new String(Vocab.readAll(new FileInputStream(f)), StandardCharsets.UTF_8);
            for (String line : s.split("\n")) {
                int t = line.indexOf('\t');
                if (t > 0) map.put(line.substring(0, t), line.substring(t + 1).trim());
            }
        } catch (Exception ignored) {}
    }

    private static synchronized void save(Context c) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) sb.append(e.getKey()).append('\t').append(e.getValue()).append('\n');
        try (FileOutputStream o = new FileOutputStream(file(c))) { o.write(sb.toString().getBytes(StandardCharsets.UTF_8)); }
        catch (Exception ignored) {}
    }

    public static synchronized String get(Context c, boolean en, String heard) {
        load(c);
        return map.get(key(en, heard));
    }

    public static synchronized boolean put(Context c, boolean en, String heard, String word) {
        load(c);
        String k = key(en, heard);
        if (k.length() <= 3) return false;   // 빈 말은 기억하지 않음
        map.put(k, word);
        save(c);
        return true;
    }

    public static synchronized int size(Context c) { load(c); return map.size(); }

    public static synchronized void clear(Context c) { load(c); map.clear(); save(c); }

    public static synchronized void addRecent(boolean en, String heard, String answer) {
        recent.addFirst(new String[]{en ? "en" : "ko", heard, answer});
        while (recent.size() > 12) recent.removeLast();
    }

    public static synchronized List<String[]> recentCopy() { return new ArrayList<>(recent); }

    /** 학습한 연결을 먼저 보고, 없으면 보통 방식으로 찾기 */
    public static Vocab.Result find(Context c, Vocab v, boolean en, List<String> alts) {
        for (String a : alts) {
            String w = get(c, en, a);
            if (w == null) continue;
            for (Vocab.Word x : v.words)
                if (x.en.equalsIgnoreCase(w)) { Vocab.Result r = new Vocab.Result(); r.hits.add(x); return r; }
        }
        return en ? v.findEn(alts) : v.findKo(alts);
    }
}
