"""Verify that only the expected peer certificate alert is silenced."""
import socketserver
import ssl
import unittest
from unittest.mock import patch

from backend.redis_server import Server


class TLSLoggingTest(unittest.TestCase):
    def test_only_peer_certificate_unknown_alert_is_silenced(self):
        server = Server.__new__(Server)
        request = object()
        address = ('127.0.0.1', 12345)
        cases = (
            (ssl.SSLError('certificate unknown'), 'SSLV3_ALERT_CERTIFICATE_UNKNOWN', False),
            (ssl.SSLError('unknown CA'), 'TLSV1_ALERT_UNKNOWN_CA', True),
            (ssl.SSLError('other TLS error'), None, True),
            (RuntimeError('unrelated error'), None, True),
        )
        for error, reason, should_log in cases:
            with self.subTest(error=error, reason=reason):
                if reason is not None:
                    error.reason = reason
                with patch.object(socketserver.BaseServer, 'handle_error') as parent:
                    try:
                        raise error
                    except Exception:
                        server.handle_error(request, address)
                    if should_log:
                        parent.assert_called_once_with(request, address)
                    else:
                        parent.assert_not_called()


if __name__ == '__main__':
    unittest.main()
