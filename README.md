# Lantern

Use the model running on your desktop from your Android phone, on your own
network, with no cloud in between. A sibling of
[Hermit](https://github.com/tdfb/Hermit).

**So far you can pair and chat. The app doesn't save chats yet**: history,
encrypted on the phone, comes next.

```
phone  --TLS 1.3, both sides prove a key-->  lantern-gateway :8443
                                             lantern-gateway  -->  llama-server 127.0.0.1:8080
```

llama-server stays on 127.0.0.1 and is not changed, so Hermit and Continue keep
working.

## Set up the gateway (Ubuntu 24.04 or 26.04)

```sh
sudo apt install git ghc cabal-install zlib1g-dev openssl qrencode curl
git clone https://github.com/tdfb/Lantern && cd Lantern
deploy/build.sh                      # slow the first time
mkdir -p ~/.config/systemd/user
cp deploy/lantern-gateway.service ~/.config/systemd/user/
systemctl --user daemon-reload
systemctl --user enable --now lantern-gateway
deploy/ufw.sh 192.168.1.0/24         # your subnet; run with no argument to see it
```

- `ufw` rules only count if `ufw` is on (`sudo ufw status`). Before turning it
  on, allow whatever else you reach this computer for, such as SSH.
- If your shell says `lantern-gateway: command not found`, log out and in once:
  Ubuntu adds `~/.local/bin` to your path only if it exists when you log in.
- The service runs while you are logged in. To keep it running when you are
  not: `loginctl enable-linger`.
- Give the desktop a fixed address in your router, so the phone can find it.

About `deploy/cabal.config`: older `cabal` versions, Ubuntu 24.04's among them,
don't trust Hackage's current signing keys. The file names them, for this project only, without
touching your own `cabal` settings. Compare them with
[the key holders' list](https://github.com/haskell-infra/hackage-root-keys).

## Speech (optional)

Talk to the model and hear it answer, in English or Brazilian Portuguese.
[Whisper](https://github.com/ggml-org/whisper.cpp) writes down what you say and
[Piper](https://github.com/OHF-Voice/piper1-gpl) reads replies, both on the
desktop. Your voice goes from the phone to your desktop and nowhere else.

```sh
sudo apt install python3-venv curl
deploy/speech.sh          # about 600 MB; "deploy/speech.sh large" hears better, slower
```

Then **Check connection** in the app's menu. The engines go in
`~/.local/share/local-speech`, which [Hermit](https://github.com/tdfb/Hermit)
uses too. They run on the processor, not the graphics card, and only while you
use them; delete that folder to remove them. If you update from an older
gateway, run `git pull`, `deploy/build.sh` and
`systemctl --user restart lantern-gateway` first.

## Pair, list, revoke

```sh
lantern-gateway pair          # QR code, good for five minutes
lantern-gateway devices       # who is paired
lantern-gateway revoke NAME   # or the code shown by "devices"
```

`pair` asks you to say yes, after showing a code that your phone should show
too. Revoking takes effect at once.

## The app (Android 10 or newer)

### Get it

**Built by GitHub.** Open the repository's
[Actions tab](https://github.com/tdfb/Lantern/actions/workflows/android.yml),
pick the newest green run on `main`, and download `lantern-apk` at the bottom
(you need to be signed in). Unzip it to get `app-debug.apk`.

**Or built by you.** Install a current [Android Studio](https://developer.android.com/studio),
open the `android` folder in it, let it sync, then generate an APK from the
*Build* menu. From a terminal, with the Android SDK installed and a
JDK 17 or newer:

```sh
cd android
ANDROID_HOME=~/Android/Sdk ./gradlew :app:assembleDebug
```

Your own build leaves the APK in `android/app/build/outputs/apk/debug/`.

### Put it on the phone

By USB: `sudo apt install adb`, turn on **Developer options** (tap *Build
number* seven times under *About phone*), turn on **USB debugging**, plug in,
accept the question on the phone, then:

```sh
adb install app-debug.apk
```

Or copy the APK to the phone, open it there, and allow your file manager to
install apps.

### Pair

1. On the desktop: `lantern-gateway pair`
2. In the app: **Scan QR code**, and allow the camera. Android 17 and newer also
   ask to let Lantern reach your local network; allow that too.
3. Check that the desktop shows the same code as the phone, and type `y` there.

The app then names the model that is running. To stop, choose **Unpair** in its
menu and run `lantern-gateway revoke` on the desktop.

### Chat

- The model's name is at the top, with its thinking level under it.
- **Stop** ends a reply, and llama-server stops working on it.
- What the model thought is folded away above each reply; tap to open it.
- Replies show Markdown and code blocks. Links are written out and can't be
  tapped, and images are never loaded.
- **Microphone** (in the message box): speak, tap again to stop (two minutes at
  most). The words appear in the box for you to check, then **Send**. Choosing
  your language under **I speak** makes this about twice as fast.
- **Read aloud** under a reply, or **Read replies aloud** in the menu. Code is
  skipped.
- The chat lasts only as long as Android keeps the app in memory. If you switch
  to another app during a long reply, Android may pause or cut it.

The phone's key is made inside the Android Keystore and never leaves it. The app
asks for the camera (to scan), the microphone (when you first speak a message)
and the network, and has no analytics, crash reporting or Google services.

### Updating: use one signing key

Android installs a new build over the old one only if the same key signed both.
Android Studio on your own computer keeps one key, so your own builds update
fine. GitHub's build machines make a new one each time: you would have to
uninstall first, and pair again. To avoid that, make a key once:

```sh
keytool -genkeypair -keystore lantern.keystore -alias lantern \
  -keyalg RSA -keysize 3072 -validity 10000 -dname CN=Lantern
base64 -w0 lantern.keystore
```

In the repository, under *Settings > Secrets and variables > Actions*, add
`LANTERN_KEYSTORE_BASE64` (the long text) and `LANTERN_KEYSTORE_PASSWORD` (the
password you chose). Keep the file somewhere safe and out of the repository. To
sign your own builds with it too, set `LANTERN_KEYSTORE` to its path and
`LANTERN_KEYSTORE_PASSWORD` to the password.

## Try the gateway without a phone

`deploy/fake-phone.sh` stands in for the phone, run on the desktop itself. In
one terminal run `lantern-gateway pair --text`, and copy the address and token
from the text under the QR code. In another:

```sh
deploy/fake-phone.sh pair 192.168.1.20 THE_TOKEN     # then say y in the first
deploy/fake-phone.sh ask 192.168.1.20 "What is 17*23?" off
lantern-gateway revoke "fake phone"                  # when you are done
```

It keeps its key in an ordinary file and doesn't check the gateway's
certificate, so it is only for trying things out. The app will do neither.

## Check your llama-server (worth doing once)

The gateway asks Qwen4 for a level with a top-level `reasoning_effort`, and
Inkling through `chat_template_kwargs`. Some llama.cpp builds ignore the first.
With Qwen4 running:

```sh
curl -s http://127.0.0.1:8080/v1/chat/completions -H 'Content-Type: application/json' \
  -d '{"messages":[{"role":"user","content":"What is 17*23?"}],"reasoning_effort":"off"}'
```

The answer should have no `reasoning_content`. If it has some, your build
ignores the field: please say so.

## Troubleshooting

| What you see | What to do |
|---|---|
| `pair` says the gateway isn't running | `systemctl --user status lantern-gateway`, then `journalctl --user -u lantern-gateway` |
| `Couldn't find this computer's address` | add `--listen 192.168.x.y` to `ExecStart` in the service file |
| The phone can't reach the desktop | same Wi-Fi? `sudo ufw status`; some routers keep Wi-Fi devices apart ("client isolation") |
| It stopped working after a restart of the router | the desktop's address changed: restart the service and give it a fixed address |
| `cabal` says `root.json does not have enough signatures` | use `deploy/build.sh`, not `cabal` by itself |
| `no_model`, or *No model is running* | start `~/bin/qwen4` or `~/bin/inkling` |
| *Can't reach your desktop* | the rows about the phone above; also check the app's permissions in the phone's settings |
| *No longer accepts this phone* | it was revoked: unpair in the app and pair again |
| *Too long for the model* | start a new chat, or give llama-server a bigger context (`-c`) |
| *The connection was lost* | tap **Retry** |
| No microphone button or **Read aloud** | run `deploy/speech.sh`, then **Check connection** |
| Speech fails | `journalctl --user -u lantern-gateway` says why |
| The camera won't read the code | make the terminal window bigger or its text smaller, and hold the phone square to it |
| `adb install` says `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | signed with another key: `adb uninstall io.github.tdfb.lantern`, install, pair again |

## For the app (and for the curious)

All requests need a client certificate. Unpaired phones may use only the first two.

| Request | Answer |
|---|---|
| `POST /pair` `{"token", "name"}` | 202 claimed, 403 refused |
| `GET /pair/status` | 200 paired, 202 waiting for you, 403 refused |
| `GET /lantern/models` | names, levels and default level |
| `GET /v1/models` | as llama-server gives it |
| `GET /lantern/speech` | whether it can hear, and the languages it can speak |
| `POST /lantern/transcribe` | a WAV in, `{"text"}` out; `?language=en` or `pt` |
| `POST /lantern/speak` `{"text"}` | a WAV |
| `POST /v1/chat/completions` | as llama-server gives it, streamed. Add `"lantern_level"` to pick a level |

Errors are `{"error": code}`: `no_model` (502), `level_not_offered` (409, the
model changed), `not_paired` (403).

Cancelling closes the connection, and llama-server stops at the next piece of
text it tries to send.

## Tests

```sh
cabal --config-file=deploy/cabal.config test all
```

Those use stand-ins for Whisper and Piper. To try the real ones, set
`LANTERN_SPEECH_DATA=~/.local/share` for the test below.

The app's connection to the gateway is tested on an ordinary computer against a
real gateway (leave `LANTERN_GATEWAY` out to skip those):

```sh
cd android
LANTERN_GATEWAY=~/.local/bin/lantern-gateway ./gradlew :core:test
```

Its screens, camera and key store have no tests: they need a phone.

GPL-3.0, like Hermit.
