# Threat model

Lantern lets your phone use the model running on your desktop, over your own
network.

## What it protects against

- **Others on your Wi-Fi** reading or changing what passes: TLS 1.3 only.
- **A fake gateway:** the phone accepts only the certificate whose fingerprint
  was in the QR code.
- **Unpaired or revoked phones:** each side proves a key. Outside a pairing
  window an unknown phone can't even finish connecting.
- **A reused or old pairing code:** a token works once, for five minutes.
- **A photographed QR code:** pairing also needs your "yes" at the terminal,
  where you compare a short code with your phone.
- **llama-server's other endpoints:** a paired phone can list models and chat,
  nothing else.

## Speech

- Recordings and spoken replies pass only between the phone and the desktop,
  inside the same TLS connection, and are held in memory. The one file Whisper
  needs is written to your private in-memory folder and removed at once.
- Whisper and Piper are other people's programs reading data a paired phone
  sends. They get it as data, never as part of a command.
- The setup script downloads pinned versions and checks every model and voice
  against a checksum. Piper's own Python dependencies are not pinned that way.

## On the phone

- The key is made in the Android Keystore and can't be copied out, not even by
  the app. Uninstalling or unpairing deletes it.
- What the app remembers of your desktop (address, certificate fingerprint) is
  not secret, and is left out of Android's backups.
- Chats are held in memory only, for now. Whatever you copy goes to the
  phone's clipboard, where other apps may read it.
- Nothing a model writes can make the app connect anywhere: links are not
  tappable and images are not fetched.
- The app pairs only with an address on a private network, so a doctored QR code
  can't point it at a server on the internet.

## What it does not protect against

- A rooted or infected phone, or an unlocked one in someone else's hands.
- A compromised desktop. It sees every message, and holds the gateway's key.
- Other programs and users on the desktop: llama-server has no lock of its own
  on 127.0.0.1.
- Someone on your network seeing *that* the two talk, how much and when, or
  jamming or flooding the connection.
- A flaw in the libraries this is built on (`tls`, `warp`, `crypton`).
