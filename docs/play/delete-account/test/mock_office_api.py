#!/usr/bin/env python3
"""LOCAL TEST ONLY: serves the built draft pages (../out) like nginx would, plus a MOCK of the two account endpoints,
so the delete page can be tested end to end without touching xrero.com (no production account is created or deleted).

The mock answers exactly like the real controller (module xrero_office_accounts, `api_login` as in its source and
`api_delete` as installed by server/office_delete_endpoint.py in the iOS repo), checked against the live server on
5 Dec 2026 with made-up values only (see ../DELETE-ACCOUNT-PAGE.md section 4):
  POST /office/api/login  {email, password} -> 200 {"ok": true, "token": ..., "name": ...}
                                             | 401 {"ok": false, "error": "Invalid email or password."}
                                             | 403 {"ok": false, "error": "Account disabled."}
  POST /office/api/delete {token, password} -> 401 {"ok": false, "error": "Invalid or expired token."}
                                             | 200 {"ok": true, "deleted": true} when the account no longer exists
                                             | 403 {"ok": false, "error": "Wrong password."}
                                             | 200 {"ok": true, "deleted": true}
Same body format as Odoo's json.dumps (", " and ": "), Content-Type application/json, Access-Control-Allow-Origin *,
and a `session_id` cookie on every answer (Odoo sets one), so the test can prove the page never sends or keeps it.
The email is matched lower-cased and trimmed, as `_norm_email` does. The real controller has no rate limit of its own:
an nginx `limit_req` (optional, DELETE-ACCOUNT-PAGE.md section 1) answers 429 with an HTML body - /__ratelimit does that.

The pages are served WITHOUT any Content-Security-Policy header by default: the page carries its own <meta> CSP, and
the test proves it is enough. --header-csp adds the optional nginx header (../nginx/office-delete-account.locations.conf).

Test controls (GET):
  /__log                         every API request seen (path, body keys, Cookie / Referer / Origin / Content-Type)
  /__reset                       restore the accounts, clear the log and every switch
  /__offline?on=1|0              the API drops the connection (no answer at all)
  /__ratelimit?on=1|0            the API answers 429 with nginx's HTML page (limit_req_status 429)
  /__fail?code=502|0             the API answers that status with nginx's HTML page (Odoo down)
  /__revoke                      every issued token becomes invalid (as an expired or re-keyed token)
  /__setpw?email=..&pw=..        change an account's password (changed on another device between the two steps)
  /__disable?email=..            disable an account
Assets: --assets DIR serves /xs2/img/* and /xs2/fonts/* from DIR (copies of the live files), so the page looks real.

Run: python test/mock_office_api.py [--port 8771] [--assets DIR] [--header-csp]     (binds 127.0.0.1 only)
"""
import argparse
import http.server
import json
import os
import secrets
import sys
import threading
import urllib.parse

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, '..', 'out')
NGINX = os.path.join(HERE, '..', 'nginx', 'office-delete-account.locations.conf')

ROUTES = {
    '/office/delete-account': 'pages/en/office/delete-account.html',
    '/office/delete-account/': 'pages/en/office/delete-account.html',
    '/ar/office/delete-account': 'pages/ar/office/delete-account.html',
    '/ar/office/delete-account/': 'pages/ar/office/delete-account.html',
}
CTYPES = {'.webp': 'image/webp', '.png': 'image/png', '.svg': 'image/svg+xml', '.woff2': 'font/woff2'}
NGINX_PAGE = ('<html>\r\n<head><title>%d %s</title></head>\r\n<body>\r\n<center><h1>%d %s</h1></center>\r\n'
              '<hr><center>nginx</center>\r\n</body>\r\n</html>\r\n')
REASONS = {429: 'Too Many Requests', 502: 'Bad Gateway', 503: 'Service Temporarily Unavailable',
           500: 'Internal Server Error', 504: 'Gateway Time-out'}
OPT = argparse.Namespace(assets=None, header_csp=False)


