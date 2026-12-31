#!/bin/sh
# Let only your own network reach the gateway. Give one or more subnets:
#   deploy/ufw.sh 192.168.1.0/24
# Add your VPN's subnet the same way later.
set -eu
if [ $# -eq 0 ]; then
  echo "usage: $0 SUBNET..." >&2
  echo "Networks this computer is on:" >&2
  ip -4 route show scope link | awk '{print "  " $1 "  (" $3 ")"}' >&2
  exit 1
fi
for net in "$@"; do
  sudo ufw allow from "$net" to any port 8443 proto tcp comment 'Lantern gateway'
done
sudo ufw status verbose
