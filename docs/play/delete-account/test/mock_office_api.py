#!/usr/bin/env python3
"""LOCAL TEST ONLY: serves the built draft pages (../out) like nginx would, plus a MOCK of the two account endpoints,
so the delete page can be tested end to end without touching xrero.com (no production account is created or deleted).

The mock follows the real controller (`xrero_office_accounts`, `api_login` and `api_delete` as installed by
server/office_delete_endpoint.py in the iOS repo):
  POST /office/api/login  {email, password} -> 200 {ok, token, name} | 401 "Invalid email or password."
                                             | 403 {disabled: true} | 429 after 5 failures from one client
  POST /office/api/delete {token, password} -> 401 "Invalid or expired token." | 200 {ok, deleted} when the user no
                                             longer exists | 403 "Wrong password." | 200 {ok, deleted}
Every answer also sets a `session_id` cookie (Odoo does), so the test can prove the page never sends it back.
It sends the Content-Security-Policy proposed for nginx (../nginx/office-delete-account.locations.conf) on the pages.

GET /__log returns every API request seen (path, body keys, whether a Cookie or Referer header came with it).
GET /__reset restores the accounts and clears the log. GET /__offline?on=1 makes the API drop the connection.

Run: python test/mock_office_api.py [port]     (default 8771; binds 127.0.0.1 only)
"""
import http.server
import json
import os
import secrets
import sys
import threading

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, '..', 'out')
NGINX = os.path.join(HERE, '..', 'nginx', 'office-delete-account.locations.conf')

ROUTES = {
    '/office/delete-account': 'pages/en/office/delete-account.html',
    '/office/delete-account/': 'pages/en/office/delete-account.html',
    '/ar/office/delete-account': 'pages/ar/office/delete-account.html',
    '/ar/office/delete-account/': 'pages/ar/office/delete-account.html',
}


def csp_from_nginx():
    """The CSP the nginx draft sets, read from the draft file itself (one source of truth)."""
    for line in open(NGINX, encoding='utf-8'):
        line = line.strip()
        if line.startswith('add_header Content-Security-Policy'):
            return line.split('"', 2)[1]
    raise SystemExit('no CSP line in ' + NGINX)


CSP = csp_from_nginx()
LOCK = threading.Lock()
STATE = {}


def reset():
    with LOCK:
        STATE.clear()
        STATE.update({
            'users': {   # made-up local test accounts (example.test is a reserved test domain)
                'tester@example.test': {'uid': 1, 'name': 'Test User', 'password': 'local-test-1', 'status': 'active'},
                'arabic@example.test': {'uid': 2, 'name': 'مستخدم تجريبي', 'password': 'local-test-2', 'status': 'active'},
                'off@example.test': {'uid': 3, 'name': 'Disabled', 'password': 'local-test-3', 'status': 'disabled'},
            },
            'tokens': {},
            'fails': {},
            'log': [],
            'offline': False,
        })


reset()


class H(http.server.BaseHTTPRequestHandler):
    server_version = 'mock-office-api'

    def log_message(self, fmt, *args):
        sys.stderr.write('%s %s\n' % (self.command, self.path))

    def send(self, code, body, ctype='application/json', extra=()):
        data = body if isinstance(body, bytes) else json.dumps(body, ensure_ascii=False).encode('utf-8')
        self.send_response(code)
        self.send_header('Content-Type', ctype)
        self.send_header('Content-Length', str(len(data)))
        for k, v in extra:
            self.send_header(k, v)
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        path = self.path.split('?', 1)[0]
        if path == '/__log':
            with LOCK:
                return self.send(200, STATE['log'])
        if path == '/__reset':
            reset()
            return self.send(200, {'ok': True})
        if path == '/__offline':
            with LOCK:
                STATE['offline'] = 'on=1' in self.path
            return self.send(200, {'offline': STATE['offline']})
        if path in ROUTES:
            data = open(os.path.join(OUT, ROUTES[path]), 'rb').read()
            return self.send(200, data, 'text/html; charset=utf-8', (
                ('Content-Security-Policy', CSP), ('Referrer-Policy', 'no-referrer'),
                ('Cache-Control', 'public, max-age=300'), ('X-Content-Type-Options', 'nosniff')))
        if path.startswith('/xs2/js/office-delete-account.') and path.endswith('.js'):
            f = os.path.join(OUT, path.lstrip('/'))
            if os.path.isfile(f):
                return self.send(200, open(f, 'rb').read(), 'application/javascript; charset=utf-8')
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
            if STATE['offline']:
                self.close_connection = True
                self.connection.shutdown(2)
                return
        sid = ('Set-Cookie', 'session_id=%s; Path=/; HttpOnly; SameSite=Lax' % secrets.token_hex(8))
        client = self.client_address[0]
        if path == '/office/api/login':
            with LOCK:
                if STATE['fails'].get(client, 0) >= 5:
                    return self.send(429, {'ok': False, 'error': 'Too many attempts.'}, extra=(sid,))
                u = STATE['users'].get(str(body.get('email', '')).strip().lower())
                if not u or u['password'] != body.get('password'):
                    STATE['fails'][client] = STATE['fails'].get(client, 0) + 1
                    return self.send(401, {'ok': False, 'error': 'Invalid email or password.'}, extra=(sid,))
                if u['status'] != 'active':
                    return self.send(403, {'ok': False, 'error': 'This account is disabled.', 'disabled': True},
                                     extra=(sid,))
                tok = 'mock.%d.%s' % (u['uid'], secrets.token_hex(12))
                STATE['tokens'][tok] = u['uid']
                return self.send(200, {'ok': True, 'token': tok, 'name': u['name']}, extra=(sid,))
        if path == '/office/api/delete':
            with LOCK:
                uid = STATE['tokens'].get(body.get('token'))
                if uid is None:
                    return self.send(401, {'ok': False, 'error': 'Invalid or expired token.'}, extra=(sid,))
                email = next((e for e, u in STATE['users'].items() if u['uid'] == uid), None)
                if email is None:
                    return self.send(200, {'ok': True, 'deleted': True}, extra=(sid,))
                if STATE['users'][email]['password'] != (body.get('password') or ''):
                    return self.send(403, {'ok': False, 'error': 'Wrong password.'}, extra=(sid,))
                del STATE['users'][email]
                return self.send(200, {'ok': True, 'deleted': True}, extra=(sid,))
        return self.send(404, {'ok': False})


def main():
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 8771
    srv = http.server.ThreadingHTTPServer(('127.0.0.1', port), H)
    print('mock on http://127.0.0.1:%d/office/delete-account  (CSP: %s)' % (port, CSP), flush=True)
    srv.serve_forever()


if __name__ == '__main__':
    main()
