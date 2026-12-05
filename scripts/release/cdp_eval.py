#!/usr/bin/env python3
"""cdp_eval.py - poll a JavaScript expression in a page over the Chrome DevTools protocol (standard library only).

The ciRelease emulator smoke (scripts/release/emulator_smoke_ci.sh) forwards the WebView's DevTools socket of
com.xrero.office.ci to a local TCP port and asks the editor page, with scripts/release/editor_ready.js, whether the
blank document is open. The release workflow's "controls" job runs the same client against headless Chrome first
(scripts/release/test_cdp_eval.sh: one page that becomes ready, one that never does).

  python3 cdp_eval.py --port 9223 --expr-file editor_ready.js --until '^ready pages=[1-9]' --timeout 180

Every page target (optionally only those whose URL contains --url-contains) is asked once per --interval seconds.
Exit 0 as soon as one value matches --until, 1 at the timeout. Every new value is printed.
"""
import argparse
import base64
import json
import os
import re
import socket
import struct
import sys
import time
import urllib.request


def page_targets(port):
    last = None
    for path in ('/json/list', '/json'):
        try:
            with urllib.request.urlopen('http://127.0.0.1:%d%s' % (port, path), timeout=5) as r:
                return [t for t in json.loads(r.read().decode('utf-8'))
                        if t.get('type') == 'page' and t.get('webSocketDebuggerUrl')]
        except Exception as e:  # noqa: BLE001 - reported to the caller as "not reachable"
            last = e
    raise IOError('DevTools not reachable on port %d: %s' % (port, last))


class WebSocket:
    """The client side of RFC 6455, just enough for DevTools: masked text frames out, text frames in."""

    def __init__(self, url, timeout=10):
        m = re.match(r'^ws://([^/:]+)(?::(\d+))?(/.*)$', url)
        if not m:
            raise ValueError('not a ws:// URL: ' + url)
        host, port, path = m.group(1), int(m.group(2) or 80), m.group(3)
        self.sock = socket.create_connection((host, port), timeout=timeout)
        self.buf = b''
        key = base64.b64encode(os.urandom(16)).decode('ascii')
        self.sock.sendall(('GET %s HTTP/1.1\r\nHost: %s:%d\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n'
                           'Sec-WebSocket-Key: %s\r\nSec-WebSocket-Version: 13\r\n\r\n'
                           % (path, host, port, key)).encode('ascii'))
        while b'\r\n\r\n' not in self.buf:
            chunk = self.sock.recv(4096)
            if not chunk:
                raise IOError('websocket handshake: connection closed')
            self.buf += chunk
        head, self.buf = self.buf.split(b'\r\n\r\n', 1)
        status = head.split(b'\r\n', 1)[0].decode('latin-1')
        if ' 101 ' not in status + ' ':
            raise IOError('websocket handshake refused: ' + status)

    def _read(self, n):
        while len(self.buf) < n:
            chunk = self.sock.recv(65536)
            if not chunk:
                raise IOError('websocket closed')
            self.buf += chunk
        out, self.buf = self.buf[:n], self.buf[n:]
        return out

    def _frame(self, opcode, data):
        head = bytearray([0x80 | opcode])
        n = len(data)
        if n < 126:
            head.append(0x80 | n)
        elif n < 65536:
            head.append(0x80 | 126)
            head += struct.pack('>H', n)
        else:
            head.append(0x80 | 127)
            head += struct.pack('>Q', n)
        mask = os.urandom(4)
        self.sock.sendall(bytes(head) + mask + bytes(b ^ mask[i % 4] for i, b in enumerate(data)))

    def send(self, text):
        self._frame(0x1, text.encode('utf-8'))

    def recv(self):
        message = b''
        while True:
            b0, b1 = self._read(2)
            opcode, n = b0 & 0x0F, b1 & 0x7F
            if n == 126:
                n = struct.unpack('>H', self._read(2))[0]
            elif n == 127:
                n = struct.unpack('>Q', self._read(8))[0]
            mask = self._read(4) if b1 & 0x80 else None
            payload = self._read(n)
            if mask:
                payload = bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
            if opcode == 0x8:
                raise IOError('websocket closed by the page')
            if opcode == 0x9:
                self._frame(0xA, payload)
                continue
            if opcode == 0xA:
                continue
            message += payload
            if b0 & 0x80:
                return message.decode('utf-8')

    def close(self):
        try:
            self.sock.close()
        except OSError:
            pass


def evaluate(ws_url, expression, msg_id=1):
    ws = WebSocket(ws_url)
    try:
        ws.send(json.dumps({'id': msg_id, 'method': 'Runtime.evaluate',
                            'params': {'expression': expression, 'returnByValue': True}}))
        while True:
            m = json.loads(ws.recv())
            if m.get('id') != msg_id:
                continue                              # an event, not our answer
            if 'error' in m:
                return 'protocol error: %s' % m['error'].get('message')
            r = m.get('result', {})
            if 'exceptionDetails' in r:
                d = r['exceptionDetails']
                return 'exception: %s' % ((d.get('exception') or {}).get('description') or d.get('text'))
            return str((r.get('result') or {}).get('value'))
    finally:
        ws.close()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--port', type=int, required=True)
    g = ap.add_mutually_exclusive_group(required=True)
    g.add_argument('--expr')
    g.add_argument('--expr-file')
    ap.add_argument('--until', required=True, help='regex the value must match (re.search)')
    ap.add_argument('--timeout', type=float, default=180)
    ap.add_argument('--interval', type=float, default=2)
    ap.add_argument('--url-contains', default='')
    a = ap.parse_args()
    expression = a.expr if a.expr is not None else open(a.expr_file, encoding='utf-8').read()
    until = re.compile(a.until)

    t0 = time.time()
    last = None
    while True:
        values = []
        try:
            pages = [t for t in page_targets(a.port) if a.url_contains in t.get('url', '')]
            if not pages:
                values.append('no page target yet')
            for t in pages:
                try:
                    v = evaluate(t['webSocketDebuggerUrl'], expression)
                except Exception as e:  # noqa: BLE001
                    v = 'page not reachable: %s' % e
                values.append(v)
                if until.search(v):
                    print('[%6.1f s] %s  <- %s' % (time.time() - t0, v, t.get('url', '')[:160]))
                    print('CDP: MATCH %s' % a.until)
                    return 0
        except Exception as e:  # noqa: BLE001
            values.append('not reachable: %s' % e)
        shown = ' | '.join(values)
        if shown != last:
            print('[%6.1f s] %s' % (time.time() - t0, shown))
            sys.stdout.flush()
            last = shown
        if time.time() - t0 > a.timeout:
            print('CDP: TIMEOUT after %.0f s, last value: %s' % (a.timeout, shown))
            return 1
        time.sleep(a.interval)


if __name__ == '__main__':
    sys.exit(main())
