<p align="center"><img src="docs/images/logo.png" width="96" alt="" /></p>

<h1 align="center">Goose Cam</h1>

<p align="center">A private dog camera made from an old Android tablet. Watch, listen and talk to your dog from your phone. You get an alert when it gets loud at home. No cloud account, no subscription, and the video never passes through a server.</p>

<p align="center">
  <img src="docs/images/phone.png" width="260" alt="The viewer on a phone: live picture, hold to talk, status, the last 24 hours of noise and recent clips" />
  <img src="docs/images/phone-dark.png" width="260" alt="The same screen in dark mode" />
  <img src="docs/images/sign-in.png" width="260" alt="Sign-in screen" />
</p>

Built for Goose, a puppy who sleeps in a crate. It's meant for one household: one tablet at home and a couple of phones. It is not a product. The screenshots use demo data (see [Try it](#try-it-without-a-tablet)).

## What it does

- **Live picture and sound.** The tablet's camera turns on only while someone is looking. Pinch or double-tap to zoom; the tablet does the zooming, so the detail is real. There's night view for dark rooms, and the tablet's flashlight can work as a dimmable lamp with a timer.
- **Hold to talk.** Works like a walkie-talkie. The tablet speaker stays silent unless someone is talking or a sound is playing, so there is no echo.
- **Noise alerts.** The tablet listens all the time, with the camera off. When the sound passes a level you set (drag the line on the sound graph), every phone gets an alert. Long barking sessions are grouped into one alert every few minutes.
- **Clips.** When it's loud, the tablet records a short clip and keeps it on the tablet. Phones fetch a clip only when you tap it. You can delete clips one at a time or select several.
- **Calming sounds.** Soft noise, a heartbeat or a whistle. They can play by themselves after a loud noise, or from the **Play soft noise** button on an alert.
- **Privacy pause.** One button turns the camera and microphone off for everyone, for an hour, three hours, or until you turn them back on. Both the tablet and the server enforce it, and it survives restarts.
- **Quiet alerts while I'm home.** A phone that turns this on tells the server where it is. While the phone is on the home network, noise alerts stay quiet. You can still look in, for example at night. The app needs no location permission and never reads the Wi-Fi name. The server compares the phone's internet address with the home's.
- **Two apps, one design.** The Android app is the camera on the tablet and the viewer on phones. iPhones use the web viewer, which can be installed to the Home Screen and receives notifications.

<p align="center"><img src="docs/images/desktop.jpg" width="820" alt="The web viewer on a laptop: picture on the left, status, noise and clips on the right" /></p>

## How it works

```mermaid
flowchart LR
  T["Tablet at home<br/>camera, microphone, clips"]
  S["Small server<br/>Raspberry Pi: sign-in, signalling,<br/>history, alerts"]
  P["Android phone<br/>app"]
  I["iPhone<br/>web viewer"]
  T <-->|WebSocket| S
  P <-->|WebSocket| S
  I <-->|WebSocket| S
  T <-. "WebRTC, peer to peer:<br/>video, audio, clip files" .-> P
  T <-. "WebRTC" .-> I
  S -->|Web Push| P
  S -->|Web Push| I
```

