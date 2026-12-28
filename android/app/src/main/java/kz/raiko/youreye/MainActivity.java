package kz.raiko.youreye;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Raiko-Your Eye для Android.
 * Экран приложения: тот же сайт (public/index.html), открытый с сервера внутри WebView.
 * Android добавляет то, чего нет у сайта:
 *  - кнопки громкости: вверх = «Что вокруг?», вниз = вопрос голосом, долгое нажатие = обычная громкость;
 *  - распознавание речи Android (в WebView браузерного распознавания нет);
 *  - голос телефона (TextToSpeech) как запасной вариант озвучки;
 *  - голосовое приветствие сразу при запуске, без касания экрана;
 *  - звонки: отдаёт странице контакты (имена и номера не уходят с телефона) и набирает номер;
 *  - голосом сообщает, что идёт подключение к серверу или что связи нет.
 */
public class MainActivity extends Activity {
    private static final int REQ_PERMS = 1;
    private static final int REQ_FILE = 2;
    private static final String[] PERMS = {
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.CALL_PHONE
    };

    private final Handler ui = new Handler(Looper.getMainLooper());
    private WebView web;
    private AudioManager audio;
    private TextToSpeech tts;
    private volatile boolean ttsReady;
    private SpeechRecognizer recognizer;
    private boolean listening;
    // Распознаватель иногда не отвечает вовсе (нет сети, занят микрофон): тогда сами говорим «Не расслышал»
    private final Runnable listenWatchdog = () -> {
        if (!listening) return;
        android.util.Log.d("Raiko", "SpeechRecognizer: нет ответа, останавливаю");
        try { if (recognizer != null) recognizer.cancel(); } catch (Exception ignored) {}
        js("srErr", "no-speech");
        finishListening();
    };
    private ValueCallback<Uri[]> fileCallback;
    private String serverUrl;
    private boolean pageLoaded;
    private boolean offlineShown;
    private boolean volLong;

    private final Runnable slowNotice = new Runnable() {
        @Override public void run() {
            if (pageLoaded || offlineShown) return;
            speakNative(msg("connecting"));
            ui.postDelayed(this, 20000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        audio = getSystemService(AudioManager.class);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        serverUrl = getString(R.string.server_url);

        tts = new TextToSpeech(this, status -> ttsReady = status == TextToSpeech.SUCCESS);
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) {}
            @Override public void onDone(String id) { js("ttsDone", id); }
            @Override public void onError(String id) { js("ttsErr", id); }
        });

