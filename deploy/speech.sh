#!/bin/sh
# Speech for Lantern and Hermit: Whisper (hearing you) and Piper (talking back),
# in English and Brazilian Portuguese, in ~/.local/share/local-speech. Both run
# on this computer, only while they are used, and nothing is sent anywhere.
#
#   deploy/speech.sh          a small speech model, 190 MB (quick)
#   deploy/speech.sh large    a larger one, 575 MB (more accurate, slower)
#
# Downloads about 600 MB (1 GB with "large"), each file checked against the
# checksum written here.
set -eu

dir="${XDG_DATA_HOME:-$HOME/.local/share}/local-speech"
whisper_tag=v1.9.6
whisper_commit=96ec4d9823e9d0211944172da35f9f29134af990
piper_version=1.9.3
hub=https://huggingface.co
models=$hub/ggerganov/whisper.cpp/resolve/5359861c739e955e79d9a303bcbc70fb988958b1
voices=$hub/rhasspy/piper-voices/resolve/8d2c956a41f53fda9e69322732b123196795ab29

case "${1:-small}" in
  small) model=ggml-small-q5_1.bin
         model_sum=ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb ;;
  large) model=ggml-large-v3-turbo-q5_0.bin
         model_sum=394221709cd5ad1f40c46e6031ca61bce88931e6e088c188294c6d5a55ffa7e2 ;;
  *) echo "usage: $0 [small|large]" >&2; exit 1 ;;
esac

mkdir -p "$dir/bin" "$dir/models" "$dir/voices"

# get FILE URL SHA256
get() {
  if [ -f "$1" ] && echo "$3  $1" | sha256sum -c --status; then
    return
  fi
  echo "Downloading ${2##*/}"
  curl -fL --proto '=https' --tlsv1.2 --retry 4 --retry-delay 15 --progress-bar -o "$1.part" "$2"
  if ! echo "$3  $1.part" | sha256sum -c --status; then
    echo "${2##*/} is not the file expected: deleted" >&2
    rm -f "$1.part"
    exit 1
  fi
  mv "$1.part" "$1"
}

# Whisper: Ubuntu 26.04 has it; older releases build it
if ! command -v whisper-cli >/dev/null && [ ! -x "$dir/bin/whisper-cli" ]; then
  if apt-cache show whisper.cpp >/dev/null 2>&1; then
    sudo apt-get install -y whisper.cpp
  else
    for need in git cmake g++; do
      command -v $need >/dev/null || { echo "first: sudo apt install git cmake g++" >&2; exit 1; }
    done
    work=$(mktemp -d)
    git clone --depth 1 --branch $whisper_tag https://github.com/ggml-org/whisper.cpp "$work/src"
    if [ "$(git -C "$work/src" rev-parse HEAD)" != "$whisper_commit" ]; then
      echo "whisper.cpp $whisper_tag is not the commit expected" >&2
      exit 1
    fi
    cmake -S "$work/src" -B "$work/build" -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF
    cmake --build "$work/build" -j "$(nproc)" --target whisper-cli
    cp "$work/build/bin/whisper-cli" "$dir/bin/"
    rm -rf "$work"
  fi
fi

# Piper, in its own Python environment
if [ "$("$dir/venv/bin/piper" --version 2>/dev/null || true)" != "piper $piper_version" ]; then
  python3 -c 'import ensurepip' 2>/dev/null ||
    { echo "first: sudo apt install python3-venv" >&2; exit 1; }
  python3 -m venv "$dir/venv"
  "$dir/venv/bin/pip" install --quiet "piper-tts==$piper_version"
fi

get "$dir/models/$model" "$models/$model" "$model_sum"
ln -sfn "models/$model" "$dir/whisper.bin"

get "$dir/voices/en.onnx" "$voices/en/en_US/ljspeech/medium/en_US-ljspeech-medium.onnx" \
  6f52a751e2349abe7a76735eb09dc1875298c77ea2342ffd2fef79ff81b87f22
get "$dir/voices/en.onnx.json" "$voices/en/en_US/ljspeech/medium/en_US-ljspeech-medium.onnx.json" \
  141d612cc0a95ed7efc1ca936b845c2364967f2e9217c5dbfcf69fc4d6c65860
get "$dir/voices/pt.onnx" "$voices/pt/pt_BR/faber/medium/pt_BR-faber-medium.onnx" \
  75e913eb463db0b6ac7ddf68d3e4c9ac19ace36dc3b710a81039b448352b8ffc
get "$dir/voices/pt.onnx.json" "$voices/pt/pt_BR/faber/medium/pt_BR-faber-medium.onnx.json" \
  6b6801319e5a70aa4d75c63343515f55d1cd671ecd1ac511586bc16216812261

echo "Speech is ready in $dir"