- **server/** Node 24, TypeScript, one dependency (`ws`), SQLite through `node:sqlite`. It signs devices in, passes connection setup messages between the tablet and phones, and stores the last camera state and 30 days of events. It also sends push alerts. It never sees video, audio or clips.
- **android/** Kotlin, Jetpack Compose, Camera2, WebRTC. One app; you pick the camera or viewer role when signing in. Alerts arrive as standard Web Push through [UnifiedPush](https://unifiedpush.org) with its embedded FCM distributor, so the app does not have to stay connected.
- **web/** React 19 and Vite, using [Astryx](https://www.npmjs.com/package/@astryxdesign/core) for the settings sheets. This is the viewer for iPhones and laptops.
- **docs/PROTOCOL.md** describes every message.

Reaching the tablet from outside the home uses a [Cloudflare Tunnel](https://developers.cloudflare.com/cloudflare-one/connections/connect-networks/), so nothing on the router is opened. Live view connects directly between the devices. On mobile networks that block that, it can fall back to Cloudflare's TURN relay. The relay passes encrypted packets and cannot see the picture.

## Security

It's a camera inside a home, so access is locked down:

- **One shared password.** It's stored as PBKDF2-SHA256 with 600,000 iterations. Sign-in attempts are limited per address and overall, and checked in an order that parallel guesses cannot get around.
- **Each device gets its own session token.** The server stores only a hash of it. Android keeps the token encrypted with a key from the Android Keystore. Browsers keep it in an `HttpOnly`, `Secure`, `SameSite=Strict` `__Host-` cookie. Any device can be removed from the app, and loses access at once. Changing the password signs out everyone except you and the tablet.
- **Only the paired tablet can be the camera.** A signed-in phone cannot pretend to be one.
- **The server stamps who sent each message.** It never trusts a name or id from the sender. Requests from other websites are refused by Origin, and the pages carry a strict Content-Security-Policy.
- **The server binds to `127.0.0.1` only.** The tunnel is the only way in, which is why the client address header it adds can be trusted.
- **Video, audio and clips travel only between your devices,** encrypted with DTLS-SRTP.

## Running your own

You need an Android tablet (Android 13 or newer) for the camera, an always-on machine for the server (a Raspberry Pi is plenty), and a domain on Cloudflare for the tunnel.

**Server**

```sh
cd web && npm ci && npm run build && cd ..
cd server && npm ci
SETUP_PASSWORD='a long password' DATA=./data WEB=../web/dist node src/main.ts   # listens on 127.0.0.1:8790
```

Run it under pm2 or systemd so it comes back after a restart. Point a Cloudflare Tunnel at `http://127.0.0.1:8790`. `SETUP_PASSWORD` is only the first password; once you change it in the app, the stored one wins. To add the relay for mobile networks, create a TURN key in the Cloudflare dashboard (Realtime, then TURN). Then run `scripts/set-turn.sh <ssh-host>`, or set `TURN_KEY_ID` and `TURN_KEY_TOKEN` yourself.

**Android app** (JDK 21)

```sh
cd android
./gradlew assembleRelease -PpuppycamServer=https://cam.example.com
adb install -r app/build/outputs/apk/release/app-release.apk
```

Sign in on the tablet as **Camera** and on phones as **Viewer**. To sign with your own key, put a keystore at `~/.android/puppycam.keystore` and set `PUPPYCAM_STORE_PASS`. Without one, the build is signed with your debug key. On the tablet, let the app ignore battery optimisation, and keep the tablet on a charger. Many Samsung tablets can cap charging at 80% to protect the battery.

**iPhone**

Open the site in Safari, then choose Share and Add to Home Screen. Open Goose Cam from the new icon and turn on alerts in Settings. iOS only delivers web notifications to Home Screen apps.

## Try it without a tablet

```sh
cd web && npm ci && npm run build && cd ../server && npm ci
node scripts/demo.mjs            # then open http://localhost:8791, password goose-demo-password
```

This starts a throwaway server with made-up history and a stand-in camera. Live view stays on "Waking the camera", because there is no real picture. You can pass a few small JPEGs to use as clip thumbnails.

## Tests

```sh
cd server && npm test                    # sign-in, lockout, signalling, pause, quiet-at-home, push encryption, revocation
cd android && ./gradlew testDebugUnitTest
```

## Credits

- Fonts: [General Sans](https://www.fontshare.com/fonts/general-sans) by the Indian Type Foundry, from Fontshare.
- Photos in the screenshots are public domain (CC0) from Wikimedia Commons: [puppy on a sofa](https://commons.wikimedia.org/wiki/File:10_Week_Old_German_Shorthaired_Pointer_Puppy_Sleeping_On_Sofa.jpg) by TruckMatt and [sleeping puppies](https://commons.wikimedia.org/wiki/File:Sleeping_Puppies_in_Ulaanbaatar.jpg) by Martin Vorel.

## License

[MIT](LICENSE)
