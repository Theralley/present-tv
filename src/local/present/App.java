package local.present;

import android.app.Application;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.security.SecureRandom;
import java.util.Collections;

/** Holds the deck store, the PIN and the upload server for the life of the process. */
public final class App extends Application {
    static final String TAG = "Present";
    private static App instance;

    Decks decks;
    String pin;
    String token;
    volatile int port;
    volatile MainActivity library;
    volatile PlayerActivity player;
    final Handler main = new Handler(Looper.getMainLooper());

    static App get() {
        return instance;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        decks = new Decks(getFilesDir());

        SharedPreferences prefs = getSharedPreferences("present", MODE_PRIVATE);
        SecureRandom random = new SecureRandom();
        pin = prefs.getString("pin", null);
        if (pin == null) {
            pin = String.valueOf(1000 + random.nextInt(9000));
            prefs.edit().putString("pin", pin).apply();
        }
        token = prefs.getString("token", null);
        if (token == null) {
            byte[] bytes = new byte[24];
            random.nextBytes(bytes);
            StringBuilder b = new StringBuilder();
            for (byte x : bytes) b.append(String.format("%02x", x));
            token = b.toString();
            prefs.edit().putString("token", token).apply();
        }
        if (!prefs.getBoolean("seeded", false)) {
            seedExample();
            prefs.edit().putBoolean("seeded", true).apply();
        }

        new WebServer(this).start();
    }

    /** Puts the bundled "How Present works" deck on the list the first time the app runs. */
    private void seedExample() {
        File tmp = new File(getCacheDir(), "example.html");
        try (InputStream in = getAssets().open("example/how-present-works.html");
             OutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.close();
            decks.install("How Present works.html", tmp);
        } catch (Exception e) {
            Log.w(TAG, "could not add the example deck", e);
        } finally {
            tmp.delete();
        }
    }

    void serverStarted(int p) {
        port = p;
        changed();
    }

    /** The deck list changed. Safe to call from any thread. */
    void changed() {
        main.post(() -> {
            MainActivity m = library;
            if (m != null) m.refresh();
        });
    }

    /** A new version of the deck on screen is reloaded, so it never runs on files that changed under it. */
    void uploaded(String id) {
        main.post(() -> {
            PlayerActivity p = player;
            if (p != null && id.equals(p.deckId)) p.load(id);
            MainActivity m = library;
            if (m != null) m.focusOn(id);
        });
    }

    void deleted(String id) {
        main.post(() -> {
            PlayerActivity p = player;
            if (p != null && id.equals(p.deckId)) p.finish();
        });
        changed();
    }

    boolean onScreen() {
        return library != null || player != null;
    }

    /** Shows a deck. Android only lets an app start a screen while it is on screen itself. */
    boolean open(String id) {
        if (!onScreen()) return false;
        main.post(() -> {
            PlayerActivity p = player;
            if (p != null) {
                p.load(id);
                return;
            }
            MainActivity m = library;
            if (m != null) m.startActivity(PlayerActivity.intent(m, id));
        });
        return true;
    }

    boolean command(String k) {
        if (player == null) return false;
        main.post(() -> {
            PlayerActivity p = player;
            if (p != null) p.command(k);
        });
        return true;
    }

    String playing() {
        PlayerActivity p = player;
        return p == null ? null : p.deckId;
    }

    /** The TV's IPv4 address on the local network, preferring Wi-Fi and Ethernet. */
    static String address() {
        String fallback = null;
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress()) continue;
                    String name = ni.getName();
                    if (name.startsWith("wlan") || name.startsWith("eth")) return a.getHostAddress();
                    if (fallback == null) fallback = a.getHostAddress();
                }
            }
        } catch (Exception ignored) {
            // No network: the caller shows that.
        }
        return fallback;
    }
}
