package local.present;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/**
 * Shows one deck full screen. Each deck is served from its own secure origin,
 * https://&lt;id&gt;.present.local/, straight from the TV's storage, so relative links,
 * ES modules and fetch() work the way they do on a web server, and decks do not share
 * localStorage. The remote's keys reach the page as ordinary keyboard arrows.
 */
public final class PlayerActivity extends Activity {
    private static final String TAG = App.TAG;
    private static final String HOST_SUFFIX = ".present.local";
    private static final String EXTRA_ID = "deck";

    // Linux input scan codes, so the page sees the right KeyboardEvent.code.
    private static final int SCAN_LEFT = 105;
    private static final int SCAN_RIGHT = 106;
    private static final int SCAN_UP = 103;
    private static final int SCAN_DOWN = 108;
    private static final int SCAN_HOME = 102;
    private static final int SCAN_END = 107;

    /**
     * On a TV every focus is keyboard focus, so the WebView draws its orange focus ring around
     * whatever a deck focuses (reveal.js focuses its slide area). Form fields keep theirs.
     */
    private static final String HIDE_FOCUS_RING = "(function(){"
            + "if(document.getElementById('present-tv-style'))return;"
            + "var s=document.createElement('style');s.id='present-tv-style';"
            + "s.textContent=':focus-visible:not(input):not(textarea):not(select){outline:none !important}';"
            + "(document.head||document.documentElement).appendChild(s);})()";

    private WebView web;
    volatile String deckId;

    static Intent intent(Context c, String id) {
        return new Intent(c, PlayerActivity.class).putExtra(EXTRA_ID, id);
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        web.setFocusable(true);
        web.setFocusableInTouchMode(true);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setTextZoom(100);
        s.setAllowFileAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);

        web.setWebViewClient(new Client());
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage m) {
                Log.d(TAG, "deck: " + m.message() + " (" + m.sourceId() + ":" + m.lineNumber() + ")");
                return true;
            }

            @Override
            public Bitmap getDefaultVideoPoster() {
                // Without this, videos with no poster show a grey placeholder before they play.
                return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
            }
        });
        setContentView(web);
        load(getIntent().getStringExtra(EXTRA_ID));
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        load(intent.getStringExtra(EXTRA_ID));
    }

    void load(String id) {
        Decks.Deck d = id == null ? null : App.get().decks.get(id);
        if (d == null || web == null) {
            finish();
            return;
        }
        deckId = id;
        web.clearCache(false);
        web.loadUrl("https://" + id + HOST_SUFFIX + "/" + Uri.encode(d.entry, "/"));
        web.requestFocus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        App.get().player = this;
        if (web != null) web.onResume();
    }

    @Override
    protected void onPause() {
        App app = App.get();
        if (app.player == this) app.player = null;
        if (web != null) web.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    /**
     * OK and the page keys become "next" and "previous". The arrows go to the page
     * untouched. Back, Home and volume keep their normal meaning.
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (web == null) return super.dispatchKeyEvent(e);
        int code = e.getKeyCode();
        int mapped = map(code);
        if (mapped == 0) return super.dispatchKeyEvent(e);
        if (mapped == code && e.getScanCode() != 0) {
            web.dispatchKeyEvent(e);
        } else {
            // Remapped keys, and arrows without a scan code (some remotes and adb input),
            // get the arrow's scan code so KeyboardEvent.code is filled in too.
            web.dispatchKeyEvent(new KeyEvent(e.getDownTime(), e.getEventTime(), e.getAction(), mapped,
                    e.getRepeatCount(), e.getMetaState(), e.getDeviceId(), scanCode(mapped), e.getFlags(), e.getSource()));
        }
        return true;
    }

    private static int map(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return code;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_PAGE_DOWN:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                return KeyEvent.KEYCODE_DPAD_RIGHT;
            case KeyEvent.KEYCODE_PAGE_UP:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                return KeyEvent.KEYCODE_DPAD_LEFT;
            default:
                return 0;
        }
    }

    private static int scanCode(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT: return SCAN_LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return SCAN_RIGHT;
            case KeyEvent.KEYCODE_DPAD_UP: return SCAN_UP;
            case KeyEvent.KEYCODE_DPAD_DOWN: return SCAN_DOWN;
            case KeyEvent.KEYCODE_MOVE_HOME: return SCAN_HOME;
            case KeyEvent.KEYCODE_MOVE_END: return SCAN_END;
            default: return 0;
        }
    }

    /** A remote-control command from the upload page. */
    void command(String k) {
        if (web == null) return;
        switch (k) {
            case "next": tap(KeyEvent.KEYCODE_DPAD_RIGHT); break;
            case "prev": tap(KeyEvent.KEYCODE_DPAD_LEFT); break;
            case "up": tap(KeyEvent.KEYCODE_DPAD_UP); break;
            case "down": tap(KeyEvent.KEYCODE_DPAD_DOWN); break;
            case "first": tap(KeyEvent.KEYCODE_MOVE_HOME); break;
            case "last": tap(KeyEvent.KEYCODE_MOVE_END); break;
            case "reload": web.reload(); break;
            case "exit": finish(); break;
            default: break;
        }
    }

    private void tap(int code) {
        long t = SystemClock.uptimeMillis();
        int scan = scanCode(code);
        web.requestFocus();
        web.dispatchKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, scan, 0, InputDevice.SOURCE_KEYBOARD));
        web.dispatchKeyEvent(new KeyEvent(t, t + 20, KeyEvent.ACTION_UP, code, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, scan, 0, InputDevice.SOURCE_KEYBOARD));
    }

    private final class Client extends WebViewClient {
        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            Uri u = request.getUrl();
            String host = u.getHost();
            if (!"https".equals(u.getScheme()) || host == null || !host.endsWith(HOST_SUFFIX)) return null;
            String id = host.substring(0, host.length() - HOST_SUFFIX.length());
            return respond(App.get().decks.resolve(id, u.getPath()));
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return false;
        }

        @Override
        public void onPageCommitVisible(WebView view, String url) {
            view.evaluateJavascript(HIDE_FOCUS_RING, null);
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            view.evaluateJavascript(HIDE_FOCUS_RING, null);
            view.requestFocus();
        }

        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            Log.w(TAG, "the page's renderer stopped, crash=" + detail.didCrash());
            Toast.makeText(PlayerActivity.this,
                    "The presentation stopped. The TV may have run out of memory.", Toast.LENGTH_LONG).show();
            ViewGroup parent = (ViewGroup) view.getParent();
            if (parent != null) parent.removeView(view);
            view.destroy();
            web = null;
            finish();
            return true;
        }
    }

    private static WebResourceResponse respond(File f) {
        // No Access-Control-Allow-Origin: each deck is its own origin, so a deck cannot read
        // another deck's files.
        Map<String, String> headers = new HashMap<>();
        headers.put("Cache-Control", "no-cache");
        if (f != null) {
            try {
                String mime = Decks.mime(f.getName());
                boolean text = mime.startsWith("text/") || mime.endsWith("json") || mime.endsWith("xml") || mime.endsWith("+xml");
                return new WebResourceResponse(mime, text ? "utf-8" : null, 200, "OK", headers, new FileInputStream(f));
            } catch (IOException e) {
                Log.w(TAG, "could not read " + f, e);
            }
        }
        return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", headers, new ByteArrayInputStream(new byte[0]));
    }
}
