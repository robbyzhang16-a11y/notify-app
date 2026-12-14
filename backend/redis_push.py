"""Append one UTF-8 Markdown message to the Notify App Redis queue."""
import argparse
import os
import sys
from urllib.parse import urlsplit

import redis
from redis.backoff import NoBackoff
from redis.retry import Retry

from .redis_server import MAX_BODY, redis_url_from_env


def main():
    parser = argparse.ArgumentParser(description='Append one Markdown notification to Redis.')
    parser.add_argument('message', nargs='?', help='Markdown text; omit to read from stdin')
    parser.add_argument('-f', '--file', help='read Markdown from this UTF-8 file')
    args = parser.parse_args()
    if args.file is not None and args.message is not None:
        parser.error('provide either a message or --file, not both')
    try:
        if args.file is not None:
            with open(args.file, 'rb') as source:
                body = source.read(MAX_BODY + 1)
        elif args.message is not None:
            body = args.message.encode('utf-8')
        elif not sys.stdin.isatty():
            body = sys.stdin.buffer.read(MAX_BODY + 1)
        else:
            parser.error('provide Markdown text, --file, or piped input')
        if len(body) > MAX_BODY:
            parser.error('the message exceeds 64 KiB')
        if not body.decode('utf-8').strip():
            parser.error('the message is empty')
    except UnicodeError:
        parser.error('the message must be UTF-8')
    except OSError:
        parser.error('could not read the message')

    queue = os.environ.get('REDIS_QUEUE', 'notify:messages')
    clock = os.environ.get('REDIS_CLOCK_KEY', f'{queue}:last_created_us')
    if not queue or not clock or queue == clock:
        parser.error('REDIS_QUEUE and REDIS_CLOCK_KEY must be nonempty and distinct')
    try:
        url = redis_url_from_env()
        parsed = urlsplit(url)
        if (parsed.scheme not in ('redis', 'rediss') or not parsed.hostname
                or parsed.port == 0 or parsed.query or parsed.fragment):
            raise ValueError
        with redis.Redis.from_url(
            url, socket_connect_timeout=2, socket_timeout=3, retry=Retry(NoBackoff(), 0),
        ) as client:
            length = client.rpush(queue, body)
    except ValueError:
        parser.error('invalid Redis configuration; check REDIS_URL or TA_REDIS_*')
    except redis.RedisError:
        print(
            'Redis write not confirmed. Check connection, credentials, and queue; '
            'on timeout, check before retrying to avoid duplicates.',
            file=sys.stderr,
        )
        return 1
    print(f'Queued one message. Queue length at write: {length}')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
