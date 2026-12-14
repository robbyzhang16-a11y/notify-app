"""Redis List consumer for the Android Notify App. One item per authorized GET."""
from __future__ import annotations

import argparse
from dataclasses import dataclass, field
from datetime import datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import hmac
import ipaddress
import json
import os
import re
import ssl
import sys
from urllib.parse import parse_qs, quote, urlsplit

import redis
from redis.backoff import NoBackoff
from redis.retry import Retry

PATH = '/api/v1/messages'
EPOCH = datetime(1970, 1, 1, tzinfo=timezone.utc)
MAX_BODY = 65536
TIMESTAMP = re.compile(r'\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,6})?Z', re.ASCII)

# Redis executes the inspection, shared timestamp allocation, and LPOP without
# another client interleaving a command. No blocking read and no retry of LPOP.
TAKE_ONE = """
local value = redis.call('LINDEX', KEYS[1], 0)
if not value then return {0} end
if string.len(value) > tonumber(ARGV[2]) then return {2} end
local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000000 + tonumber(t[2])
local last = tonumber(redis.call('GET', KEYS[2]) or '0')
local after = tonumber(ARGV[1])
if after > math.max(now, last) + 60000000 then return {3} end
local timestamp = string.format('%.0f', math.max(now, last + 1, after + 1))
redis.call('SET', KEYS[2], timestamp)
return {1, redis.call('LPOP', KEYS[1]), timestamp}
"""

@dataclass(frozen=True)
class Config:
    redis_url: str = field(repr=False)
    queue: str
    clock_key: str
    access_code: str = field(repr=False)

    @classmethod
    def from_env(cls):
        url = redis_url_from_env()
        queue = os.environ.get('REDIS_QUEUE', 'notify:messages')
        clock_key = os.environ.get('REDIS_CLOCK_KEY', f'{queue}:last_created_us')
        access_code = os.environ.get('NOTIFY_READ_CODE', '')
        if (not re.fullmatch(r'[!-~]{16,256}', access_code)):
            raise ValueError('NOTIFY_READ_CODE must contain 16 to 256 printable ASCII characters without spaces')
        if not queue or not clock_key or queue == clock_key:
            raise ValueError('REDIS_QUEUE and REDIS_CLOCK_KEY must be nonempty and distinct')
        try:
            u = urlsplit(url)
            valid_port = u.port is None or 1 <= u.port <= 65535
        except ValueError:
            raise ValueError('REDIS_URL must contain a valid host and port') from None
        if u.scheme not in ('redis', 'rediss') or not u.hostname or not valid_port:
            raise ValueError('REDIS_URL must be a redis:// or rediss:// URL')
        # redis-py query parameters can override timeouts/retries and TLS settings.
        if u.query or u.fragment:
            raise ValueError('REDIS_URL must not contain query parameters or a fragment')
        return cls(url, queue, clock_key, access_code)


def redis_url_from_env() -> str:
    explicit = os.environ.get('REDIS_URL', '').strip()
    if explicit:
        return explicit
    host = os.environ.get('TA_REDIS_HOST', '').strip() or '127.0.0.1'
    if ':' in host:
        try:
            host = f"[{ipaddress.IPv6Address(host.removeprefix('[').removesuffix(']'))}]"
        except ValueError:
            raise ValueError('TA_REDIS_HOST must be a host name or IP, without a port or scheme') from None
    elif not re.fullmatch(r'[A-Za-z0-9_.-]+', host):
        raise ValueError('TA_REDIS_HOST must be a host name or IP, without a port or scheme')
    try:
        port = int(os.environ.get('TA_REDIS_PORT', '').strip() or '6379')
        database = int(os.environ.get('TA_REDIS_DB', '').strip() or '0')
    except ValueError:
        raise ValueError('TA_REDIS_PORT and TA_REDIS_DB must be integers') from None
    if not 1 <= port <= 65535 or database < 0:
        raise ValueError('TA_REDIS_PORT must be 1–65535 and TA_REDIS_DB must be non-negative')
    password = os.environ.get('TA_REDIS_PASSWORD', '')
    auth = f":{quote(password, safe='')}@" if password else ''
    return f'redis://{auth}{host}:{port}/{database}'


def parse_after(value: str) -> int:
    if not TIMESTAMP.fullmatch(value):
        raise ValueError('invalid UTC timestamp')
    delta = datetime.fromisoformat(value[:-1] + '+00:00') - EPOCH
    return (delta.days * 86400 + delta.seconds) * 1_000_000 + delta.microseconds


class RedisQueue:
    def __init__(self, config: Config):
        self.config = config
        self.client = redis.Redis.from_url(
            config.redis_url, decode_responses=False,
            socket_connect_timeout=2, socket_timeout=3,
            max_connections=32, retry=Retry(NoBackoff(), 0),
        )

    def take_one(self, after: int):
        result = self.client.eval(
            TAKE_ONE, 2, self.config.queue, self.config.clock_key, after, MAX_BODY
        )
        status = result[0]
        if status != 1:
            return status, None
        body = result[1].decode('utf-8')
        created_at = (EPOCH + timedelta(microseconds=int(result[2]))).isoformat(
            timespec='microseconds'
        ).replace('+00:00', 'Z')
        return 1, {'body': body, 'createdAt': created_at}

    def close(self):
        self.client.close()


