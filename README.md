# Lantern

Use the model running on your desktop from your Android phone, on your own
network, with no cloud in between. A sibling of
[Hermit](https://github.com/tdfb/Hermit).

**So far only the desktop gateway is here.** The Android app comes next.

```
phone  --TLS 1.3, both sides prove a key-->  lantern-gateway :8443
                                             lantern-gateway  -->  llama-server 127.0.0.1:8080
```

llama-server stays on 127.0.0.1 and is not changed, so Hermit and Continue keep
working.

## Set up the gateway (Ubuntu 24.04)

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

About `deploy/cabal.config`: Ubuntu's `cabal` is too old to trust Hackage's
current signing keys. The file names them, for this project only, without
touching your own `cabal` settings. Compare them with
[the key holders' list](https://github.com/haskell-infra/hackage-root-keys).

## Pair, list, revoke

```sh
lantern-gateway pair          # QR code, good for five minutes
lantern-gateway devices       # who is paired
lantern-gateway revoke NAME   # or the code shown by "devices"
```

`pair` asks you to say yes, after showing a code that your phone should show
too. Revoking takes effect at once.

## Try it before the app exists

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
| `cabal` can't find a version of `base` | the versions in `cabal.project.freeze` are for Ubuntu's GHC 9.4.7; with another GHC, delete that file |
| `no_model` | start `~/bin/qwen4` or `~/bin/inkling` |

## For the app (and for the curious)

All requests need a client certificate. Unpaired phones may use only the first two.

| Request | Answer |
|---|---|
| `POST /pair` `{"token", "name"}` | 202 claimed, 403 refused |
| `GET /pair/status` | 200 paired, 202 waiting for you, 403 refused |
| `GET /lantern/models` | names, levels and default level |
| `GET /v1/models` | as llama-server gives it |
| `POST /v1/chat/completions` | as llama-server gives it, streamed. Add `"lantern_level"` to pick a level |

Errors are `{"error": code}`: `no_model` (502), `level_not_offered` (409, the
model changed), `not_paired` (403).

Cancelling closes the connection, and llama-server stops at the next piece of
text it tries to send.

## Tests

```sh
cabal --config-file=deploy/cabal.config test all
```

GPL-3.0, like Hermit.
