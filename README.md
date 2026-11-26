<img src="res/drawable-xhdpi/banner.png" alt="Present" width="320">

# Present

**HTML presentations on Android TV and Google TV, straight from the TV's own storage.** No casting,
no screen mirroring, no computer attached while you present. Built for and tested on a Chromecast with
Google TV.

- **Upload** an `.html` file, or a `.zip` with an `index.html` and its files, from any browser on the same
  network. A PIN shown on the TV unlocks the upload page.
- **Present** full screen with the TV remote: → or OK for the next slide, ← for the previous one, ↑ ↓ for
  vertical slides, Back to leave.
- **Free up space on the TV:** hold OK on a deck in the list to delete it. The list shows how much the
  decks use and how much storage is free.
- **Control it from the computer** too: the upload page has Previous / Next / Stop buttons, and its arrow keys
  and space bar work like a clicker.
- **Works offline.** reveal.js and most HTML slide decks work as they are, because the remote's keys reach the
  page as ordinary arrow keys.
- **Small:** about 60 KB, one APK, no libraries, no Google Play Services, no Gradle.

![The example deck that comes with the app, on the TV](docs/remote-slide.png)

## Using it

1. Open **Present** on the TV. The top of its list shows the upload address (`http://<tv-ip>:8080`) and a
   4-digit PIN.
2. Open that address in a browser on a computer on the same network and type the PIN. The browser keeps the
   session for a year.
3. Drop in an `.html` or `.zip` file. With "Show it on the TV straight after uploading" ticked (the default),
   it opens at once. Uploading a file with the same name again replaces that deck, and reloads it if it is on
   screen.
4. Present with the remote, or from the upload page.

From a terminal:

```sh
PRESENT_TV=192.168.1.50:8080 tools/upload.sh --show deck.html
```

It asks for the PIN the first time and keeps the session in `~/.cache/present/`.

The app adds a short example deck, "How Present works", the first time it starts. Delete it on the TV (hold
OK on it) or from the upload page whenever you like.

## Making decks that work well

- **Size.** A 1080p Chromecast with Google TV lays the page out at **960×540 CSS pixels** (2× density). Size
  things in `vw`/`vh`, or let the deck scale a fixed 1920×1080 stage to the window, as reveal.js and most deck
  tools do.
- **One file is simplest:** styles, scripts and images inside the `.html`. A `.zip` works too. Present opens
  the shallowest `index.html`, or else the shallowest `.html` file. Relative paths, ES modules and `fetch()` all
  work.
- **Keys.** The page receives real `keydown` events: OK, Page Down and media-next arrive as `ArrowRight`, and Page
  Up and media-previous as `ArrowLeft`, with `key`, `code` and `keyCode` all set. A Bluetooth presenter clicker
  should therefore work too.
- **Online extras.** Web fonts and CDN scripts load when the TV is online. For offline use, put everything
  in the file or the zip.
- **Keep animations light.** TV sticks are small computers.

## Installing

Build the APK (below), then sideload it. On the TV: Settings → System → About → press "Android TV OS build"
seven times, then Developer options → Wireless debugging on. From the computer:

```sh
adb pair <tv-ip>:<pairing-port>       # once, with the code from "Pair device with pairing code"
adb connect <tv-ip>:<port>
adb install -r build/present.apk
```

Turn Wireless debugging off again afterwards; Present doesn't need it. To remove the app, run
`adb uninstall local.present`.

## Building

`./build.sh` writes `build/present.apk` with the plain Android SDK tools (aapt2, javac, d8, zipalign,
apksigner). It needs:

- JDK 17 (`JAVA_HOME`; defaults to Homebrew's `openjdk@17`)
- Android command-line tools with `build-tools;35.0.0` and `platforms;android-34` (`ANDROID_SDK_ROOT`;
  defaults to Homebrew's `android-commandlinetools`)

On the first build the script creates a signing key in `signing/present.keystore`. **Keep that file:**
Android only accepts an update signed with the same key. With a different key you have to uninstall first,
and that deletes the decks stored on the TV. `signing/` is git-ignored.

The icons are drawn by `python3 art/make_icons.py`, which needs Pillow and uses macOS's Arial Bold.

## How it works

The code is in `src/local/present/`, about 1,450 lines of Java 8.

- **`WebServer.java`** is a small HTTP server on port 8080 (or the next free port up to 8089). The PIN
  unlocks an `HttpOnly; SameSite=Strict` session cookie. Every POST also needs an `X-Present: 1` header,
  which a form on another website cannot send. Five wrong PINs lock the login for a minute. Requests must
  address the TV by IP or a local name (`.local`, `.lan`, …), which blocks DNS rebinding. Six workers with
  a short queue, and the headers must arrive within ten seconds, so idle connections can't tie it up.
- **`Decks.java`** keeps decks in the app's private storage, one folder each. A zip is unpacked with path
  checks and caps of 500 MB, 5,000 files and 32 folder levels. Uploads are capped at 200 MB.
- **`PlayerActivity.java`** is a full-screen WebView. It serves each deck from its own secure origin,
  `https://<id>.present.local/`, straight from storage (`shouldInterceptRequest`). Decks therefore behave as
  they would on a web server, and can't read each other's files or storage. It remaps the remote's keys,
  hides the WebView's orange focus ring (which would otherwise frame reveal.js slides), and keeps the
  screen on.
- **`MainActivity.java`** is the list on the TV, with the upload address and the PIN.

## Limits

- Present must be open on the TV while you upload, and when you press "Show on TV". Android freezes apps in
  the background, and does not let them open a screen.
- The upload page is plain HTTP on your local network. That's fine at home or in an office; don't run it on
  a network you don't trust.
- Tested on one device: Chromecast with Google TV HD (Google TV 14, 32-bit, Android System WebView 157). It
  should run on any Android TV with Android 8.0 or later.

## License

MIT. See [LICENSE](LICENSE).