class Server(ThreadingHTTPServer):
    # Avoid unlimited HTTP threads when a client opens many slow connections.
    def __init__(self, address, handler):
        from threading import BoundedSemaphore
        self.slots = BoundedSemaphore(32)
        super().__init__(address, handler)

    def process_request(self, request, address):
        if not self.slots.acquire(blocking=False):
            try:
                request.settimeout(0.5)
                request.sendall(b'HTTP/1.0 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n')
            except OSError:
                pass
            self.shutdown_request(request)
            return
        try:
            super().process_request(request, address)
        except BaseException:
            self.slots.release()
            raise

    def handle_error(self, request, address):
        error = sys.exc_info()[1]
        if (isinstance(error, ssl.SSLError)
                and getattr(error, 'reason', None) == 'SSLV3_ALERT_CERTIFICATE_UNKNOWN'):
            # The peer rejected the server certificate and closed this connection.
            return
        super().handle_error(request, address)

    def process_request_thread(self, request, address):
        try:
            request.settimeout(8)
            super().process_request_thread(request, address)
        finally:
            self.slots.release()


def make_server(address, queue: RedisQueue):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *_):
            # Do not log request paths, access codes, or the notification body.
            pass

        def reply(self, code, payload):
            data = json.dumps(payload, ensure_ascii=False).encode('utf-8')
            self.send_response(code)
            self.send_header('Content-Type', 'application/json; charset=utf-8')
            self.send_header('Cache-Control', 'no-store')
            self.send_header('Content-Length', str(len(data)))
            self.end_headers()
            try:
                self.wfile.write(data)
            except (OSError, TimeoutError):
                pass

        def do_GET(self):
            target = urlsplit(self.path)
            if target.path != PATH:
                return self.reply(404, {'error': 'not found'})
            provided = self.headers.get_all('X-Access-Code', [])
            if len(provided) != 1 or not hmac.compare_digest(
                provided[0].encode('iso-8859-1'), queue.config.access_code.encode('ascii')
            ):
                return self.reply(401, {'error': 'invalid access code'})
            try:
                q = parse_qs(target.query, keep_blank_values=True, max_num_fields=8)
                if any(len(values) != 1 for values in q.values()):
                    raise ValueError()
                if not 1 <= int(q.get('limit', ['1'])[0]) <= 100:
                    raise ValueError()
                after = parse_after(q['after'][0]) if 'after' in q else 0
            except (ValueError, OverflowError):
                return self.reply(400, {'error': 'invalid after or limit'})
            try:
                status, message = queue.take_one(after)
            except redis.RedisError:
                return self.reply(503, {'error': 'notification queue unavailable'})
            except UnicodeError:
                return self.reply(502, {'error': 'popped message was not valid UTF-8'})
            if status == 2:
                return self.reply(502, {'error': 'queue head exceeds 64 KiB'})
            if status == 3:
                return self.reply(409, {'error': 'after timestamp is too far ahead of Redis time'})
            # False even when Redis has more entries: fetch one per configured poll.
            return self.reply(200, {'messages': [message] if message is not None else [], 'hasMore': False})

        def do_HEAD(self):
            self.send_response(405)
            self.send_header('Allow', 'GET')
            self.end_headers()

    return Server(address, Handler)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', default=os.getenv('NOTIFY_HOST', '127.0.0.1'))
    parser.add_argument('--port', type=int, default=os.getenv('NOTIFY_PORT', '8765'))
    parser.add_argument('--tls-cert', default=os.getenv('NOTIFY_TLS_CERT'))
    parser.add_argument('--tls-key', default=os.getenv('NOTIFY_TLS_KEY'))
    args = parser.parse_args()
    if bool(args.tls_cert) != bool(args.tls_key):
        parser.error('set both --tls-cert and --tls-key')
    if not args.tls_cert and args.host not in ('127.0.0.1', 'localhost'):
        parser.error('plain HTTP is allowed only on loopback, e.g. behind an HTTPS reverse proxy')
    try:
        config = Config.from_env()
    except ValueError as error:
        parser.error(str(error))
    queue = RedisQueue(config)
    try:
        with make_server((args.host, args.port), queue) as server:
            scheme = 'http'
            if args.tls_cert:
                tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
                tls.minimum_version = ssl.TLSVersion.TLSv1_2
                tls.load_cert_chain(args.tls_cert, args.tls_key)
                server.socket = tls.wrap_socket(server.socket, server_side=True, do_handshake_on_connect=False)
                scheme = 'https'
            print(f'Notify Redis API listening on {scheme}://{args.host}:{args.port}', flush=True)
            server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        queue.close()


if __name__ == '__main__':
    main()
