package com.vocavoice;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.ParcelFileDescriptor;
import java.io.IOException;
import java.io.OutputStream;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 블루투스 이어폰을 통화용 장치로 고정한 뒤
 * 듣기(SpeechRecognizer) → 찾기 → 말하기(TTS) 를 반복한다.
 * 포그라운드 서비스라 화면이 꺼져도 계속 돈다.
 */
public class VocabService extends Service implements RecognitionListener, TextToSpeech.OnInitListener {

    public interface Ui {
        void onStatus(String s);
        void onHeard(String s);
        void onCard(String q, String a);
        void onRunning(boolean running);
        /** 마이크 소리 크기 0~100. raw=원래 소리, boosted=키운 소리(-1이면 없음) */
        void onLevel(int raw, int boosted);
        void onInput(String name);
        void onRecent();
        /** 주변 소음 크기 0~100, 지금 목소리로 판단했는지 */
        void onNoise(int noise, boolean voice);
    }

    public static Ui ui;
    public static boolean running;
    public static String lastStatus = "준비";

    static final String CH = "voca";
    static final String ACTION_STOP = "com.vocavoice.STOP";
    static final String ACTION_RELOAD = "com.vocavoice.RELOAD";
    static final String ACTION_TEST = "com.vocavoice.TEST";
    public static boolean testMode;
    public static String inputName = "";

    private final Handler h = new Handler(Looper.getMainLooper());
    private AudioManager am;
    private SpeechRecognizer sr;
    private TextToSpeech tts;
    private PowerManager.WakeLock wl;
    private Vocab vocab;
    private SharedPreferences prefs;
    private final List<String[]> queue = new ArrayList<>(); // {text, lang}
    private int utt = 0;
    private int errCount = 0;

