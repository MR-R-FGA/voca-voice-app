package com.vocavoice;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.provider.Settings;
import android.widget.Toast;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** GitHub 릴리스(latest)에서 새 버전을 확인하고 내려받아 설치 */
public class Updater {

    static final String BASE = "https://github.com/MR-R-FGA/voca-voice-app/releases/download/latest/";

    public interface Cb { void msg(String s); }

    private static boolean busy;

    public static void check(Activity a, boolean manual, Cb cb) {
        if (busy) return;
        busy = true;
        new Thread(() -> {
            try {
                int remote = Integer.parseInt(new String(get(BASE + "version.txt"), StandardCharsets.UTF_8).trim());
                int local = (int) a.getPackageManager().getPackageInfo(a.getPackageName(), 0).getLongVersionCode();
                if (remote <= local) { if (manual) post(a, cb, "최신 버전이에요 (v" + local + ")"); return; }
                if (!a.getPackageManager().canRequestPackageInstalls()) {
                    post(a, cb, "새 버전 v" + remote + "이 있어요. ‘이 출처 허용’을 켜고 돌아오세요");
                    a.runOnUiThread(() -> a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + a.getPackageName()))));
                    return;
                }
                post(a, cb, "새 버전 v" + remote + " 내려받는 중…");
                byte[] apk = get(BASE + "voca-voice.apk");
                install(a, apk);
                post(a, cb, "새 버전 v" + remote + " 설치 중… (앱이 잠깐 닫혀요)");
            } catch (FileNotFoundException e) {
                if (manual) post(a, cb, "업데이트 파일에 접근할 수 없어요 (저장소가 비공개인지 확인)");
            } catch (Exception e) {
                if (manual) post(a, cb, "업데이트 확인 실패: " + e.getClass().getSimpleName());
            } finally {
                busy = false;
            }
        }).start();
    }

    private static void post(Activity a, Cb cb, String s) { a.runOnUiThread(() -> cb.msg(s)); }

    private static byte[] get(String u) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(10000);
        c.setReadTimeout(60000);
        c.setUseCaches(false);
        int code = c.getResponseCode();
        if (code == 404) throw new FileNotFoundException(u);
        if (code >= 400) throw new IOException("HTTP " + code);
        return Vocab.readAll(c.getInputStream());
    }

    private static void install(Context c, byte[] apk) throws IOException {
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        // 이 앱이 직접 설치한 뒤부터는 확인 창 없이 업데이트됨
        p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        int id = pi.createSession(p);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (OutputStream o = s.openWrite("app.apk", 0, apk.length)) {
                o.write(apk);
                s.fsync(o);
            }
            Intent i = new Intent(c, Done.class);
            PendingIntent pend = PendingIntent.getBroadcast(c, id, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
            s.commit(pend.getIntentSender());
        }
    }

    /** 설치 결과 받기 */
    public static class Done extends BroadcastReceiver {
        @Override
        @SuppressWarnings("deprecation")
        public void onReceive(Context c, Intent i) {
            int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -999);
            if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    c.startActivity(confirm);
                }
            } else if (st != PackageInstaller.STATUS_SUCCESS) {
                Toast.makeText(c, "업데이트 실패: " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE), Toast.LENGTH_LONG).show();
            }
        }
    }
}