def csp_from_nginx():
    """The CSP of the optional nginx draft, read from the draft file itself (one source of truth)."""
    for line in open(NGINX, encoding='utf-8'):
        line = line.strip()
        if line.startswith('add_header Content-Security-Policy'):
            return line.split('"', 2)[1]
    raise SystemExit('no CSP line in ' + NGINX)


LOCK = threading.Lock()
STATE = {}


def reset():
    with LOCK:
        STATE.clear()
        STATE.update({
            'users': {   # made-up local test accounts (example.test is a reserved test domain)
                'tester@example.test': {'uid': 1, 'name': 'Test User', 'password': 'local-test-1', 'status': 'active'},
                'arabic@example.test': {'uid': 2, 'name': 'مستخدم تجريبي', 'password': 'local-test-2',
                                        'status': 'active'},
                'off@example.test': {'uid': 3, 'name': 'Disabled', 'password': 'local-test-3', 'status': 'disabled'},
                'second@example.test': {'uid': 4, 'name': 'Second User', 'password': 'local-test-4',
                                        'status': 'active'},
            },
            'tokens': {},
            'log': [],
            'offline': False,
            'ratelimit': False,
            'fail': 0,
        })


reset()


class H(http.server.BaseHTTPRequestHandler):
    server_version = 'nginx'
    protocol_version = 'HTTP/1.1'

    def log_message(self, fmt, *args):
        sys.stderr.write('%s %s\n' % (self.command, self.path))

    def send(self, code, body, ctype='application/json', extra=()):
        if isinstance(body, bytes):
            data = body
        elif isinstance(body, str):
            data = body.encode('utf-8')
        else:
            data = json.dumps(body).encode('utf-8')          # Odoo: json.dumps(data), default separators
        self.send_response(code)
        self.send_header('Content-Type', ctype)
        self.send_header('Content-Length', str(len(data)))
        for k, v in extra:
            self.send_header(k, v)
        self.end_headers()
        self.wfile.write(data)

    def api_headers(self):
        return (('Access-Control-Allow-Origin', '*'),
                ('Set-Cookie', 'session_id=%s; Max-Age=604800; HttpOnly; Path=/; SameSite=Lax' % secrets.token_hex(20)),
                ('Cache-Control', 'private, no-cache'))

    def do_GET(self):
        u = urllib.parse.urlsplit(self.path)
        path, q = u.path, dict(urllib.parse.parse_qsl(u.query))
        if path == '/__log':
            with LOCK:
                return self.send(200, STATE['log'])
        if path == '/__reset':
            reset()
            return self.send(200, {'ok': True})
        if path in ('/__offline', '/__ratelimit'):
            with LOCK:
                STATE[path[3:]] = q.get('on') == '1'
            return self.send(200, {path[3:]: q.get('on') == '1'})
        if path == '/__fail':
            with LOCK:
                STATE['fail'] = int(q.get('code') or 0)
            return self.send(200, {'fail': STATE['fail']})
        if path == '/__revoke':
            with LOCK:
                STATE['tokens'].clear()
            return self.send(200, {'revoked': True})
        if path == '/__setpw':
            with LOCK:
                STATE['users'][q['email']]['password'] = q['pw']
            return self.send(200, {'ok': True})
        if path == '/__disable':
            with LOCK:
                STATE['users'][q['email']]['status'] = 'disabled'
            return self.send(200, {'ok': True})
        if path in ROUTES:
            data = open(os.path.join(OUT, ROUTES[path]), 'rb').read()
            hdr = [('Referrer-Policy', 'strict-origin-when-cross-origin'), ('Cache-Control', 'public, max-age=300'),
                   ('X-Content-Type-Options', 'nosniff'), ('X-Frame-Options', 'SAMEORIGIN')]   # the server's own
            if OPT.header_csp:
                hdr.append(('Content-Security-Policy', csp_from_nginx()))
            return self.send(200, data, 'text/html; charset=utf-8', hdr)
        if path.startswith('/xs2/js/office-delete-account.') and path.endswith('.js'):
            f = os.path.join(OUT, path.lstrip('/'))
            if os.path.isfile(f):
                return self.send(200, open(f, 'rb').read(), 'application/javascript; charset=utf-8')
        if OPT.assets and (path.startswith('/xs2/img/') or path.startswith('/xs2/fonts/')):
            f = os.path.normpath(os.path.join(OPT.assets, path[len('/xs2/'):]))
            if f.startswith(os.path.normpath(OPT.assets)) and os.path.isfile(f):
                return self.send(200, open(f, 'rb').read(), CTYPES.get(os.path.splitext(f)[1], 'application/octet-stream'))
        return self.send(404, b'not found', 'text/plain')

    def do_POST(self):
        path = self.path.split('?', 1)[0]
        n = int(self.headers.get('Content-Length') or 0)
        raw = self.rfile.read(n) if n else b''
        try:
            body = json.loads(raw.decode('utf-8') or '{}')
        except ValueError:
            body = {}
        with LOCK:
            STATE['log'].append({'path': path, 'keys': sorted(body.keys()) if isinstance(body, dict) else [],
                                 'cookie': bool(self.headers.get('Cookie')),
                                 'referer': self.headers.get('Referer') or '',
                                 'origin': self.headers.get('Origin') or '',
                                 'ctype': self.headers.get('Content-Type') or ''})
            offline, ratelimit, fail = STATE['offline'], STATE['ratelimit'], STATE['fail']
        if offline:
            self.close_connection = True
            self.connection.shutdown(2)
            return
        if ratelimit or fail:
            code = 429 if ratelimit else fail
            return self.send(code, NGINX_PAGE % (code, REASONS.get(code, 'Error'), code, REASONS.get(code, 'Error')),
                             'text/html')
        extra = self.api_headers()
        if path == '/office/api/login':
            with LOCK:
                u = STATE['users'].get(str(body.get('email') or '').strip().lower())
                if not u or u['password'] != (body.get('password') or ''):
                    return self.send(401, {'ok': False, 'error': 'Invalid email or password.'}, extra=extra)
                if u['status'] != 'active':
                    return self.send(403, {'ok': False, 'error': 'Account disabled.'}, extra=extra)
                tok = 'mock.%d.%s' % (u['uid'], secrets.token_hex(12))
                STATE['tokens'][tok] = u['uid']
                return self.send(200, {'ok': True, 'token': tok, 'name': u['name']}, extra=extra)
        if path == '/office/api/delete':
            with LOCK:
                uid = STATE['tokens'].get(body.get('token'))
                if uid is None:
                    return self.send(401, {'ok': False, 'error': 'Invalid or expired token.'}, extra=extra)
                email = next((e for e, u in STATE['users'].items() if u['uid'] == uid), None)
                if email is None:
                    return self.send(200, {'ok': True, 'deleted': True}, extra=extra)
                if STATE['users'][email]['password'] != (body.get('password') or ''):
                    return self.send(403, {'ok': False, 'error': 'Wrong password.'}, extra=extra)
                del STATE['users'][email]
                return self.send(200, {'ok': True, 'deleted': True}, extra=extra)
        return self.send(404, {'ok': False})


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--port', type=int, default=8771)
    ap.add_argument('--assets', help='folder with img/ and fonts/ (copies of https://xrero.com/xs2/...)')
    ap.add_argument('--header-csp', action='store_true', help='also send the optional nginx CSP header')
    a = ap.parse_args()
    OPT.assets, OPT.header_csp = (os.path.abspath(a.assets) if a.assets else None), a.header_csp
    srv = http.server.ThreadingHTTPServer(('127.0.0.1', a.port), H)
    print('mock on http://127.0.0.1:%d/office/delete-account  (assets: %s, header CSP: %s)'
          % (a.port, OPT.assets or '-', OPT.header_csp), flush=True)
    srv.serve_forever()


if __name__ == '__main__':
    main()
