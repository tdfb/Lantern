#!/bin/sh
# Build the gateway and put it in ~/.local/bin. Fetches Haskell libraries from
# Hackage, as it was on the date written in cabal.project (index-state).
set -eu
cd "$(dirname "$0")/.."
cabal --config-file=deploy/cabal.config update
cabal --config-file=deploy/cabal.config install exe:lantern-gateway \
  --installdir="$HOME/.local/bin" --install-method=copy --overwrite-policy=always
