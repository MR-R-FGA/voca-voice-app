package com.vocavoice;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 단어장 읽기와 들은 말 → 단어 찾기 */
public class Vocab {

    public static class Word {
        public String en;
        public final List<String> senses = new ArrayList<>();
        public String ko() { return String.join(", ", senses); }
    }

    public static class Result {
        public final List<Word> hits = new ArrayList<>();
        public boolean guess;
    }

    public final List<Word> words = new ArrayList<>();
    public String name = "";

    public static final String USER_FILE = "user.csv";

    /* ---------- 불러오기 ---------- */
    public static Vocab load(Context c) {
        try {
            File f = new File(c.getFilesDir(), USER_FILE);
            Vocab v;
            if (f.exists()) {
                v = fromCsv(decode(readAll(new FileInputStream(f))));
                v.name = c.getSharedPreferences("voca", 0).getString("csvName", "내 단어장");
                if (!v.words.isEmpty()) return v;
            }
            v = fromCsv(decode(readAll(c.getAssets().open("words.csv"))));
            v.name = "W10 D27–D29";
            return v;
        } catch (IOException e) {
            return new Vocab();
        }
    }

    public static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) > 0) o.write(b, 0, n);
        in.close();
        return o.toByteArray();
    }

    /** UTF-8이 아니면 엑셀 한글 CSV(CP949)로 읽음 */
    public static String decode(byte[] b) {
        String s;
        try {
            s = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(b)).toString();
        } catch (CharacterCodingException e) {
            Charset cs;
            try { cs = Charset.forName("MS949"); } catch (Exception ex) { cs = Charset.forName("EUC-KR"); }
            s = new String(b, cs);
        }
        if (s.startsWith("﻿")) s = s.substring(1);
        return s;
    }

    public static List<List<String>> parseCsv(String t) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder f = new StringBuilder();
        boolean q = false;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (q) {
                if (c == '"') {
                    if (i + 1 < t.length() && t.charAt(i + 1) == '"') { f.append('"'); i++; }
                    else q = false;
                } else f.append(c);
            } else if (c == '"') q = true;
            else if (c == ',' || c == '\t') { row.add(f.toString()); f.setLength(0); }
            else if (c == '\n') { row.add(f.toString()); rows.add(row); row = new ArrayList<>(); f.setLength(0); }
            else if (c != '\r') f.append(c);
        }
        if (f.length() > 0 || !row.isEmpty()) { row.add(f.toString()); rows.add(row); }
        return rows;
    }

    public static Vocab fromCsv(String text) {
        Map<String, Word> map = new LinkedHashMap<>();
        for (List<String> r : parseCsv(text)) {
            if (r.size() < 2) continue;
            String en = r.get(0).trim();
            String ko = String.join(",", r.subList(1, r.size())).trim();
            if (en.isEmpty() || ko.isEmpty() || en.matches(".*[가-힣].*")) continue; // 머리글 건너뜀
            String key = en.toLowerCase(Locale.ROOT);
            Word w = map.get(key);
            if (w == null) { w = new Word(); w.en = en; map.put(key, w); }
            for (String s : ko.split("[,;/·]")) {      // 같은 단어가 또 나오면 뜻 합치기
                s = s.trim();
                if (!s.isEmpty() && !w.senses.contains(s)) w.senses.add(s);
            }
        }
        Vocab v = new Vocab();
        v.words.addAll(map.values());
        return v;
    }

    /* ---------- 찾기 ---------- */
    static String normEn(String s) { return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z]", ""); }
    static String normKo(String s) { return s.replaceAll("\\(.*?\\)|\\[.*?\\]", "").replaceAll("[^0-9a-zA-Z가-힣]", ""); }

    static int lev(String a, String b) {
        int[] prev = new int[b.length() + 1], cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++)
                cur[j] = Math.min(Math.min(prev[j] + 1, cur[j - 1] + 1), prev[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
            int[] t = prev; prev = cur; cur = t;
        }
        return prev[b.length()];
    }

    static double ratio(String a, String b) { return (double) lev(a, b) / Math.max(a.length(), b.length()); }

    public Result findEn(List<String> alts) {
        Result r = new Result();
        Word best = null;
        double score = 1e9;
        String first = "";
        for (String raw : alts) {
            String h = normEn(raw);
            if (h.isEmpty()) continue;
            if (first.isEmpty()) first = h;
            for (Word w : words) {
                String k = normEn(w.en);
                if (k.isEmpty()) continue;
                if (k.equals(h)) { r.hits.add(w); return r; }
                double s = ratio(h, k);
                if (s < score) { score = s; best = w; }
            }
        }
        if (best != null && score <= 0.34) { r.hits.add(best); return r; }
        // 문장 속 조각에서 정확히 일치하는 단어 (긴 조각 우선)
        for (String raw : alts) {
            String[] t = raw.toLowerCase(Locale.ROOT).trim().split("\\s+");
            if (t.length < 2) continue;
            for (int n = Math.min(t.length, 5); n >= 1; n--)
                for (int i = 0; i + n <= t.length; i++) {
                    StringBuilder sb = new StringBuilder();
                    for (int j = i; j < i + n; j++) sb.append(t[j]);
                    String h = normEn(sb.toString());
                    if (h.length() < 3) continue;
                    for (Word w : words) if (normEn(w.en).equals(h)) { r.hits.add(w); return r; }
                }
        }
        if (best != null && score <= 0.45 && first.length() >= 4) { r.hits.add(best); r.guess = true; }
        return r;
    }

    public Result findKo(List<String> alts) {
        Result r = new Result();
        for (String raw : alts) {
            String h = normKo(raw);
            if (h.isEmpty()) continue;
            for (Word w : words)
                for (String s : w.senses) if (normKo(s).equals(h)) { r.hits.add(w); break; }
            if (!r.hits.isEmpty()) return r;
        }
        Word best = null;
        double score = 1e9;
        for (String raw : alts) {
            String h = normKo(raw);
            if (h.isEmpty()) continue;
            for (Word w : words)
                for (String x : w.senses) {
                    String k = normKo(x);
                    if (k.isEmpty()) continue;
                    double s = ratio(h, k);
                    if (k.length() >= 2 && h.length() >= 2 && (h.contains(k) || k.contains(h))) s = Math.min(s, 0.25);
                    if (s < score) { score = s; best = w; }
                }
        }
        if (best != null && score <= 0.34) r.hits.add(best);
        return r;
    }
}
