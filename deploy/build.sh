#!/bin/sh
# Build the gateway and put it in ~/.local/bin. Fetches Haskell libraries from
# Hackage, at the versions written down in cabal.project.freeze.
set -eu
cd "$(dirname "$0")/.."
cabal --config-file=deploy/cabal.config update
cabal --config-file=deploy/cabal.config install exe:lantern-gateway \
  --installdir="$HOME/.local/bin" --install-method=copy --overwrite-policy=always
