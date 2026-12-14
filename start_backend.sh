#!/usr/bin/env bash
# Start the Redis notification API over HTTPS; generate PEM locally on first run.
set -euo pipefail
umask 077

root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
host="${NOTIFY_HOST:-0.0.0.0}"
port="${NOTIFY_PORT:-9000}"
ip="${SERVER_IP:-}"
module=backend.redis_server
cert_dir="${NOTIFY_CERT_DIR:-$HOME/notify-tls}"

usage() {
  cat <<'HELP'
Usage: ./start_backend.sh [--ip SERVER_IP] [--port 9000] [--host 0.0.0.0] [--cert-dir DIR] [--http2]

The first run requires --ip (or SERVER_IP) if no PEM pair is present.
Afterwards fullchain.pem and privkey.pem are reused. Existing files are never overwritten.
Defaults: listen on 0.0.0.0:9000, certificate directory ~/notify-tls.
Pass --http2 to enable HTTP/2 real-time events and retain the old pull API.
Export NOTIFY_READ_CODE and your Redis environment variables before starting.
HELP
}
fail() { printf '%s\n' "$*" >&2; exit 2; }

while (($#)); do
  case "$1" in
    --http2) module=backend.redis_h2; shift ;;
    --help|-h) usage; exit 0 ;;
    --ip|--port|--host|--cert-dir)
      (($# >= 2)) || fail "Missing value for $1"
      [[ -n "$2" && "$2" != --* ]] || fail "Missing value for $1"
      case "$1" in
        --ip) ip="$2" ;;
        --port) port="$2" ;;
        --host) host="$2" ;;
        --cert-dir) cert_dir="$2" ;;
      esac
      shift 2 ;;
    *) fail "Unknown argument: $1 (try --help)" ;;
  esac
done

[[ "$port" =~ ^[0-9]{1,5}$ ]] && (( 10#$port >= 1 && 10#$port <= 65535 )) ||
  fail "Port must be between 1 and 65535"
port=$((10#$port))
if [[ -z "${NOTIFY_READ_CODE:-}" ]]; then
  fail "Export NOTIFY_READ_CODE before starting (use the same value in the App)."
fi
python=python3
if [[ -x "$root/.venv/bin/python" ]]; then python="$root/.venv/bin/python"; fi
"$python" -c 'import redis' >/dev/null 2>&1 ||
  fail "Install redis-py first: $python -m pip install -r backend/requirements-redis.txt"
[[ "$cert_dir" = /* ]] || cert_dir="$PWD/$cert_dir"
cert="$cert_dir/fullchain.pem"
key="$cert_dir/privkey.pem"

if [[ -e "$cert" || -L "$cert" || -e "$key" || -L "$key" ]]; then
  [[ -f "$cert" && -r "$cert" && -s "$cert" && -f "$key" && -r "$key" && -s "$key" ]] ||
    fail "Incomplete PEM pair in $cert_dir; restore both files or choose a new --cert-dir."
  if command -v openssl >/dev/null; then
    openssl x509 -in "$cert" -noout -checkend 0 >/dev/null ||
      fail "The certificate is invalid or expired. Choose a new --cert-dir and provide --ip."
    if [[ -n "$ip" ]]; then
      check="$(openssl x509 -in "$cert" -noout -checkip "$ip")"
      # OpenSSL versions differ in the exit status for a checkip mismatch.
      [[ "$check" == *'does match certificate'* ]] ||
        fail "The existing certificate does not match $ip. Choose a new --cert-dir."
    fi
  fi
else
  [[ -n "$ip" ]] || fail "No PEM pair in $cert_dir. First run: $0 --ip YOUR_LINUX_IP --port $port"
  bash "$root/backend/make-selfsigned.sh" "$ip" "$cert_dir"
fi

cd -- "$root"
if [[ "$module" = backend.redis_h2 ]]; then
  "$python" -c 'import hypercorn' >/dev/null 2>&1 ||
    fail "Install Hypercorn: $python -m pip install -r backend/requirements-redis.txt"
fi
exec "$python" -m "$module" --host "$host" --port "$port" --tls-cert "$cert" --tls-key "$key"