        // В отладочной сборке страницу можно смотреть через chrome://inspect
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) WebView.setWebContentsDebuggingEnabled(true);
        web = new WebView(this);
        web.setBackgroundColor(0xFF070B16);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setGeolocationEnabled(true);
        web.addJavascriptInterface(new Bridge(), "RaikoNative");
        web.setWebViewClient(new Client());
        web.setWebChromeClient(new Chrome());

        if (allGranted()) start();
        else requestPermissions(PERMS, REQ_PERMS);
    }

    private void start() {
        offlineShown = false;
        pageLoaded = false;
        web.loadUrl(serverUrl);
    }

    private void retry() {
        if (offlineShown) start(); else web.reload();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code == REQ_PERMS) start();
    }

    private boolean has(String p) {
        return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean allGranted() {
        for (String p : PERMS) if (!has(p)) return false;
        return true;
    }

    // ---------- страница ----------
    private class Client extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
            Uri u = req.getUrl();
            String host = Uri.parse(serverUrl).getHost();
            if (host != null && host.equals(u.getHost())) return false;
            try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) {}
            return true;
        }

        @Override
        public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
            if (offlineShown) return;
            pageLoaded = false;
            ui.removeCallbacks(slowNotice);
            ui.postDelayed(slowNotice, 4000);
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            if (offlineShown) return;
            pageLoaded = true;
            ui.removeCallbacks(slowNotice);
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
            if (req.isForMainFrame()) showOffline();
        }

        @Override
        public void onReceivedHttpError(WebView view, WebResourceRequest req, WebResourceResponse resp) {
            if (req.isForMainFrame() && resp.getStatusCode() >= 500) showOffline();
        }
    }

    private void showOffline() {
        if (offlineShown) return;
        offlineShown = true;
        ui.removeCallbacks(slowNotice);
        String text = msg("offline");
        String html = "<!DOCTYPE html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<style>body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:#070B16;color:#FFD338;"
                + "font:800 26px system-ui,sans-serif;text-align:center;padding:24px;box-sizing:border-box}</style></head>"
                + "<body onclick='RaikoNative.retry()'><button style='all:unset;display:block' onclick='RaikoNative.retry()'>"
                + text.replace("<", "&lt;") + "</button></body></html>";
        web.loadDataWithBaseURL(null, html, "text/html", "utf-8", null);
        speakNative(text);
    }

    // ---------- разрешения для страницы ----------
    private class Chrome extends WebChromeClient {
        @Override
        public boolean onConsoleMessage(android.webkit.ConsoleMessage m) {
            android.util.Log.d("Raiko", m.message());
            return true;
        }

        @Override
        public void onPermissionRequest(PermissionRequest r) {
            ui.post(() -> {
                List<String> ok = new ArrayList<>();
                for (String res : r.getResources()) {
                    if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(res) && has(Manifest.permission.CAMERA)) ok.add(res);
                    else if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(res) && has(Manifest.permission.RECORD_AUDIO)) ok.add(res);
                }
                if (ok.isEmpty()) r.deny(); else r.grant(ok.toArray(new String[0]));
            });
        }

        @Override
        public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback cb) {
            cb.invoke(origin, has(Manifest.permission.ACCESS_FINE_LOCATION) || has(Manifest.permission.ACCESS_COARSE_LOCATION), false);
        }

        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> cb, FileChooserParams params) {
            if (fileCallback != null) fileCallback.onReceiveValue(null);
            fileCallback = cb;
            try {
                startActivityForResult(params.createIntent(), REQ_FILE);
            } catch (Exception e) {
                fileCallback = null;
                return false;
            }
            return true;
        }
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        if (code == REQ_FILE && fileCallback != null) {
            fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data));
            fileCallback = null;
            return;
        }
        super.onActivityResult(code, result, data);
    }

    // ---------- кнопки громкости ----------
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int c = e.getKeyCode();
        if (c == KeyEvent.KEYCODE_VOLUME_UP || c == KeyEvent.KEYCODE_VOLUME_DOWN) {
            boolean up = c == KeyEvent.KEYCODE_VOLUME_UP;
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                if (e.getRepeatCount() == 0) {
                    volLong = false;
                } else {
                    // Кнопку держат: меняем громкость как обычно
                    volLong = true;
                    if (e.getRepeatCount() % 3 == 0) {
                        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                                up ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER, AudioManager.FLAG_PLAY_SOUND);
                    }
                }
                return true;
            }
            if (e.getAction() == KeyEvent.ACTION_UP) {
                if (!volLong) {
                    if (offlineShown) { if (up) retry(); }
                    else web.evaluateJavascript("window.raikoKey&&window.raikoKey('" + (up ? "up" : "down") + "')", null);
                }
                volLong = false;
                return true;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    @Override
    public void onBackPressed() {
        if (!offlineShown && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    // ---------- распознавание речи ----------
    private void startListening(String lang) {
        if (!has(Manifest.permission.RECORD_AUDIO)) { js("srErr", "not-allowed"); js("srEnd", ""); return; }
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this);
            recognizer.setRecognitionListener(new Listener());
        }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang);
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        listening = true;
        ui.removeCallbacks(listenWatchdog);
        ui.postDelayed(listenWatchdog, 10000);
        try { recognizer.startListening(i); }
        catch (Exception e) { js("srErr", "aborted"); finishListening(); }
    }

    private void finishListening() {
        if (!listening) return;
        listening = false;
        ui.removeCallbacks(listenWatchdog);
        js("srEnd", "");
    }

    private static String first(Bundle b) {
        if (b == null) return "";
        ArrayList<String> list = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return list != null && !list.isEmpty() && list.get(0) != null ? list.get(0) : "";
    }

    private class Listener implements RecognitionListener {
        @Override public void onReadyForSpeech(Bundle b) {}
        @Override public void onBeginningOfSpeech() {
            // Человек начал говорить: даём ещё время договорить
            ui.removeCallbacks(listenWatchdog);
            ui.postDelayed(listenWatchdog, 15000);
        }
        @Override public void onRmsChanged(float v) {}
        @Override public void onBufferReceived(byte[] b) {}
        @Override public void onEndOfSpeech() {}
        @Override public void onEvent(int t, Bundle b) {}

        @Override public void onPartialResults(Bundle b) {
            String s = first(b);
            if (!s.isEmpty()) { js("speech", s); ui.removeCallbacks(listenWatchdog); ui.postDelayed(listenWatchdog, 8000); }
        }

        @Override public void onResults(Bundle b) {
            String s = first(b);
            if (!s.isEmpty()) js("speech", s);
            finishListening();
        }

        @Override public void onError(int code) {
            if (!listening) return;
            android.util.Log.d("Raiko", "SpeechRecognizer error " + code);
            String e;
            switch (code) {
                case SpeechRecognizer.ERROR_NO_MATCH:
                case SpeechRecognizer.ERROR_SPEECH_TIMEOUT: e = "no-speech"; break;
                case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS: e = "not-allowed"; break;
                case SpeechRecognizer.ERROR_NETWORK:
                case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                case SpeechRecognizer.ERROR_SERVER: e = "network"; break;
                case SpeechRecognizer.ERROR_AUDIO: e = "audio-capture"; break;
                default: e = "aborted";
            }
            js("srErr", e);
            finishListening();
        }
    }

    // ---------- голос телефона ----------
    private Locale localeFor(String lang) {
        if ("kk".equals(lang)) return new Locale("kk", "KZ");
        if ("en".equals(lang)) return Locale.US;
        return new Locale("ru", "RU");
    }

    private void speakTts(String text, String lang, String id) {
        if (!ttsReady || tts == null) { js("ttsErr", id); return; }
        Locale loc = localeFor(lang);
        // Нет казахского голоса: читаем русским, кириллицу он произносит понятно
        if (tts.isLanguageAvailable(loc) < TextToSpeech.LANG_AVAILABLE && "kk".equals(lang)) loc = localeFor("ru");
        tts.setLanguage(loc);
        if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) js("ttsErr", id);
    }

    private String deviceLang() {
        String l = Locale.getDefault().getLanguage();
        return "kk".equals(l) || "ru".equals(l) ? l : "en";
    }

    private void speakNative(String text) {
        // Голос мог ещё не загрузиться сразу после запуска: пробуем чуть позже
        if (!ttsReady) { ui.postDelayed(() -> { if (ttsReady) speakTts(text, deviceLang(), "native"); }, 1500); return; }
        speakTts(text, deviceLang(), "native");
    }

    private String msg(String key) {
        String l = deviceLang();
        if ("connecting".equals(key)) {
            if ("kk".equals(l)) return "Raiko серверіне қосылып жатырмын, күте тұрыңыз.";
            if ("ru".equals(l)) return "Подключаюсь к серверу Raiko, подождите.";
            return "Connecting to the Raiko server, please wait.";
        }
        if ("kk".equals(l)) return "Сервермен байланыс жоқ. Интернетті тексеріп, қайталау үшін дыбысты көтеру батырмасын басыңыз немесе экранды түртіңіз.";
        if ("ru".equals(l)) return "Нет связи с сервером. Проверьте интернет и нажмите кнопку громкости вверх или коснитесь экрана, чтобы попробовать снова.";
        return "No connection to the server. Check the internet and press volume up or tap the screen to try again.";
    }

    // ---------- мост к странице ----------
    private void js(String fn, String arg) {
        ui.post(() -> {
            if (web != null) web.evaluateJavascript(
                    "window.__raikoNative&&window.__raikoNative." + fn + "(" + JSONObject.quote(arg) + ")", null);
        });
    }

    private class Bridge {
        @JavascriptInterface public boolean canListen() { return SpeechRecognizer.isRecognitionAvailable(MainActivity.this); }
        @JavascriptInterface public void listen(String lang) { ui.post(() -> startListening(lang)); }
        @JavascriptInterface public void stopListen() {
            ui.post(() -> {
                if (recognizer == null || !listening) return;
                recognizer.stopListening();
                // Если после «стоп» распознаватель так и не ответит, через 3 с завершаем сами
                ui.removeCallbacks(listenWatchdog);
                ui.postDelayed(listenWatchdog, 3000);
            });
        }
        @JavascriptInterface public void speak(String text, String lang, String id) { speakTts(text, lang, id); }
        @JavascriptInterface public void setRate(float r) { if (tts != null) tts.setSpeechRate(r); }
        @JavascriptInterface public void stopSpeak() { if (tts != null) tts.stop(); }
        @JavascriptInterface public void retry() { ui.post(MainActivity.this::retry); }
        // [[имя, номер], …], по одному номеру на человека (сначала основной). Пустая строка: нет разрешения
        @JavascriptInterface public String contacts() {
            if (!has(Manifest.permission.READ_CONTACTS)) return "";
            JSONArray out = new JSONArray();
            Set<Long> seen = new HashSet<>();
            try (Cursor c = getContentResolver().query(Phone.CONTENT_URI,
                    new String[]{Phone.CONTACT_ID, Phone.DISPLAY_NAME, Phone.NUMBER}, null, null,
                    Phone.IS_SUPER_PRIMARY + " DESC, " + Phone.IS_PRIMARY + " DESC")) {
                while (c != null && c.moveToNext()) {
                    if (c.getString(1) == null || c.getString(2) == null || !seen.add(c.getLong(0))) continue;
                    out.put(new JSONArray().put(c.getString(1)).put(c.getString(2)));
                }
            }
            return out.toString();
        }
        @JavascriptInterface public String call(String number) {
            // Экстренные номера (103, 112) Android не даёт набрать приложению: открываем набор номера
            boolean dial = number.length() <= 3;
            if (!dial && !has(Manifest.permission.CALL_PHONE)) return "denied";
            try {
                startActivity(new Intent(dial ? Intent.ACTION_DIAL : Intent.ACTION_CALL, Uri.fromParts("tel", number, null)));
                return dial ? "dial" : "ok";
            } catch (Exception e) { return "err"; }
        }
        // WebView не даёт вибрировать без касания экрана, а кнопки громкости касанием не считаются
        @JavascriptInterface public void vibrate(String csv) {
            try {
                String[] p = csv.split(",");
                long[] t = new long[p.length + 1];
                for (int i = 0; i < p.length; i++) t[i + 1] = Math.max(0, Long.parseLong(p[i].trim()));
                android.os.Vibrator v = getSystemService(android.os.Vibrator.class);
                if (v != null && v.hasVibrator() && t.length > 1) v.vibrate(android.os.VibrationEffect.createWaveform(t, -1));
            } catch (Exception ignored) {}
        }
    }

    @Override protected void onResume() { super.onResume(); if (web != null) web.onResume(); }
    @Override protected void onPause() { if (web != null) web.onPause(); super.onPause(); }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        if (recognizer != null) recognizer.destroy();
        if (tts != null) tts.shutdown();
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
