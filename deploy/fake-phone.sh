#!/bin/sh
# Stand in for the phone, to try the gateway before the app exists. Run it on the
# desktop itself: unlike the app, it does not check the gateway's certificate.
#   deploy/fake-phone.sh pair ADDRESS TOKEN
#   deploy/fake-phone.sh ask ADDRESS "a question" [level]
set -eu
if [ $# -lt 3 ]; then
  sed -n '2,5s/^# \{0,1\}//p' "$0" >&2
  exit 1
fi
umask 077
dir=$HOME/.cache/lantern-fake-phone
mkdir -p "$dir"
[ -f "$dir/key.pem" ] || openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 \
  -nodes -days 30 -subj /CN=fake-phone -keyout "$dir/key.pem" -out "$dir/cert.pem" 2>/dev/null

address=$2
send() {
  path=$1
  shift
  curl -sS -N -k --noproxy "$address" --cert "$dir/cert.pem" --key "$dir/key.pem" \
    "https://$address:8443$path" "$@"
  echo
}

case $1 in
  pair)
    code=$(openssl x509 -in "$dir/cert.pem" -outform DER | sha256sum | cut -c1-12 |
      tr a-f A-F | sed 's/..../&-/g; s/-$//')
    echo "This phone's code: $code"
    send /pair -d "{\"token\":\"$3\",\"name\":\"fake phone\"}"
    ;;
  ask)
    body=$(python3 -I -c 'import json, sys
ask = {"messages": [{"role": "user", "content": sys.argv[1]}], "stream": True}
if sys.argv[2]:
    ask["lantern_level"] = sys.argv[2]
print(json.dumps(ask))' "$3" "${4:-}")
    send /v1/chat/completions -H 'Content-Type: application/json' -d "$body"
    ;;
  *)
    echo "unknown command: $1" >&2
    exit 1
    ;;
esac
