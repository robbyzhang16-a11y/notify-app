import concurrent.futures
import json
import os
import threading
import unittest
from unittest.mock import patch
from urllib.error import HTTPError
from urllib.parse import urlencode, unquote, urlsplit
from urllib.request import Request, urlopen
from uuid import uuid4

from backend.redis_server import Config, RedisQueue, make_server


class RedisConfigTest(unittest.TestCase):
    access = {'NOTIFY_READ_CODE': 'test-access-code-01'}

    def test_ta_variables_and_escape_password(self):
        values = dict(self.access, TA_REDIS_HOST='::1', TA_REDIS_PORT='6380',
                      TA_REDIS_PASSWORD='p@ss:/# word', TA_REDIS_DB='3')
        with patch.dict(os.environ, values, clear=True):
            config = Config.from_env()
        parsed = urlsplit(config.redis_url)
        self.assertEqual((parsed.hostname, parsed.port, parsed.path), ('::1', 6380, '/3'))
        self.assertEqual(unquote(parsed.password), values['TA_REDIS_PASSWORD'])
        self.assertNotIn('test-access', repr(config))
        self.assertNotIn('6380', repr(config))

    def test_explicit_url_takes_priority(self):
        with patch.dict(os.environ, dict(self.access, REDIS_URL='redis://redis.local:6397/7',
                                        TA_REDIS_PORT='invalid'), clear=True):
            self.assertEqual(Config.from_env().redis_url, 'redis://redis.local:6397/7')

    def test_defaults_and_invalid_port(self):
        with patch.dict(os.environ, self.access, clear=True):
            self.assertEqual(Config.from_env().redis_url, 'redis://127.0.0.1:6379/0')
        with patch.dict(os.environ, dict(self.access, TA_REDIS_PORT='65536'), clear=True):
            with self.assertRaisesRegex(ValueError, 'TA_REDIS_PORT'):
                Config.from_env()


@unittest.skipUnless(os.getenv('NOTIFY_TEST_REDIS_URL'), 'requires isolated Redis test URL')
class RedisHttpTest(unittest.TestCase):
    def setUp(self):
        key = f'notify-test:{uuid4().hex}'
        self.config = Config(os.environ['NOTIFY_TEST_REDIS_URL'], key, f'{key}:clock', 'test-access-code-01')
        self.queue = RedisQueue(self.config)
        self.db = self.queue.client
        self.server = make_server(('127.0.0.1', 0), self.queue)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.url = f'http://127.0.0.1:{self.server.server_port}/api/v1/messages'

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=3)
        self.db.delete(self.config.queue, self.config.clock_key)
        self.queue.close()

    def call(self, code=None, **query):
        qs = '?' + urlencode(query) if query else ''
        req = Request(self.url + qs, headers={'X-Access-Code': self.config.access_code if code is None else code})
        try:
            with urlopen(req, timeout=6) as response:
                self.assertEqual('no-store', response.headers['Cache-Control'])
                return response.status, json.load(response)
        except HTTPError as error:
            with error:
                return error.code, json.load(error)

    def test_fifo_and_empty_even_when_app_requests_limit_50(self):
        self.db.rpush(self.config.queue, '**第一条**', '第二条')
        status, data = self.call(limit=50)
        self.assertEqual(status, 200)
        one = data['messages'][0]
        self.assertEqual(set(one), {'body', 'createdAt'})
        self.assertEqual(one['body'], '**第一条**')
        self.assertFalse(data['hasMore'])
        self.assertEqual(self.db.llen(self.config.queue), 1)
        two = self.call(after=one['createdAt'])[1]['messages'][0]
        self.assertEqual(two['body'], '第二条')
        self.assertGreater(two['createdAt'], one['createdAt'])
        self.assertEqual(self.call(), (200, {'messages': [], 'hasMore': False}))

    def test_invalid_request_does_not_consume(self):
        self.db.rpush(self.config.queue, 'preserved')
        self.assertEqual(self.call(code='bad')[0], 401)
        self.assertEqual(self.call(limit=0)[0], 400)
        self.assertEqual(self.call(after='not-a-date')[0], 400)
        self.assertEqual(self.call(after='2099-01-01T00:00:00Z')[0], 409)
        self.assertEqual(self.db.llen(self.config.queue), 1)

    def test_concurrent_polls_return_distinct_entries(self):
        self.db.rpush(self.config.queue, *(f'message {i}' for i in range(24)))
        with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
            results = list(pool.map(lambda _: self.call(), range(24)))
        self.assertTrue(all(s == 200 for s, _ in results))
        records = [j['messages'][0] for _, j in results]
        self.assertEqual(len({m['createdAt'] for m in records}), 24)
        self.assertEqual([m['body'] for m in sorted(records, key=lambda m: m['createdAt'])],
                         [f'message {i}' for i in range(24)])
        self.assertEqual(self.db.llen(self.config.queue), 0)

    def test_wrong_type_and_oversize(self):
        self.db.set(self.config.queue, 'not-a-list')
        self.assertEqual(self.call()[0], 503)
        self.db.delete(self.config.queue)
        self.db.rpush(self.config.queue, 'x' * 65537)
        self.assertEqual(self.call()[0], 502)
        self.assertEqual(self.db.llen(self.config.queue), 1)


if __name__ == '__main__':
    unittest.main()
