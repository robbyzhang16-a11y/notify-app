#!/usr/bin/env bash
set -euo pipefail
if [ "$#" -ne 2 ]; then
  printf 'Usage: bash backend/make-selfsigned.sh SERVER_IP NEW_DIRECTORY\n' >&2
  exit 2
fi
ip="$(python3 -c 'import ipaddress,sys; a=ipaddress.ip_address(sys.argv[1]); assert "%" not in str(a); print(a)' "$1")"
out="$2"
if [ -e "$out" ] || [ -L "$out" ]; then
  printf 'Use a new directory; existing certificate files will not be overwritten.\n' >&2
  exit 2
fi
umask 077
mkdir -- "$out"
openssl req -x509 -nodes -newkey rsa:2048 -sha256 -days 90 \
  -keyout "$out/privkey.pem" -out "$out/fullchain.pem" \
  -subj "/CN=$ip" -addext "subjectAltName=IP:$ip" \
  -addext 'extendedKeyUsage=serverAuth' -addext 'basicConstraints=critical,CA:FALSE'
openssl x509 -in "$out/fullchain.pem" -noout -checkip "$ip"
chmod 600 "$out/privkey.pem"
printf '\nCertificate: %s/fullchain.pem\nPrivate key: %s/privkey.pem\n' "$out" "$out"
