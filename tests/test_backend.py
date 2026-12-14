import concurrent.futures
from datetime import datetime, timedelta, timezone
import json
import tempfile
import threading
import unittest
from pathlib import Path
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import Request, urlopen
from backend import server

class Api(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory()
        self.db=str(Path(self.tmp.name)/'test.sqlite')
        self.http=server.make_server(('127.0.0.1',0),self.db,'read-test','write-test')
        self.thread=threading.Thread(target=self.http.serve_forever,daemon=True)
        self.thread.start()
        self.url=f'http://127.0.0.1:{self.http.server_port}'+server.PATH
    def tearDown(self):
        self.http.shutdown()
        self.http.server_close()
        self.thread.join()
        self.tmp.cleanup()
    def call(self,code='read-test',body=None,**query):
        req=Request(self.url+('?' + urlencode(query) if query else ''),headers={'X-Access-Code':code,'Content-Type':'application/json'},
            data=json.dumps(body,ensure_ascii=False).encode() if body is not None else None)
        try:
            with urlopen(req,timeout=4) as res:return res.status,json.load(res)
        except HTTPError as err:
            with err:return err.code,json.load(err)
    def test_codes_are_separate(self):
        self.assertEqual(self.call('no')[0],401)
        self.assertEqual(self.call('write-test')[0],401)
        self.assertEqual(self.call(body={'body':'hello'})[0],401)
    def test_markdown_and_empty_poll(self):
        md='# 通知\n\n**更新**\n- 列表'
        code,m=self.call('write-test',{'body':md})
        self.assertEqual(code,201)
        self.assertEqual(m.keys(),{'body','createdAt'})
        self.assertEqual(self.call()[1],{'messages':[m],'hasMore':False})
        self.assertEqual(self.call(after=m['createdAt'])[1],{'messages':[],'hasMore':False})
    def test_invalid(self):
        self.assertEqual(self.call(after='false')[0],400)
        self.assertEqual(self.call(limit='101')[0],400)
        self.assertEqual(self.call('write-test',{'body':' '})[0],400)
        self.assertEqual(self.call('write-test',{'body':'a'*65537})[0],413)
    def test_same_time_concurrent_pagination(self):
        t=datetime(2026,1,1,tzinfo=timezone.utc)
        with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
            assigned=list(pool.map(lambda i:server.put(self.db,str(i),lambda:t),range(32)))
        seen=[]
        after={}
        while True:
            status,p=self.call(limit=3,**after)
            self.assertEqual(status,200);seen.extend(p['messages'])
            if not p['hasMore']:break
            after={'after':seen[-1]['createdAt']}
        self.assertEqual(seen,sorted(assigned,key=lambda m:m['createdAt']))
        self.assertEqual(len({m['createdAt'] for m in seen}),32)
        a=server.put(self.db,'clock went backwards',lambda:t-timedelta(days=1))
        self.assertGreater(a['createdAt'],seen[-1]['createdAt'])

if __name__=='__main__':unittest.main()
