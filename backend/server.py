"""Small single-feed HTTPS-ready reference service, no third-party packages."""
import argparse
from contextlib import closing
from datetime import datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import hmac
import json
import os
import sqlite3
import ssl
from urllib.parse import parse_qs, urlsplit

PATH = '/api/v1/messages'
MAX_BODY = 65536

def canonical(dt):
    return dt.astimezone(timezone.utc).isoformat(timespec='microseconds').replace('+00:00', 'Z')

def parse_timestamp(value):
    dt = datetime.fromisoformat(value.replace('Z', '+00:00'))
    if dt.utcoffset() != timedelta(0):
        raise ValueError('after must be a UTC timestamp')
    return dt

def connect(path):
    return sqlite3.connect(path, timeout=10, isolation_level=None)

def init(path):
    with closing(connect(path)) as db:
        db.execute('PRAGMA journal_mode=WAL')
        db.execute('CREATE TABLE IF NOT EXISTS messages (created_at TEXT PRIMARY KEY, body TEXT NOT NULL) WITHOUT ROWID')

def put(path, body, clock=lambda: datetime.now(timezone.utc)):
    with closing(connect(path)) as db:
        db.execute('BEGIN IMMEDIATE')
        row = db.execute('SELECT created_at FROM messages ORDER BY created_at DESC LIMIT 1').fetchone()
        now = clock()
        if row:
            now = max(now, parse_timestamp(row[0]) + timedelta(microseconds=1))
        created = canonical(now)
        db.execute('INSERT INTO messages VALUES (?,?)', (created, body))
        db.commit()
    return dict(body=body, createdAt=created)

def read(path, after, limit):
    with closing(connect(path)) as db:
        rows = db.execute('SELECT created_at,body FROM messages WHERE created_at>? ORDER BY created_at LIMIT ?', (after,limit+1)).fetchall()
    return dict(messages=[dict(body=body, createdAt=at) for at,body in rows[:limit]], hasMore=len(rows)>limit)

def make_server(address, db_path, read_code, write_code):
    init(db_path)
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *_):
            return

        def reply(self, status, value):
            content = json.dumps(value, ensure_ascii=False).encode('utf-8')
            self.send_response(status)
            self.send_header('Content-Type', 'application/json; charset=utf-8')
            self.send_header('Cache-Control', 'no-store')
            self.send_header('Content-Length', str(len(content)))
            self.end_headers()
            self.wfile.write(content)

        def authorize(self, expected):
            offered = self.headers.get('X-Access-Code', '')
            try:
                ok = hmac.compare_digest(offered.encode('ascii'), expected.encode('ascii'))
            except UnicodeError:
                ok = False
            if not ok:
                self.reply(401, {'error':'invalid access code'})
            return ok

        def do_GET(self):
            u = urlsplit(self.path)
            if u.path != PATH:
                return self.reply(404, {'error':'not found'})
            if not self.authorize(read_code):
                return
            try:
                q = parse_qs(u.query, keep_blank_values=True, max_num_fields=8)
                if any(len(v) != 1 for v in q.values()):
                    raise ValueError()
                raw = q.get('after',[None])[0]
                after = canonical(parse_timestamp(raw)) if raw is not None else ''
                limit = int(q.get('limit',['50'])[0])
                if not 1 <= limit <= 100:
                    raise ValueError()
                self.reply(200, read(db_path, after, limit))
            except (ValueError, OverflowError, TypeError):
                self.reply(400, {'error':'invalid after or limit'})

        def do_POST(self):
            if urlsplit(self.path).path != PATH:
                return self.reply(404, {'error':'not found'})
            if not self.authorize(write_code):
                return
            try:
                size = int(self.headers.get('Content-Length','-1'))
                if size > 6 * MAX_BODY:
                    return self.reply(413, {'error':'message too large'})
                if size < 1:
                    raise ValueError()
                req = json.loads(self.rfile.read(size).decode('utf-8'))
                body = req.get('body') if isinstance(req, dict) else None
                if not isinstance(body,str) or not body.strip():
                    raise ValueError()
                if len(body.encode('utf-8')) > MAX_BODY:
                    return self.reply(413, {'error':'message too large'})
            except (ValueError, UnicodeError):
                return self.reply(400, {'error':'body must be a non-empty Markdown string'})
            self.reply(201, put(db_path, body))
    return ThreadingHTTPServer(address, Handler)

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--host',default='127.0.0.1')
    p.add_argument('--port',default=8765,type=int)
    p.add_argument('--db',default='notify.sqlite')
    p.add_argument('--tls-cert')
    p.add_argument('--tls-key')
    a=p.parse_args()
    read_code,write_code=os.getenv('NOTIFY_READ_CODE',''),os.getenv('NOTIFY_WRITE_CODE','')
    if any(len(c)<16 or any(not 33 <= ord(ch) <= 126 for ch in c) for c in (read_code,write_code)) or read_code==write_code:
        p.error('set different NOTIFY_READ_CODE and NOTIFY_WRITE_CODE, each at least 16 printable ASCII characters')
    if bool(a.tls_cert)!=bool(a.tls_key):
        p.error('set both TLS options')
    if not a.tls_cert and a.host not in ('127.0.0.1','localhost'):
        p.error('plain HTTP is allowed only on loopback behind a trusted HTTPS proxy')
    with make_server((a.host,a.port),a.db,read_code,write_code) as server:
        scheme='http'
        if a.tls_cert:
            tls=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            tls.minimum_version=ssl.TLSVersion.TLSv1_2
            tls.load_cert_chain(a.tls_cert,a.tls_key)
            server.socket=tls.wrap_socket(server.socket,server_side=True)
            scheme='https'
        print(f'Notify API listening on {scheme}://{a.host}:{a.port}',flush=True)
        server.serve_forever()

if __name__=='__main__':
    main()
