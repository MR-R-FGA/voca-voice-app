package com.vocavoice;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.database.Cursor;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.app.AlertDialog;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.ArrayAdapter;
import android.text.Editable;
import android.text.TextWatcher;
import java.util.ArrayList;
import java.util.List;
import android.content.res.ColorStateList;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;

public class MainActivity extends Activity implements VocabService.Ui {

    static final int BG = 0xFF14213D, CARD = 0xFF1D2D52, INK = 0xFFF5F7FB, MUTE = 0xFFA8B3CF, ACC = 0xFFFCCA46, OK = 0xFF7BD389, BTN = 0xFF2A3D6B;
    static final int REQ_PERM = 1, REQ_CSV = 2;

    SharedPreferences prefs;
    TextView count, status, heard, q, a;
    Button mEn, mKo, start, test;
    ProgressBar barRaw, barBoost, barNoise;
    TextView noiseLbl;
    TextView inputLbl, rawLbl, boostLbl;
    boolean wantTest;
    Button engG, engV, voskDl;
    TextView voskInfo;
    LinearLayout recentList;
    TextView learnCount;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("voca", 0);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int p = dp(16);
        col.setPadding(p, dp(24), p, dp(40));
        col.setBackgroundColor(BG);

        TextView title = text("보이스 단어장", 26, INK);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(title);
        col.addView(text("블루투스 이어폰으로만 듣고 말합니다 · 화면을 꺼도 계속 돼요", 14, MUTE));