    private final AudioDeviceCallback devCb = new AudioDeviceCallback() {
        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) {
            if (running && findBt() == null) stopAll("이어폰 연결이 끊겨서 멈췄어요");
        }
    };

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String act = intent != null ? intent.getAction() : null;
        if (ACTION_STOP.equals(act)) { stopAll("멈춤"); return START_NOT_STICKY; }
        if (ACTION_RELOAD.equals(act)) { vocab = Vocab.load(this); if (running) prepareVosk(null); return START_NOT_STICKY; }
        if (running) return START_NOT_STICKY;
        testMode = ACTION_TEST.equals(act);

        createChannel();
        startForeground(1, notif("시작하는 중"), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);

        am = getSystemService(AudioManager.class);
        prefs = getSharedPreferences("voca", 0);
        vocab = Vocab.load(this);

        AudioDeviceInfo bt = findBt();
        if (bt == null) { stopAll("블루투스 이어폰을 연결해 주세요"); return START_NOT_STICKY; }

        // 입력·출력을 모두 이어폰(통화용 블루투스)으로 고정
        am.setMode(AudioManager.MODE_IN_COMMUNICATION);
        if (!am.setCommunicationDevice(bt)) { stopAll("이어폰 마이크로 전환하지 못했어요"); return START_NOT_STICKY; }
        am.registerAudioDeviceCallback(devCb, h);

        PowerManager pm = getSystemService(PowerManager.class);
        wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "voca:listen");
        wl.acquire(4 * 60 * 60 * 1000L);

        running = true;
        if (ui != null) ui.onRunning(true);
        status("이어폰 연결 중…");
        if (testMode) {   // 마이크 테스트: 인식·말하기 없이 소리 크기만 보여줌
            h.postDelayed(() -> {
                if (!running) return;
                if (startPump()) status("마이크 테스트 중 — 이어폰에 대고 말해 보세요");
                else stopAll("이어폰 마이크를 열지 못했어요");
            }, 700);
            return START_NOT_STICKY;
        }
        tts = new TextToSpeech(this, this);
        return START_NOT_STICKY;
    }

    @Override
    public void onInit(int st) {
        if (!running) return;
        if (st != TextToSpeech.SUCCESS) { stopAll("음성 출력(TTS)을 쓸 수 없어요"); return; }
        tts.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) {}
            @Override public void onDone(String id) { h.post(VocabService.this::speakNext); }
            @Override public void onError(String id) { h.post(VocabService.this::speakNext); }
        });
        prepareVosk(() -> h.postDelayed(this::listen, 500)); // 블루투스 통화 연결이 자리잡을 시간
    }

    /* ---------- 이어폰 ---------- */
    private AudioDeviceInfo findBt() {
        if (am == null) am = getSystemService(AudioManager.class);
        for (AudioDeviceInfo d : am.getAvailableCommunicationDevices()) {
            int t = d.getType();
            if (t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || t == AudioDeviceInfo.TYPE_BLE_HEADSET) return d;
        }
        return null;
    }

    private boolean btOk() {
        AudioDeviceInfo cur = am.getCommunicationDevice();
        if (cur != null) {
            int t = cur.getType();
            if (t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || t == AudioDeviceInfo.TYPE_BLE_HEADSET) return true;
        }
        AudioDeviceInfo bt = findBt();   // 잠깐 풀렸으면 다시 고정
        return bt != null && am.setCommunicationDevice(bt);
    }

    /* ---------- 듣기 ---------- */
    private boolean modeEn() { return !"ko".equals(prefs.getString("mode", "en")); }

    private void listen() {
        if (!running) return;
        if (!btOk()) { stopAll("블루투스 이어폰이 없어서 멈췄어요"); return; }
        voskListening = false;
        if (useVosk()) {
            if (!startPump()) { stopAll("이어폰 마이크를 열지 못했어요"); return; }
            handled = false;
            voskReset = true;
            voskListening = true;
            sessionBoost = true;   // 소리 막대는 직접 녹음한 값으로 표시
            status("영어 단어를 말하세요 (Vosk · 내 단어장 " + vocab.words.size() + "개)");
            return;
        }
        if (sr == null) {
            sr = SpeechRecognizer.createSpeechRecognizer(this);
            sr.setRecognitionListener(this);
        }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        String lang = modeEn() ? "en-US" : "ko-KR";
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        // 말이 끝났다고 판단하는 침묵 시간을 짧게 (지원하는 인식기에서만 적용됨)
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 500L);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 400L);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 300L);
        handled = false;
        lastPartialText = "";
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        ready = false;
        sessionBoost = false;
        if (prefs.getBoolean("boost", true) && boostOk && startPump()) {
            // 소곤소곤 모드: 이어폰 마이크 소리를 직접 받아 키운 다음 인식기에 넘김
            try {
                ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
                closeFeed();
                if (readPfd != null) { try { readPfd.close(); } catch (IOException ignored) {} }
                readPfd = pipe[0];
                feed = new Feed(new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]));
                i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readPfd);
                i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1);
                i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
                i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, RATE);
                sessionBoost = true;
            } catch (IOException ignored) {}
        }
        status((modeEn() ? "영어 단어를 말하세요" : "뜻을 한국어로 말하세요") + (sessionBoost ? " (소곤소곤 모드)" : ""));
        h.removeCallbacks(watchdog);
        h.postDelayed(watchdog, 12000);
        try { sr.startListening(i); } catch (Exception e) { resetRecognizer(800); }
    }

    /** 인식기가 12초 동안 아무 답이 없으면 새로 시작 (멈춤 방지) */
    private final Runnable watchdog = () -> {
        if (!running || this.handled) return;
        this.handled = true;
        closeFeed();
        status("다시 듣는 중…");
        resetRecognizer(200);
    };

    private void resetRecognizer(long delay) {
        if (sr != null) { try { sr.destroy(); } catch (Exception ignored) {} sr = null; }
        h.postDelayed(this::listen, delay);
    }

    @Override public void onResults(Bundle b) {
        h.removeCallbacks(commit);
        h.removeCallbacks(watchdog);
        closeFeed();
        if (handled) return;
        handled = true;
        errCount = 0;
        ArrayList<String> list = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (list == null || list.isEmpty()) { h.postDelayed(this::listen, 50); return; }
        handle(list);
    }

    @Override public void onError(int e) {
        h.removeCallbacks(commit);
        h.removeCallbacks(watchdog);
        closeFeed();
        if (!running || handled) return;
        // 인식기가 넘겨준 소리를 못 받는 폰이면 일반 모드로 전환
        if (sessionBoost && !ready && e != SpeechRecognizer.ERROR_NO_MATCH && e != SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
            if (++boostFails >= 2) {
                boostOk = false;
                stopPump();
                status("이 폰에서는 소곤소곤 모드를 쓸 수 없어 일반 모드로 바꿨어요");
                h.postDelayed(this::listen, 1500);
                return;
            }
        }
        switch (e) {
            case SpeechRecognizer.ERROR_NO_MATCH:
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                h.postDelayed(this::listen, 50);
                break;
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                stopAll("마이크 권한이 없어요");
                break;
            default:
                if (++errCount > 8) { stopAll("음성 인식 오류가 계속돼서 멈췄어요 (코드 " + e + ")"); return; }
                status("다시 연결 중… (코드 " + e + ")");
                resetRecognizer(1000);
        }
    }

    @Override public void onReadyForSpeech(Bundle p) { ready = true; if (sessionBoost) boostFails = 0; }
    @Override public void onBeginningOfSpeech() {}
    private long lastRms;
    @Override public void onRmsChanged(float v) {
        // 일반 모드에서는 인식기가 알려주는 소리 크기(대략 -2~10dB)를 표시
        if (sessionBoost || ui == null) return;
        long now = System.currentTimeMillis();
        if (now - lastRms < 80) return;
        lastRms = now;
        ui.onLevel(Math.max(0, Math.min(100, Math.round((v + 2f) / 12f * 100f))), -1);
    }
    @Override public void onBufferReceived(byte[] b) {}
    @Override public void onEndOfSpeech() {}
    /* 빠른 반응: 중간 결과가 단어장 단어와 정확히 맞고 잠깐(0.45초) 그대로면
       말이 끝나기를 기다리지 않고 바로 답한다 */
    private boolean handled;
    private String lastPartialText = "";
    private List<String> lastPartial;
    private final Runnable commit = () -> {
        if (handled || lastPartial == null) return;
        handled = true;
        errCount = 0;
        h.removeCallbacks(watchdog);
        try { sr.cancel(); } catch (Exception ignored) {}
        closeFeed();
        handle(lastPartial);
    };

    @Override public void onPartialResults(Bundle b) {
        if (handled || !running) return;
        ArrayList<String> list = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (list == null || list.isEmpty()) return;
        String t = list.get(0).trim();
        if (t.isEmpty() || t.equals(lastPartialText)) return;
        lastPartialText = t;
        lastPartial = list;
        h.removeCallbacks(commit);
        String cmd = t.replaceAll("\\s", "").toLowerCase(Locale.ROOT);
        boolean isCmd = cmd.matches("그만|멈춰|stop|quit|모드바꿔|switch|switchmode|changemode");
        boolean exact = false;   // 중간 결과는 단어와 완전히 같을 때만 바로 답함
        if (modeEn()) { String n = Vocab.normEn(t); if (!n.isEmpty()) for (Vocab.Word w : vocab.words) if (Vocab.normEn(w.en).equals(n)) { exact = true; break; } }
        else { String n = Vocab.normKo(t); if (!n.isEmpty()) outer: for (Vocab.Word w : vocab.words) for (String x : w.senses) if (Vocab.normKo(x).equals(n)) { exact = true; break outer; } }
        if (isCmd || exact) h.postDelayed(commit, 450);
    }
    @Override public void onEvent(int t, Bundle b) {}

    /* ---------- 소곤소곤 모드: 직접 녹음 + 증폭 ---------- */
    static final int RATE = 16000;
    private AudioRecord rec;
    private android.media.audiofx.NoiseSuppressor ns;
    private Thread pump;
    private volatile boolean pumping;
    private volatile Feed feed;

    /**
     * 인식기로 소리를 보내는 통로. 녹음 스레드가 절대 멈추지 않도록
     * 따로 쓰기 스레드를 두고, 밀리면 오래된 소리는 버린다.
     * (이전 버전: 인식기가 읽기를 멈추면 녹음 스레드가 영원히 멈춰서 두 번째부터 인식이 안 됐음)
     */
    static final class Feed {
        final OutputStream os;
        final java.util.concurrent.LinkedBlockingQueue<byte[]> q = new java.util.concurrent.LinkedBlockingQueue<>(25); // 약 1초
        volatile boolean open = true;
        final Thread t;
        Feed(OutputStream os) {
            this.os = os;
            t = new Thread(() -> {
                try {
                    while (open) {
                        byte[] b = q.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS);
                        if (b != null) os.write(b);
                    }
                } catch (Exception ignored) {
                } finally {
                    open = false;
                    try { os.close(); } catch (IOException ignored) {}
                }
            }, "voca-feed");
            t.setDaemon(true);
            t.start();
        }
        void offer(byte[] b) { if (open && !q.offer(b)) { q.poll(); q.offer(b); } }
        void close() { open = false; q.clear(); t.interrupt(); }
    }
    private ParcelFileDescriptor readPfd;
    private boolean boostOk = true, sessionBoost, ready;
    private int boostFails = 0;

    private AudioDeviceInfo btInput() {
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            int t = d.getType();
            if (t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || t == AudioDeviceInfo.TYPE_BLE_HEADSET) return d;
        }
        return null;
    }

    private boolean startPump() {
        if (rec != null) return true;
        AudioDeviceInfo in = btInput();
        if (in == null) return false;          // 이어폰 마이크가 아니면 쓰지 않음
        try {
            int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            rec = new AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION) // 잡음 제거가 약해서 작은 소리가 덜 깎임
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                    .setBufferSizeInBytes(Math.max(min * 2, 8192))
                    .build();
            rec.setPreferredDevice(in);
            if (prefs.getBoolean("separate", true) && android.media.audiofx.NoiseSuppressor.isAvailable()) {
                try { ns = android.media.audiofx.NoiseSuppressor.create(rec.getAudioSessionId()); if (ns != null) ns.setEnabled(true); }
                catch (Exception ignored) {}
            }
            rec.startRecording();
            AudioDeviceInfo routed = rec.getRoutedDevice();
            AudioDeviceInfo show = routed != null ? routed : in;
            String kind = show.getType() == AudioDeviceInfo.TYPE_BLE_HEADSET ? "LE 오디오" :
                    show.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ? "블루투스 통화(SCO)" :
                    show.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC ? "⚠ 폰 내장 마이크" : "기타(" + show.getType() + ")";
            inputName = show.getProductName() + " · " + kind + (routed != null ? "" : " (연결 확인 중)");
            if (ui != null) h.post(() -> { if (ui != null) ui.onInput(inputName); });
        } catch (Exception e) {
            if (rec != null) { try { rec.release(); } catch (Exception ignored) {} }
            rec = null;
            return false;
        }
        pumping = true;
        final AudioRecord r = rec;
        pump = new Thread(() -> {
            short[] buf = new short[640];          // 40ms
            float[] f = new float[640];
            short[] ps = new short[640];
            int chunk = 0;
            byte[] out = new byte[1280];
            Biquad hp = Biquad.highPass(RATE, 90), lp = Biquad.lowPass(RATE, 3800);  // 목소리 대역만 남김
            double floor = 0;      // 주변 소음 크기(계속 추적)
            int hang = 0;          // 목소리가 끝난 뒤 잠깐 더 열어 둠 (말끝 안 잘리게)
            float gate = 1f;
            while (pumping) {
                int n = r.read(buf, 0, buf.length);
                if (n <= 0) continue;
                Feed o = feed;
                float g = prefs.getInt("gain", 6);
                boolean sep = prefs.getBoolean("separate", true);
                double sumRaw = 0, sumF = 0;
                for (int k = 0; k < n; k++) {
                    sumRaw += (double) buf[k] * buf[k];
                    float v = buf[k];
                    if (sep) v = lp.run(hp.run(v));
                    f[k] = v;
                    sumF += (double) v * v;
                }
                double rmsRaw = Math.sqrt(sumRaw / n), rms = Math.sqrt(sumF / n);

                // 주변 소음 바닥: 조용해지면 빨리 내려가고, 커지면 천천히 올라감
                if (floor == 0) floor = Math.max(rms, 8);
                else if (rms < floor) floor = floor * 0.6 + rms * 0.4;
                else floor = Math.min(floor * 1.015, 6000);
                floor = Math.max(floor, 8);
                double k = new double[]{1.6, 2.0, 2.8}[Math.max(0, Math.min(2, prefs.getInt("sepLevel", 1)))];
                boolean voice = rms > floor * k;
                if (voice) hang = 10; else if (hang > 0) hang--;
                float target = !sep || voice || hang > 0 ? 1f : 0.12f;   // 목소리 없을 때는 주변 소리를 줄임
                gate += (target - gate) * (target > gate ? 0.7f : 0.25f);

                if (++chunk % 2 == 0 && ui != null) {   // 약 0.08초마다 화면에 표시
                    final int lr = level(rmsRaw), lb = level(Math.min(32767, rms * g * gate)), ln = level(floor);
                    final boolean vv = voice || hang > 0;
                    h.post(() -> { if (ui != null) { ui.onLevel(lr, lb); ui.onNoise(ln, vv); } });
                }
                org.vosk.Recognizer vr = voskRec;
                boolean toVosk = vr != null && voskListening;
                if (o == null && !toVosk) continue;           // 말하는 동안엔 버림
                for (int j = 0; j < n; j++) {
                    float v = f[j] * g * gate, a = Math.abs(v);
                    if (a > 20000f) a = 20000f + (a - 20000f) * 0.15f;   // 부드럽게 눌러서 찢어짐 방지
                    if (a > 32767f) a = 32767f;
                    int sv = (int) (v < 0 ? -a : a);
                    ps[j] = (short) sv;
                    out[2 * j] = (byte) sv;
                    out[2 * j + 1] = (byte) (sv >> 8);
                }
                if (o != null) o.offer(java.util.Arrays.copyOf(out, n * 2));   // 절대 막히지 않음
                if (toVosk) {
                    try {
                        if (voskReset) { voskReset = false; vr.reset(); }
                        if (vr.acceptWaveForm(ps, n)) {           // 말 한 덩어리가 끝남
                            List<String> alts = VoskEngine.parse(vr.getResult());
                            if (!alts.isEmpty() && voskListening) {
                                voskListening = false;
                                h.post(() -> onVosk(alts));
                            }
                        }
                    } catch (Exception ignored) {}
                }
            }
        }, "voca-pump");
        pump.start();
        return true;
    }

    /** 2차 필터 (RBJ 공식) */
    static final class Biquad {
        final float b0, b1, b2, a1, a2;
        float x1, x2, y1, y2;
        Biquad(double b0, double b1, double b2, double a0, double a1, double a2) {
            this.b0 = (float) (b0 / a0); this.b1 = (float) (b1 / a0); this.b2 = (float) (b2 / a0);
            this.a1 = (float) (a1 / a0); this.a2 = (float) (a2 / a0);
        }
        static Biquad highPass(int fs, double fc) {
            double w = 2 * Math.PI * fc / fs, c = Math.cos(w), al = Math.sin(w) / (2 * 0.7071);
            return new Biquad((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + al, -2 * c, 1 - al);
        }
        static Biquad lowPass(int fs, double fc) {
            double w = 2 * Math.PI * fc / fs, c = Math.cos(w), al = Math.sin(w) / (2 * 0.7071);
            return new Biquad((1 - c) / 2, 1 - c, (1 - c) / 2, 1 + al, -2 * c, 1 - al);
        }
        float run(float x) {
            float y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
            x2 = x1; x1 = x; y2 = y1; y1 = y;
            return y;
        }
    }

    /** 소리 크기(RMS) → 0~100 (-60dBFS = 0, 0dBFS = 100) */
    static int level(double rms) {
        if (rms < 1) return 0;
        double db = 20 * Math.log10(rms / 32767.0);
        return (int) Math.max(0, Math.min(100, Math.round((db + 60) / 60 * 100)));
    }

    private void closeFeed() {
        Feed o = feed;
        feed = null;
        if (o != null) o.close();
        // 인식기가 다 쓴 통로의 읽는 쪽도 닫아서 쓰기 스레드가 바로 끝나게 함
        if (readPfd != null) { try { readPfd.close(); } catch (IOException ignored) {} readPfd = null; }
    }

    private void stopPump() {
        pumping = false;
        closeFeed();
        if (pump != null) { try { pump.join(300); } catch (InterruptedException ignored) {} pump = null; }
        if (ns != null) { try { ns.release(); } catch (Exception ignored) {} ns = null; }
        if (rec != null) { try { rec.stop(); } catch (Exception ignored) {} rec.release(); rec = null; }
        if (readPfd != null) { try { readPfd.close(); } catch (IOException ignored) {} readPfd = null; }
    }

    private String[] pending;   // {모드, 들은 말, 추측한 단어}

    /* ---------- Vosk (영어 → 뜻, 내 단어장 단어만 알아들음) ---------- */
    private volatile org.vosk.Recognizer voskRec;
    private volatile boolean voskListening, voskReset;

    private boolean wantVosk() { return "vosk".equals(prefs.getString("engine", "google")); }
    private boolean useVosk() { return modeEn() && wantVosk() && voskRec != null; }

    /** 단어장으로 Vosk 인식기 만들기 (모델 불러오기는 1~2초 걸려서 따로 스레드에서) */
    private void prepareVosk(Runnable then) {
        if (!wantVosk()) { if (then != null) h.post(then); return; }
        if (!VoskEngine.installed(this)) {
            status("Vosk 모델이 없어서 Google로 인식해요 (설정에서 받기)");
            if (then != null) h.postDelayed(then, 1200);
            return;
        }
        final Vocab v = vocab;
        new Thread(() -> {
            org.vosk.Recognizer r = null;
            try {
                r = new org.vosk.Recognizer(VoskEngine.model(this), RATE, VoskEngine.grammar(v));
                r.setMaxAlternatives(3);
            } catch (Exception e) { r = null; }
            final org.vosk.Recognizer fr = r;
            h.post(() -> {
                org.vosk.Recognizer old = voskRec;
                voskRec = fr;
                if (old != null && !pumping) old.close();
                if (fr == null) status("Vosk를 불러오지 못해서 Google로 인식해요");
                if (then != null) then.run();
            });
        }, "vosk-load").start();
    }

    private void onVosk(List<String> alts) {
        if (!running || handled) return;
        handled = true;
        errCount = 0;
        handle(alts);
    }

    /* ---------- 처리 ---------- */
    private void handle(List<String> alts) {
        String said = alts.get(0).trim();
        if (ui != null) ui.onHeard("들은 말: “" + said + "”" + (alts.size() > 1 ? "  (다른 후보: " + String.join(" / ", alts.subList(1, Math.min(4, alts.size()))) + ")" : ""));
        String cmd = said.replaceAll("\\s", "").toLowerCase(Locale.ROOT);

        queue.clear();
        if (cmd.matches("그만|멈춰|stop|quit")) {
            say(modeEn() ? "Stopped" : "멈출게요", modeEn() ? "en" : "ko");
            queue.add(new String[]{"#STOP", ""});
            speakNext();
            return;
        }
        if (cmd.matches("모드바꿔|바꿔|switch|change|changemode|switchmode")) {
            prefs.edit().putString("mode", modeEn() ? "ko" : "en").apply();
            if (ui != null) ui.onStatus("모드 변경");
            say(modeEn() ? "영어에서 뜻으로" : "뜻에서 영어로", "ko");
            speakNext();
            return;
        }

        boolean en = modeEn();
        // “혹시 ○○?” 다음에 “yes/맞아” 라고 하면 그 발음을 기억
        if (pending != null) {
            String[] pd = pending;
            pending = null;
            if (cmd.matches("yes|yeah|yep|right|correct|맞아|맞아요|응|네|예|ok|okay")) {
                Learn.put(this, "en".equals(pd[0]), pd[1], pd[2]);
                if (ui != null) { ui.onCard(pd[2], "발음 기억함 ✓"); ui.onRecent(); }
                say("기억할게요", "ko");
                speakNext();
                return;
            }
            if (cmd.matches("no|nope|nah|아니|아니야|아니요|아뇨")) {
                say("알겠어요. 다시 말해 주세요", "ko");
                speakNext();
                return;
            }
        }
        Vocab.Result r = Learn.find(this, vocab, en, alts);
        Learn.addRecent(en, said, r.hits.isEmpty() ? "" : r.hits.get(0).en);
        if (ui != null) ui.onRecent();
        boolean echo = prefs.getBoolean("echo", false);
        if (r.hits.isEmpty()) {
            if (ui != null) ui.onCard(said, "단어장에 없음");
            say("단어장에 없어요", "ko");
        } else if (en) {
            Vocab.Word w = r.hits.get(0);
            if (ui != null) ui.onCard(w.en + (r.guess ? " ?" : ""), w.ko());
            if (r.guess) { say("혹시", "ko"); say(w.en, "en"); }
            else if (echo) say(w.en, "en");
            say(w.ko(), "ko");
            if (r.guess) { say("맞으면 예스", "ko"); pending = new String[]{"en", said, w.en}; }
        } else {
            List<String> ens = new ArrayList<>();
            for (Vocab.Word w : r.hits) ens.add(w.en);
            if (ui != null) ui.onCard(r.hits.size() == 1 ? r.hits.get(0).ko() : said, String.join(", ", ens));
            if (echo) say(said, "ko");
            for (String s : ens) say(s, "en");
        }
        status("답하는 중");
        speakNext();
    }

    /* ---------- 말하기 (이어폰 있을 때만) ---------- */
    private void say(String t, String lang) { queue.add(new String[]{t, lang}); }

    private void speakNext() {
        if (!running) return;
        if (queue.isEmpty()) { h.postDelayed(this::listen, 60); return; }
        String[] p = queue.remove(0);
        if ("#STOP".equals(p[0])) { stopAll("멈춤"); return; }
        if (!btOk()) { stopAll("블루투스 이어폰이 없어서 멈췄어요"); return; }
        tts.setLanguage("en".equals(p[1]) ? Locale.US : Locale.KOREAN);
        tts.setSpeechRate(prefs.getFloat("rate", 1.0f));
        tts.speak(p[0], TextToSpeech.QUEUE_FLUSH, null, "u" + (++utt));
    }

    /* ---------- 정리 ---------- */
    private void stopAll(String msg) {
        running = false;
        h.removeCallbacksAndMessages(null);
        queue.clear();
        if (sr != null) { try { sr.destroy(); } catch (Exception ignored) {} sr = null; }
        stopPump();
        voskListening = false;
        if (voskRec != null) { try { voskRec.close(); } catch (Exception ignored) {} voskRec = null; }
        if (tts != null) { try { tts.stop(); tts.shutdown(); } catch (Exception ignored) {} tts = null; }
        if (am != null) {
            try { am.unregisterAudioDeviceCallback(devCb); } catch (Exception ignored) {}
            am.clearCommunicationDevice();
            am.setMode(AudioManager.MODE_NORMAL);
        }
        if (wl != null && wl.isHeld()) wl.release();
        lastStatus = msg;
        testMode = false;
        if (ui != null) { ui.onStatus(msg); ui.onRunning(false); ui.onLevel(0, -1); }
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onDestroy() { if (running) stopAll("멈춤"); super.onDestroy(); }

    private void status(String s) {
        lastStatus = s;
        if (ui != null) ui.onStatus(s);
        if (running) getSystemService(NotificationManager.class).notify(1, notif(s));
    }

    private void createChannel() {
        NotificationChannel c = new NotificationChannel(CH, "보이스 단어장", NotificationManager.IMPORTANCE_LOW);
        getSystemService(NotificationManager.class).createNotificationChannel(c);
    }

    private Notification notif(String text) {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, VocabService.class).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CH)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("보이스 단어장")
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "정지", stop).build())
                .build();
    }
}
