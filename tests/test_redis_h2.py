"""Local HTTP/2 integration test; no external Redis or production data."""
import os
from pathlib import Path
import shutil
import socket
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import unittest

try:
    import fakeredis
    import httpx
    import redis
    import hypercorn
    import h2
except ImportError:
    fakeredis = None

ROOT = Path(__file__).resolve().parents[1]
CODE = 'integration-only-test-code'


@unittest.skipUnless(fakeredis is not None and shutil.which('openssl'), 'requires fakeredis[lua], httpx[http2], Hypercorn and OpenSSL')
class TestRedisHttp2(unittest.TestCase):
    def test_authenticated_wake_and_http1_fallback(self):
        with tempfile.TemporaryDirectory() as tmp:
            pair = Path(tmp) / 'tls'
            subprocess.run(['bash', 'backend/make-selfsigned.sh', '127.0.0.1', str(pair)], cwd=ROOT,
                           check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            cert, key = pair / 'fullchain.pem', pair / 'privkey.pem'
            self.run_server(cert, key)

    def run_server(self, cert, key):
        fake = fakeredis.TcpFakeServer(('127.0.0.1', 0), server_type='redis')
        threading.Thread(target=fake.serve_forever, daemon=True).start()
        self.addCleanup(fake.server_close)
        self.addCleanup(fake.shutdown)
        host, redis_port = fake.server_address
        r = redis.Redis(host=host, port=redis_port)
        self.addCleanup(r.close)
        with socket.socket() as s:
            s.bind(('127.0.0.1', 0))
            port = s.getsockname()[1]
        env = dict(os.environ, REDIS_URL=f'redis://127.0.0.1:{redis_port}/0',
                   NOTIFY_READ_CODE=CODE, REDIS_QUEUE='test-h2')
        env.pop('REDIS_CLOCK_KEY', None)
        args = [sys.executable, '-m', 'backend.redis_h2', '--port', str(port),
                '--tls-cert', str(cert), '--tls-key', str(key)]
        server = subprocess.Popen(args, cwd=ROOT, env=env)

        def stop():
            if server.poll() is None:
                server.terminate()
                try:
                    server.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    server.kill()
                    server.wait()

        self.addCleanup(stop)
        for _ in range(80):
            self.assertIsNone(server.poll(), 'backend exited during startup')
            try:
                with socket.create_connection(('127.0.0.1', port), 0.1):
                    break
            except OSError:
                time.sleep(.05)
        else:
            self.fail('backend did not start')
        verify = ssl.create_default_context(cafile=str(cert))
        url = f'https://127.0.0.1:{port}'
        header = {'X-Access-Code': CODE}
        events = '/api/v1/events'
        messages = '/api/v1/messages'

        with httpx.Client(base_url=url, http2=True, verify=verify, timeout=7, trust_env=False) as c:
            self.assertEqual(c.get(events).status_code, 401)
            dup = [('X-Access-Code', CODE), ('X-Access-Code', CODE)]
            self.assertEqual(c.get(messages, headers=dup).status_code, 401)
            with c.stream('GET', events, headers=header) as stream:
                self.assertEqual((stream.http_version, stream.status_code), ('HTTP/2', 200))
                lines = stream.iter_lines()
                self.assertEqual([next(lines) for _ in range(3)], ['event: ready', 'data: 1', ''])
                r.rpush('test-h2', '**测试通知**')
                self.assertEqual([next(lines) for _ in range(3)], ['event: ready', 'data: 1', ''])
                self.assertEqual(r.llen('test-h2'), 1)
                got = c.get(messages, headers=header)
                self.assertEqual(got.json()['messages'][0]['body'], '**测试通知**')
                self.assertEqual(r.llen('test-h2'), 0)
            r.rpush('test-h2', 'offline')
            with c.stream('GET', events, headers=header) as stream:
                self.assertEqual(next(stream.iter_lines()), 'event: ready')
                self.assertEqual(c.get(messages, headers=header).json()['messages'][0]['body'], 'offline')
        with httpx.Client(base_url=url, http2=False, verify=verify, timeout=7, trust_env=False) as c:
            self.assertEqual(c.get(events, headers=header).status_code, 505)
            self.assertEqual(c.get(messages, headers=header).status_code, 200)


if __name__ == '__main__':
    unittest.main()