        // 단어장
        LinearLayout box1 = box();
        count = text("", 15, INK);
        box1.addView(count);
        LinearLayout row = new LinearLayout(this);
        row.setPadding(0, dp(8), 0, 0);
        Button load = button("📂 CSV 불러오기", BTN, INK);
        load.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"text/csv", "text/comma-separated-values", "text/plain", "application/vnd.ms-excel", "application/octet-stream"});
            startActivityForResult(i, REQ_CSV);
        });
        Button reset = button("기본 단어장", BTN, INK);
        reset.setOnClickListener(v -> {
            new File(getFilesDir(), Vocab.USER_FILE).delete();
            reloadVocab();
        });
        row.addView(load, weight());
        row.addView(space(8));
        row.addView(reset, weight());
        box1.addView(row);
        col.addView(box1);

        // 모드
        LinearLayout seg = new LinearLayout(this);
        mEn = button("영어 → 뜻", BTN, INK);
        mKo = button("뜻 → 영어", BTN, INK);
        mEn.setOnClickListener(v -> setMode("en"));
        mKo.setOnClickListener(v -> setMode("ko"));
        seg.addView(mEn, weight());
        seg.addView(space(8));
        seg.addView(mKo, weight());
        LinearLayout box2 = box();
        box2.addView(seg);
        col.addView(box2);

        // 시작 버튼
        start = new Button(this);
        start.setTextSize(20);
        start.setTypeface(Typeface.DEFAULT_BOLD);
        start.setAllCaps(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(180), dp(180));
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.topMargin = dp(8);
        col.addView(start, lp);
        start.setOnClickListener(v -> toggle());

        status = text("준비", 15, MUTE);
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, dp(8), 0, 0);
        col.addView(status);
        heard = text("", 14, MUTE);
        heard.setGravity(Gravity.CENTER);
        col.addView(heard);

        // 마이크 소리 막대
        LinearLayout meter = box();
        TextView mt = text("이어폰 마이크 소리", 15, INK);
        mt.setTypeface(Typeface.DEFAULT_BOLD);
        meter.addView(mt);
        inputLbl = text(VocabService.inputName.isEmpty() ? "입력 장치: 시작하면 표시돼요" : "입력 장치: " + VocabService.inputName, 13, MUTE);
        meter.addView(inputLbl);
        rawLbl = text("원래 소리", 13, MUTE);
        rawLbl.setPadding(0, dp(8), 0, 0);
        meter.addView(rawLbl);
        barRaw = bar(OK);
        meter.addView(barRaw, new LinearLayout.LayoutParams(-1, dp(18)));
        boostLbl = text("키운 소리 (소곤소곤 모드)", 13, MUTE);
        boostLbl.setPadding(0, dp(6), 0, 0);
        meter.addView(boostLbl);
        barBoost = bar(ACC);
        meter.addView(barBoost, new LinearLayout.LayoutParams(-1, dp(18)));
        noiseLbl = text("주변 소음", 13, MUTE);
        noiseLbl.setPadding(0, dp(6), 0, 0);
        meter.addView(noiseLbl);
        barNoise = bar(0xFFFF8A80);
        meter.addView(barNoise, new LinearLayout.LayoutParams(-1, dp(18)));

        CheckBox sep = new CheckBox(this);
        sep.setText("주변 소리 걸러내기 (목소리만 남기기)");
        sep.setTextColor(INK);
        sep.setTextSize(15);
        sep.setChecked(prefs.getBoolean("separate", true));
        sep.setOnCheckedChangeListener((c, on) -> prefs.edit().putBoolean("separate", on).apply());
        meter.addView(sep);
        TextView sepLbl = text("", 14, INK);
        SeekBar sepBar = new SeekBar(this);
        sepBar.setMax(2);
        String[] sepNames = {"약하게 (작은 목소리도 통과)", "보통", "강하게 (시끄러운 곳)"};
        int s0 = prefs.getInt("sepLevel", 1);
        sepBar.setProgress(s0);
        sepLbl.setText("걸러내기 세기: " + sepNames[s0]);
        sepBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int v, boolean u) {
                sepLbl.setText("걸러내기 세기: " + sepNames[v]);
                prefs.edit().putInt("sepLevel", v).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {}
        });
        meter.addView(sepLbl);
        meter.addView(sepBar);
        meter.addView(text("말할 때 원래 소리 막대가 거의 안 움직이면 이어폰 마이크 소리가 앱에 안 들어오는 거예요. 키운 소리 막대가 끝까지 꽉 차면 증폭을 낮추세요.", 12, MUTE));
        test = button("🎤 이어폰 마이크 테스트", BTN, INK);
        test.setOnClickListener(v -> {
            if (VocabService.running) {
                if (VocabService.testMode) startService(new Intent(this, VocabService.class).setAction(VocabService.ACTION_STOP));
                else onStatus("듣기를 멈춘 뒤에 테스트할 수 있어요");
                return;
            }
            wantTest = true;
            launch();
        });
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, dp(48));
        tlp.topMargin = dp(8);
        meter.addView(test, tlp);
        col.addView(meter);

        // 카드
        LinearLayout box3 = box();
        q = text("—", 28, INK);
        q.setTypeface(Typeface.DEFAULT_BOLD);
        a = text("", 20, ACC);
        box3.addView(q);
        box3.addView(a);
        col.addView(box3);

        // 발음 학습
        LinearLayout lb = box();
        TextView lt = text("내 발음 학습", 15, INK);
        lt.setTypeface(Typeface.DEFAULT_BOLD);
        lb.addView(lt);
        lb.addView(text("잘못 알아들은 말 옆의 ‘고치기’를 눌러 맞는 단어를 고르면, 다음부터 그렇게 들려도 그 단어로 답해요. “혹시 ○○?” 하고 물을 때 “yes”라고 하면 자동으로 기억해요.", 12, MUTE));
        learnCount = text("", 13, MUTE);
        learnCount.setPadding(0, dp(6), 0, dp(4));
        lb.addView(learnCount);
        recentList = new LinearLayout(this);
        recentList.setOrientation(LinearLayout.VERTICAL);
        lb.addView(recentList);
        Button clearLearn = button("학습 내용 모두 지우기", BTN, INK);
        clearLearn.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setMessage("기억한 발음을 모두 지울까요?")
                .setPositiveButton("지우기", (d, w) -> { Learn.clear(this); onRecent(); })
                .setNegativeButton("취소", null).show());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, dp(44));
        clp.topMargin = dp(8);
        lb.addView(clearLearn, clp);
        col.addView(lb);

        // 설정
        LinearLayout box4 = box();
        TextView et = text("영어 → 뜻 인식 엔진", 15, INK);
        et.setTypeface(Typeface.DEFAULT_BOLD);
        box4.addView(et);
        LinearLayout eng = new LinearLayout(this);
        eng.setPadding(0, dp(6), 0, dp(4));
        engG = button("Google", BTN, INK);
        engV = button("Vosk (내 단어장만)", BTN, INK);
        engG.setOnClickListener(v -> setEngine("google"));
        engV.setOnClickListener(v -> setEngine("vosk"));
        eng.addView(engG, weight());
        eng.addView(space(8));
        eng.addView(engV, weight());
        box4.addView(eng);
        voskInfo = text("", 13, MUTE);
        box4.addView(voskInfo);
        voskDl = button("Vosk 영어 모델 받기 (약 40MB)", BTN, INK);
        voskDl.setOnClickListener(v -> {
            voskDl.setEnabled(false);
            VoskEngine.download(this, (msg, done) -> runOnUiThread(() -> {
                voskInfo.setText(msg);
                if (done) { voskDl.setEnabled(true); refreshEngine(); voskInfo.setText(msg); }
            }));
        });
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(-1, dp(44));
        vlp.topMargin = dp(6);
        box4.addView(voskDl, vlp);
        refreshEngine();
        CheckBox echo = new CheckBox(this);
        echo.setText("질문 단어도 같이 읽기");
        echo.setTextColor(INK);
        echo.setTextSize(15);
        echo.setChecked(prefs.getBoolean("echo", false));
        echo.setOnCheckedChangeListener((c, on) -> prefs.edit().putBoolean("echo", on).apply());
        box4.addView(echo);
        TextView rateLbl = text("", 15, INK);
        SeekBar rate = new SeekBar(this);
        rate.setMax(8); // 0.6 ~ 1.4
        float r0 = prefs.getFloat("rate", 1.0f);
        rate.setProgress(Math.round((r0 - 0.6f) * 10));
        rateLbl.setText(String.format("말하기 속도 %.1f", r0));
        rate.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean u) {
                float r = 0.6f + v / 10f;
                rateLbl.setText(String.format("말하기 속도 %.1f", r));
                prefs.edit().putFloat("rate", r).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        box4.addView(rateLbl);
        box4.addView(rate);
        CheckBox boost = new CheckBox(this);
        boost.setText("소곤소곤 모드 (작은 목소리 키우기)");
        boost.setTextColor(INK);
        boost.setTextSize(15);
        boost.setChecked(prefs.getBoolean("boost", true));
        boost.setOnCheckedChangeListener((c, on) -> prefs.edit().putBoolean("boost", on).apply());
        box4.addView(boost);
        TextView gainLbl = text("", 15, INK);
        SeekBar gain = new SeekBar(this);
        gain.setMax(15); // x1 ~ x16
        int g0 = prefs.getInt("gain", 6);
        gain.setProgress(g0 - 1);
        gainLbl.setText("마이크 키우기 x" + g0 + "  (너무 크면 소리가 찢어져요)");
        gain.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean u) {
                gainLbl.setText("마이크 키우기 x" + (v + 1) + "  (너무 크면 소리가 찢어져요)");
                prefs.edit().putInt("gain", v + 1).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        box4.addView(gainLbl);
        box4.addView(gain);
        CheckBox auto = new CheckBox(this);
        auto.setText("자동 업데이트 (앱을 열 때 확인)");
        auto.setTextColor(INK);
        auto.setTextSize(15);
        auto.setChecked(prefs.getBoolean("autoUpdate", true));
        auto.setOnCheckedChangeListener((c, on) -> prefs.edit().putBoolean("autoUpdate", on).apply());
        box4.addView(auto);
        Button upd = button("지금 업데이트 확인", BTN, INK);
        upd.setOnClickListener(v -> {
            if (VocabService.running) { onStatus("듣기를 멈춘 뒤에 업데이트할 수 있어요"); return; }
            onStatus("업데이트 확인 중…");
            Updater.check(this, true, this::onStatus);
        });
        box4.addView(upd, new LinearLayout.LayoutParams(-1, dp(48)));
        TextView ver = text("", 13, MUTE);
        try { ver.setText("현재 버전 v" + getPackageManager().getPackageInfo(getPackageName(), 0).getLongVersionCode()); } catch (Exception ignored) {}
        box4.addView(ver);
        box4.addView(text("“모드 바꿔” / “switch” 라고 말하면 방향이 바뀌고, “그만” / “stop” 이면 멈춥니다. 시작한 뒤에는 화면을 꺼도 됩니다. 이어폰 연결이 끊기면 즉시 멈춰요.", 13, MUTE));
        col.addView(box4);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        sv.addView(col);
        setContentView(sv);

        reloadVocab();
        setMode(prefs.getString("mode", "en"));
    }

    @Override protected void onResume() {
        super.onResume();
        VocabService.ui = this;
        onRunning(VocabService.running);
        onStatus(VocabService.lastStatus);
        onRecent();
        setMode(prefs.getString("mode", "en"));
        if (!checkedUpdate && !VocabService.running && prefs.getBoolean("autoUpdate", true)) {
            checkedUpdate = true;
            Updater.check(this, false, this::onStatus);
        }
    }

    static boolean checkedUpdate;

    @Override protected void onPause() {
        super.onPause();
        VocabService.ui = null;
    }

    /* ---------- 시작/정지 ---------- */
    void toggle() {
        if (VocabService.running) {
            startService(new Intent(this, VocabService.class).setAction(VocabService.ACTION_STOP));
            return;
        }
        wantTest = false;
        launch();
    }

    void launch() {
        String[] need = {Manifest.permission.RECORD_AUDIO, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS};
        for (String s : need)
            if (checkSelfPermission(s) != PackageManager.PERMISSION_GRANTED) { requestPermissions(need, REQ_PERM); return; }
        startSvc();
    }

    void startSvc() {
        Intent i = new Intent(this, VocabService.class);
        if (wantTest) i.setAction(VocabService.ACTION_TEST);
        startForegroundService(i);
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        if (req != REQ_PERM) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            onStatus("마이크 권한을 허용해야 쓸 수 있어요");
            return;
        }
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            onStatus("‘근처 기기’ 권한을 허용해야 이어폰을 쓸 수 있어요");
            return;
        }
        startSvc();
    }

    /* ---------- CSV ---------- */
    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_CSV || res != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            byte[] bytes = Vocab.readAll(getContentResolver().openInputStream(uri));
            Vocab v = Vocab.fromCsv(Vocab.decode(bytes));
            if (v.words.isEmpty()) { onStatus("읽을 수 있는 단어가 없어요 (첫 칸 영어, 둘째 칸 뜻)"); return; }
            try (FileOutputStream o = new FileOutputStream(new File(getFilesDir(), Vocab.USER_FILE))) { o.write(bytes); }
            prefs.edit().putString("csvName", fileName(uri)).apply();
            reloadVocab();
        } catch (Exception e) {
            onStatus("파일을 읽지 못했어요");
        }
    }

    String fileName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0) return c.getString(i);
            }
        } catch (Exception ignored) {}
        return "내 단어장";
    }

    void reloadVocab() {
        Vocab v = Vocab.load(this);
        count.setText(v.name + " · 단어 " + v.words.size() + "개");
        if (VocabService.running) startService(new Intent(this, VocabService.class).setAction(VocabService.ACTION_RELOAD));
    }

    void setEngine(String e) {
        prefs.edit().putString("engine", e).apply();
        refreshEngine();
        if (VocabService.running) onStatus("엔진 변경은 다시 시작하면 적용돼요");
    }

    void refreshEngine() {
        boolean vosk = "vosk".equals(prefs.getString("engine", "google"));
        boolean has = VoskEngine.installed(this);
        style(engG, vosk ? BTN : ACC, vosk ? INK : BG);
        style(engV, vosk ? ACC : BTN, vosk ? BG : INK);
        voskDl.setVisibility(vosk && !has ? View.VISIBLE : View.GONE);
        voskInfo.setText(!vosk ? "아무 말이나 받아적은 뒤 단어장에서 찾아요. 뜻 → 영어는 항상 Google이에요."
                : has ? "Vosk 준비됨 ✓ 인터넷 없이, 단어장 단어만 골라서 알아들어요. (뜻 → 영어는 Google)"
                : "Vosk를 쓰려면 모델을 한 번 받아야 해요. 와이파이에서 받으세요.");
    }

    void setMode(String m) {
        prefs.edit().putString("mode", m).apply();
        style(mEn, "en".equals(m) ? ACC : BTN, "en".equals(m) ? BG : INK);
        style(mKo, "ko".equals(m) ? ACC : BTN, "ko".equals(m) ? BG : INK);
    }

    /* ---------- 서비스 → 화면 ---------- */
    @Override public void onStatus(String s) {
        runOnUiThread(() -> {
            status.setText(s);
            if ("모드 변경".equals(s)) setMode(prefs.getString("mode", "en"));
        });
    }
    @Override public void onHeard(String s) { runOnUiThread(() -> heard.setText(s)); }
    @Override public void onCard(String qq, String aa) { runOnUiThread(() -> { q.setText(qq); a.setText(aa); }); }
    @Override public void onLevel(int raw, int boosted) {
        runOnUiThread(() -> {
            barRaw.setProgress(raw);
            barBoost.setProgress(Math.max(0, boosted));
            rawLbl.setText("원래 소리 " + raw);
            boostLbl.setText(boosted < 0 ? "인식기에 가는 소리 (소곤소곤 모드 꺼짐)" : "인식기에 가는 소리 " + boosted + (boosted >= 98 ? "  ⚠ 너무 큼" : ""));
        });
    }
    @Override public void onNoise(int noise, boolean voice) {
        runOnUiThread(() -> {
            barNoise.setProgress(noise);
            noiseLbl.setText("주변 소음 " + noise + (voice ? "   🗣 목소리 감지" : "   … 조용 / 주변 소리"));
        });
    }

    @Override public void onRecent() {
        runOnUiThread(() -> {
            learnCount.setText("기억한 발음 " + Learn.size(this) + "개 · 최근 들은 말");
            recentList.removeAllViews();
            List<String[]> rs = Learn.recentCopy();
            if (rs.isEmpty()) recentList.addView(text("아직 없어요", 13, MUTE));
            for (String[] r : rs) {
                LinearLayout row = new LinearLayout(this);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0, dp(4), 0, dp(4));
                TextView t = text("“" + r[1] + "” → " + (r[2].isEmpty() ? "없음" : r[2]), 14, r[2].isEmpty() ? 0xFFFF8A80 : INK);
                row.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
                Button fix = button("고치기", BTN, INK);
                fix.setTextSize(13);
                fix.setOnClickListener(v -> pickWord("en".equals(r[0]), r[1]));
                row.addView(fix, new LinearLayout.LayoutParams(dp(84), dp(40)));
                recentList.addView(row);
            }
        });
    }

    /** 단어장에서 맞는 단어 고르기 (검색 가능) */
    void pickWord(boolean en, String heard) {
        Vocab v = Vocab.load(this);
        List<String> all = new ArrayList<>();
        for (Vocab.Word w : v.words) all.add(w.en + "  ·  " + w.ko());
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), 0);
        EditText search = new EditText(this);
        search.setHint("검색 (영어나 뜻)");
        search.setSingleLine(true);
        box.addView(search);
        ListView lv = new ListView(this);
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<>(all));
        lv.setAdapter(ad);
        box.addView(lv, new LinearLayout.LayoutParams(-1, dp(360)));
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("“" + heard + "” 은(는) 어떤 단어?")
                .setView(box)
                .setNegativeButton("취소", null)
                .create();
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int a, int b, int d) {}
            @Override public void onTextChanged(CharSequence c, int a, int b, int d) {}
            @Override public void afterTextChanged(Editable e) {
                String q = e.toString().trim().toLowerCase();
                ad.clear();
                for (String x : all) if (q.isEmpty() || x.toLowerCase().contains(q)) ad.add(x);
                ad.notifyDataSetChanged();
            }
        });
        lv.setOnItemClickListener((parent, view, pos, id) -> {
            String item = ad.getItem(pos);
            String word = item.substring(0, item.indexOf("  ·  "));
            if (Learn.put(this, en, heard, word)) onStatus("기억했어요: “" + heard + "” → " + word);
            else onStatus("이 말은 기억할 수 없어요");
            onRecent();
            dlg.dismiss();
        });
        dlg.show();
    }

    @Override public void onInput(String name) { runOnUiThread(() -> inputLbl.setText("입력 장치: " + name)); }
    @Override public void onRunning(boolean r) {
        runOnUiThread(() -> {
            test.setText(r && VocabService.testMode ? "■ 테스트 멈추기" : "🎤 이어폰 마이크 테스트");
            start.setText(r && !VocabService.testMode ? "듣는 중\n탭: 멈춤" : r ? "테스트 중\n탭: 멈춤" : "탭해서\n시작");
            GradientDrawable d = new GradientDrawable();
            d.setShape(GradientDrawable.OVAL);
            d.setColor(r ? OK : ACC);
            start.setBackground(d);
            start.setTextColor(BG);
        });
    }

    /* ---------- 작은 도우미 ---------- */
    ProgressBar bar(int color) {
        ProgressBar b = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        b.setMax(100);
        b.setProgressTintList(ColorStateList.valueOf(color));
        b.setProgressBackgroundTintList(ColorStateList.valueOf(BTN));
        return b;
    }

    int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    Button button(String s, int bg, int fg) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(15);
        style(b, bg, fg);
        return b;
    }

    void style(Button b, int bg, int fg) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(12));
        d.setColor(bg);
        b.setBackground(d);
        b.setTextColor(fg);
    }

    LinearLayout box() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(16));
        d.setColor(CARD);
        l.setBackground(d);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(14);
        l.setLayoutParams(lp);
        return l;
    }

    LinearLayout.LayoutParams weight() { return new LinearLayout.LayoutParams(0, dp(48), 1f); }

    View space(int w) { View v = new View(this); v.setLayoutParams(new LinearLayout.LayoutParams(dp(w), 1)); return v; }
}
