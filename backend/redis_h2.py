"""HTTP/2 HTTPS server for Notify App, with an SSE wake-up stream."""
import argparse
import asyncio
import json
import os

from hypercorn.asyncio import serve
from hypercorn.config import Config as HyperConfig
import redis

from .redis_server import Config, PATH, RedisQueue, authorized, read_messages

EVENTS = '/api/v1/events'


class App:
    def __init__(self, queue):
        self.queue = queue
        self.streams = 0

    async def __call__(self, scope, receive, send):
        if scope['type'] == 'lifespan':
            while True:
                event = await receive()
                if event['type'] == 'lifespan.startup':
                    await send({'type': 'lifespan.startup.complete'})
                elif event['type'] == 'lifespan.shutdown':
                    await send({'type': 'lifespan.shutdown.complete'})
                    return
        if scope['type'] != 'http':
            return

        async def reply(status, payload):
            body = json.dumps(payload, ensure_ascii=False).encode('utf-8')
            headers = [(b'content-type', b'application/json; charset=utf-8'), (b'cache-control', b'no-store')]
            if status == 405:
                headers.append((b'allow', b'GET'))
            await send({'type': 'http.response.start', 'status': status, 'headers': headers})
            await send({'type': 'http.response.body', 'body': body})

        path = scope['path']
        if path not in (PATH, EVENTS):
            return await reply(404, {'error': 'not found'})
        if scope['method'] != 'GET':
            return await reply(405, {'error': 'method not allowed'})
        provided = [v for k, v in scope['headers'] if k.lower() == b'x-access-code']
        if not authorized(self.queue, provided):
            return await reply(401, {'error': 'invalid access code'})
        if path == PATH:
            try:
                query = scope['query_string'].decode('ascii')
            except UnicodeDecodeError:
                return await reply(400, {'error': 'invalid query'})
            return await reply(*(await asyncio.to_thread(read_messages, self.queue, query, provided)))
        if scope['http_version'] != '2':
            return await reply(505, {'error': 'the event stream requires HTTP/2'})
        if self.streams >= 8:
            return await reply(503, {'error': 'too many open event streams'})
        self.streams += 1
        try:
            await self.stream(receive, send)
        finally:
            self.streams -= 1

    async def stream(self, receive, send):
        async def wait_disconnect():
            while (await receive())['type'] != 'http.disconnect':
                pass

        async def chunk(body):
            await send({'type': 'http.response.body', 'body': body, 'more_body': True})

        disconnect = asyncio.create_task(wait_disconnect())
        try:
            await send({'type': 'http.response.start', 'status': 200, 'headers': [
                (b'content-type', b'text/event-stream; charset=utf-8'),
                (b'cache-control', b'no-store, no-transform'), (b'x-accel-buffering', b'no'),
            ]})
            await chunk(b'event: ready\ndata: 1\n\n')
            loop = asyncio.get_running_loop()
            heartbeat = loop.time() + 20
            while not disconnect.done():
                try:
                    pending = await asyncio.to_thread(self.queue.client.llen, self.queue.config.queue)
                except redis.RedisError:
                    await chunk(b'event: unavailable\ndata: 1\n\n')
                    break
                if pending:
                    # Only a wake-up. The authenticated HTTP GET remains the sole consumer.
                    await chunk(b'event: ready\ndata: 1\n\n')
                if loop.time() >= heartbeat:
                    await chunk(b': heartbeat\n\n')
                    heartbeat = loop.time() + 20
                await asyncio.wait({disconnect}, timeout=1)
            if not disconnect.done():
                await send({'type': 'http.response.body', 'body': b''})
        finally:
            disconnect.cancel()
            await asyncio.gather(disconnect, return_exceptions=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', default=os.getenv('NOTIFY_HOST', '127.0.0.1'))
    parser.add_argument('--port', type=int, default=os.getenv('NOTIFY_PORT', '8765'))
    parser.add_argument('--tls-cert', default=os.getenv('NOTIFY_TLS_CERT'))
    parser.add_argument('--tls-key', default=os.getenv('NOTIFY_TLS_KEY'))
    args = parser.parse_args()
    if not args.tls_cert or not args.tls_key:
        parser.error('HTTP/2 requires --tls-cert and --tls-key')
    if not 1 <= args.port <= 65535:
        parser.error('port must be between 1 and 65535')
    try:
        queue = RedisQueue(Config.from_env())
    except ValueError as error:
        parser.error(str(error))
    cfg = HyperConfig()
    host = f'[{args.host}]' if ':' in args.host and not args.host.startswith('[') else args.host
    cfg.bind = [f'{host}:{args.port}']
    cfg.certfile = args.tls_cert
    cfg.keyfile = args.tls_key
    cfg.alpn_protocols = ['h2', 'http/1.1']
    cfg.accesslog = None
    cfg.h2_max_concurrent_streams = 16
    try:
        asyncio.run(serve(App(queue), cfg))
    except KeyboardInterrupt:
        pass
    finally:
        queue.close()


if __name__ == '__main__':
    main()
