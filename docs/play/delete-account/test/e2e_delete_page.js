// End-to-end test of the DRAFT /office/delete-account pages against the LOCAL MOCK of the account API
// (test/mock_office_api.py, 127.0.0.1 only). Never runs against xrero.com: every request that is not 127.0.0.1 is
// aborted and counted as a failure.
//
//   node test/e2e_delete_page.js [--assets <site_redesign/live/xs2>] [--shots <dir>] [--port 8771]
//
// Real Chrome (the installed one) through the Playwright copy the site scripts already use; nothing is installed.
// Each case runs in EN and AR, at desktop width (1280) and phone width (375, touch). Writes test/e2e-results.json.
const path = require('path'), fs = require('fs'), cp = require('child_process'), http = require('http');
const { chromium } = require('C:/Users/Moustafa/Desktop/Xrero/Videos/xrero_film/node_modules/playwright');
const HERE = __dirname;
const arg = (k, d) => { const i = process.argv.indexOf(k); return i > 0 ? process.argv[i + 1] : d; };
const PORT = +arg('--port', 8771), PORT_CSP = PORT + 1;
const ASSETS = arg('--assets', 'C:/Users/Moustafa/Desktop/Xrero/digital ocean/site_redesign/live/xs2');
const SHOTS = arg('--shots', null);
if (SHOTS) fs.mkdirSync(SHOTS, { recursive: true });

// the page's own message texts, read from the script source (one source of truth)
const SRC = fs.readFileSync(path.join(HERE, '..', 'src', 'office-delete-account.js'), 'utf8');
function msgs(block) { const o = {}; for (const m of block.matchAll(/(\w+): '((?:[^'\\]|\\.)*)'/g)) o[m[1]] = m[2]; return o; }
const T = { ar: msgs(SRC.split('var T = ar ? {')[1].split('} : {')[0]), en: msgs(SRC.split('} : {')[1].split('};')[0]) };

function get(port, p) {
  return new Promise((res, rej) => http.get({ host: '127.0.0.1', port, path: p }, r => {
    let b = ''; r.on('data', c => b += c); r.on('end', () => { try { res(JSON.parse(b)); } catch (e) { res(b); } });
  }).on('error', rej));
}
async function startMock(port, extra) {
  const p = cp.spawn('python', ['-X', 'utf8', path.join(HERE, 'mock_office_api.py'), '--port', String(port), '--assets', ASSETS, ...extra],
    { stdio: ['ignore', 'pipe', 'pipe'] });
  p.stderr.on('data', () => {});
  for (let i = 0; i < 50; i++) { try { await get(port, '/__reset'); return p; } catch (e) { await new Promise(r => setTimeout(r, 200)); } }
  throw new Error('mock did not start on ' + port);
}

const results = [];
let fails = 0;
function check(ctx, name, ok, detail) {
  if (!ok) fails++;
  ctx.checks.push({ name, ok: !!ok, detail: ok ? undefined : detail });
}

async function openPage(browser, lang, size, port) {
  const vp = size === 'phone' ? { width: 375, height: 812 } : { width: 1280, height: 900 };
  const c = await browser.newContext({ viewport: vp, isMobile: size === 'phone', hasTouch: size === 'phone', deviceScaleFactor: 1 });
  const foreign = [], csp = [], errors = [];
  await c.route('**/*', r => { const u = r.request().url(); if (u.startsWith('http://127.0.0.1:' + port + '/') || u.startsWith('data:')) return r.continue(); foreign.push(u); return r.abort(); });
  const p = await c.newPage();
  await p.addInitScript(() => { window.__csp = []; document.addEventListener('securitypolicyviolation', e => window.__csp.push(e.violatedDirective + ' ' + e.blockedURI)); });
  p.on('console', m => { if (m.type() === 'error' && !/Failed to load resource: the server responded with a status of (401|403|429|502)/.test(m.text()) && !/net::ERR_(EMPTY_RESPONSE|CONNECTION)/.test(m.text())) errors.push(m.text()); });
  p.on('pageerror', e => errors.push(String(e)));
  const url = 'http://127.0.0.1:' + port + (lang === 'ar' ? '/ar' : '') + '/office/delete-account';
  await p.goto(url, { waitUntil: 'load' });
  return { c, p, foreign, csp, errors, url };
}
const vis = (p, id) => p.evaluate(id => { const e = document.getElementById(id); return !!e && !e.hidden && !!(e.offsetWidth || e.offsetHeight); }, id);
const msgText = p => p.$eval('#xd-msg', e => e.textContent);
async function submit(p, email, pw) {
  await p.fill('#xd-email', email); await p.fill('#xd-pass', pw);
  await p.click('#xd-go');
  await p.waitForFunction(() => document.getElementById('xd-msg').textContent || !document.getElementById('xd-s2').hidden, null, { timeout: 30000 });
}
async function waitMsgOrStep(p, step) {
  await p.waitForFunction(s => document.getElementById('xd-msg').textContent || !document.getElementById('xd-s' + s).hidden, step, { timeout: 30000 });
}

const ACCT = { en: { email: 'tester@example.test', pw: 'local-test-1', name: 'Test User' },
               ar: { email: 'arabic@example.test', pw: 'local-test-2', name: 'مستخدم تجريبي' } };

const CASES = [
  ['bad email (no API call)', async (k, lang) => {
    await submit(k.p, 'not-an-email', 'x'); return { msg: 'badEmail', calls: 0 }; }],
  ['empty password (no API call)', async (k, lang) => {
    await submit(k.p, ACCT[lang].email, ''); return { msg: 'noPassword', calls: 0 }; }],
  ['wrong password -> 401', async (k, lang) => {
    await submit(k.p, ACCT[lang].email, 'wrong-password'); return { msg: 'mismatch', calls: 1 }; }],
  ['unknown email -> 401', async (k, lang) => {
    await submit(k.p, 'nobody@example.test', 'local-test-1'); return { msg: 'mismatch', calls: 1 }; }],
  ['disabled account -> 403', async (k, lang) => {
    await submit(k.p, 'off@example.test', 'local-test-3'); return { msg: 'disabled', calls: 1 }; }],
  ['rate limited login -> 429 (nginx HTML)', async (k, lang, port) => {
    await get(port, '/__ratelimit?on=1'); await submit(k.p, ACCT[lang].email, ACCT[lang].pw); return { msg: 'tooMany', calls: 1 }; }],
  ['server down -> 502 (nginx HTML)', async (k, lang, port) => {
    await get(port, '/__fail?code=502'); await submit(k.p, ACCT[lang].email, ACCT[lang].pw); return { msg: 'generic', calls: 1 }; }],
  ['no connection on login', async (k, lang, port) => {
    await get(port, '/__offline?on=1'); await submit(k.p, ACCT[lang].email, ACCT[lang].pw); return { msg: 'network', calls: 1 }; }],
  ['success: sign in, confirm, deleted', async (k, lang, port, ctx) => {
    const a = ACCT[lang];
    await submit(k.p, '  ' + a.email.toUpperCase() + ' ', a.pw);
    check(ctx, 'step 2 shown', await vis(k.p, 'xd-s2'));
    check(ctx, 'step 2 shows the email', (await k.p.$eval('#xd-who', e => e.textContent)) === a.email);
    check(ctx, 'step 2 shows the name', (await k.p.$eval('#xd-name', e => e.textContent)) === a.name);
    check(ctx, 'focus on the step-2 heading', (await k.p.evaluate(() => document.activeElement.id)) === 'xd-s2h');
    if (SHOTS) await k.p.screenshot({ path: path.join(SHOTS, `${lang}-${ctx.size}-step2.png`), fullPage: false });
    await k.p.click('#xd-del'); await waitMsgOrStep(k.p, 3);
    check(ctx, 'step 3 shown', await vis(k.p, 'xd-s3'));
    check(ctx, 'focus on the done heading', (await k.p.evaluate(() => document.activeElement.id)) === 'xd-s3h');
    check(ctx, 'password and email fields cleared', (await k.p.evaluate(() => document.getElementById('xd-pass').value + document.getElementById('xd-email').value)) === '');
    if (SHOTS) await k.p.screenshot({ path: path.join(SHOTS, `${lang}-${ctx.size}-step3.png`), fullPage: false });
    const st = await get(port, '/__log');
    check(ctx, 'the mock deleted the account', st.filter(x => x.path === '/office/api/delete').length === 1);
    return { msg: null, calls: 2 }; }],
  ['deleted account cannot sign in again', async (k, lang, port, ctx) => {
    const a = ACCT[lang];
    await submit(k.p, a.email, a.pw); await k.p.click('#xd-del'); await waitMsgOrStep(k.p, 3);
    await k.p.reload({ waitUntil: 'load' });
    await submit(k.p, a.email, a.pw); return { msg: 'mismatch', calls: 3 }; }],
  ['cancel keeps the account', async (k, lang, port, ctx) => {
    const a = ACCT[lang];
    await submit(k.p, a.email, a.pw); await k.p.click('#xd-cancel');
    check(ctx, 'back to step 1', await vis(k.p, 'xd-s1') && !(await vis(k.p, 'xd-s2')));
    check(ctx, 'password field emptied', (await k.p.$eval('#xd-pass', e => e.value)) === '');
    await submit(k.p, a.email, a.pw);
    check(ctx, 'the account still signs in', await vis(k.p, 'xd-s2'));
    return { msg: null, calls: 2 }; }],
  ['no connection on delete, then retry', async (k, lang, port, ctx) => {
    const a = ACCT[lang];
    await submit(k.p, a.email, a.pw); await get(port, '/__offline?on=1');
    await k.p.click('#xd-del'); await waitMsgOrStep(k.p, 3);
    check(ctx, 'message: deleteNetwork', (await msgText(k.p)) === T[lang].deleteNetwork, await msgText(k.p));
    check(ctx, 'still on step 2', await vis(k.p, 'xd-s2'));
    check(ctx, 'buttons usable again', !(await k.p.$eval('#xd-del', e => e.disabled)) && !(await k.p.$eval('#xd-cancel', e => e.disabled)));
    await get(port, '/__offline?on=0');
    await k.p.click('#xd-del'); await k.p.waitForFunction(() => !document.getElementById('xd-s3').hidden, null, { timeout: 30000 });
    check(ctx, 'retry deleted it', await vis(k.p, 'xd-s3'));
    // Chrome itself may resend a POST once when a kept-alive connection is closed with no answer (it did here), so
    // the dropped attempt can reach the server twice; harmless, because a repeated delete answers 200 again.
    const lg = await get(port, '/__log');
    check(ctx, '1 login, then the dropped delete (sent 1-2 times by the browser) and the retry',
      lg[0].path === '/office/api/login' && lg.filter(x => x.path === '/office/api/login').length === 1 &&
      lg.length >= 3 && lg.length <= 4, JSON.stringify(lg.map(x => x.path)));
    return { msg: null, calls: lg.length }; }],
  ['already deleted elsewhere (repeat after a lost answer) -> 200', async (k, lang, port, ctx, browser) => {
    const a = ACCT[lang];
    await submit(k.p, a.email, a.pw);
    const o = await openPage(browser, lang, ctx.size, port);       // a second tab deletes the same account first
    await submit(o.p, a.email, a.pw); await o.p.click('#xd-del'); await waitMsgOrStep(o.p, 3);
    await o.c.close();
    await k.p.click('#xd-del'); await waitMsgOrStep(k.p, 3);
    check(ctx, 'step 3 shown', await vis(k.p, 'xd-s3'));
    return { msg: null, calls: 4 }; }],
  ['sign-in expired before delete -> 401', async (k, lang, port, ctx) => {
    const a = ACCT[lang];
    await submit(k.p, a.email, a.pw); await get(port, '/__revoke');
    await k.p.click('#xd-del'); await waitMsgOrStep(k.p, 3);
    check(ctx, 'back to step 1', await vis(k.p, 'xd-s1'));
    check(ctx, 'focus on the email field', (await k.p.evaluate(() => document.activeElement.id)) === 'xd-email');
    return { msg: 'expired', calls: 2 }; }],
  ['password changed before delete -> 403', async (k, lang, port, ctx) => {
    const a = ACCT[lang];
    await submit(k.p, a.email, a.pw); await get(port, '/__setpw?email=' + encodeURIComponent(a.email) + '&pw=changed-elsewhere');
    await k.p.click('#xd-del'); await waitMsgOrStep(k.p, 3);
    check(ctx, 'back to step 1', await vis(k.p, 'xd-s1'));
    const st = await get(port, '/__log');
    check(ctx, 'nothing deleted', st.length === 2);
    return { msg: 'wrongPassword', calls: 2 }; }],
  ['rate limited delete -> 429, account kept', async (k, lang, port, ctx) => {
    const a = ACCT[lang];
    await submit(k.p, a.email, a.pw); await get(port, '/__ratelimit?on=1');
    await k.p.click('#xd-del'); await waitMsgOrStep(k.p, 3);
    check(ctx, 'still on step 2', await vis(k.p, 'xd-s2'));
    return { msg: 'tooMany', calls: 2 }; }],
];

(async () => {
  const mock = await startMock(PORT, []);
  const mockCsp = await startMock(PORT_CSP, ['--header-csp']);
  const browser = await chromium.launch({ executablePath: 'C:/Program Files/Google/Chrome/Application/chrome.exe' });
  try {
    for (const size of ['desktop', 'phone']) for (const lang of ['en', 'ar']) {
      // static layout checks once per language and size
      {
        await get(PORT, '/__reset');
        const k = await openPage(browser, lang, size, PORT);
        const ctx = { case: 'layout and page state', lang, size, checks: [] };
        const L = await k.p.evaluate(() => {
          const de = document.documentElement, q = s => document.querySelector(s);
          const h = id => { const e = document.getElementById(id); const r = e.getBoundingClientRect(); return [Math.round(r.width), Math.round(r.height)]; };
          return { lang: de.lang, dir: de.dir, scrollW: de.scrollWidth, clientW: de.clientWidth,
                   formShown: !document.getElementById('xd-form').hidden, nojsHidden: document.getElementById('xd-nojs').hidden,
                   emailDir: q('#xd-email').getAttribute('dir'), sizes: { email: h('xd-email'), pass: h('xd-pass'), go: h('xd-go') },
                   csp: (q('meta[http-equiv="Content-Security-Policy"]') || {}).content || '',
                   formMethod: q('#xd-form').getAttribute('method') };
        });
        check(ctx, 'lang/dir', L.lang === lang && L.dir === (lang === 'ar' ? 'rtl' : 'ltr'), L.lang + '/' + L.dir);
        check(ctx, 'no horizontal scroll', L.scrollW <= L.clientW, L.scrollW + ' > ' + L.clientW);
        check(ctx, 'form shown, no-JS note hidden (script ran)', L.formShown && L.nojsHidden);
        check(ctx, 'email field is LTR', L.emailDir === 'ltr');
        check(ctx, 'touch targets >= 48 px high', Object.values(L.sizes).every(s => s[1] >= 48), JSON.stringify(L.sizes));
        check(ctx, 'meta CSP present', /default-src 'none'/.test(L.csp) && /connect-src 'self'/.test(L.csp), L.csp);
        check(ctx, 'form method post', L.formMethod === 'post');
        if (SHOTS) await k.p.screenshot({ path: path.join(SHOTS, `${lang}-${size}-step1-full.png`), fullPage: true });
        // the step-2 buttons (shown after a sign-in)
        await submit(k.p, ACCT[lang].email, ACCT[lang].pw);
        const B = await k.p.evaluate(() => ['xd-del', 'xd-cancel'].map(id => Math.round(document.getElementById(id).getBoundingClientRect().height)));
        check(ctx, 'step-2 buttons >= 48 px high', B.every(x => x >= 48), JSON.stringify(B));
        const sw = await k.p.evaluate(() => document.documentElement.scrollWidth <= document.documentElement.clientWidth);
        check(ctx, 'no horizontal scroll on step 2', sw);
        check(ctx, 'no CSP violation', (await k.p.evaluate(() => window.__csp)).length === 0);
        check(ctx, 'no request outside 127.0.0.1', k.foreign.length === 0, k.foreign.join(' '));
        check(ctx, 'no console error', k.errors.length === 0, k.errors.join(' | '));
        results.push(ctx); await k.c.close();
      }
      for (const [name, fn] of CASES) {
        await get(PORT, '/__reset');
        const k = await openPage(browser, lang, size, PORT);
        const ctx = { case: name, lang, size, checks: [] };
        try {
          const want = await fn(k, lang, PORT, ctx, browser);
          const got = await msgText(k.p);
          if (want.msg) check(ctx, 'message: ' + want.msg, got === T[lang][want.msg], got);
          else check(ctx, 'no error message', got === '', got);
          const log = await get(PORT, '/__log');
          check(ctx, want.calls + ' API call(s)', log.length === want.calls, JSON.stringify(log.map(x => x.path)));
          check(ctx, 'no Cookie and no Referer sent', log.every(x => !x.cookie && !x.referer), JSON.stringify(log));
          check(ctx, 'JSON bodies with the right keys', log.every(x => x.ctype.startsWith('application/json') &&
            JSON.stringify(x.keys) === (x.path.endsWith('/login') ? '["email","password"]' : '["password","token"]')), JSON.stringify(log));
          const store = await k.p.evaluate(() => localStorage.length + sessionStorage.length + document.cookie.length);
          check(ctx, 'nothing stored in the browser (storage, cookies)', store === 0 && (await k.c.cookies()).length === 0, store);
          check(ctx, 'URL unchanged (no password in the address)', k.p.url() === k.url, k.p.url());
          check(ctx, 'no CSP violation', (await k.p.evaluate(() => window.__csp)).length === 0, await k.p.evaluate(() => window.__csp));
          check(ctx, 'no request outside 127.0.0.1', k.foreign.length === 0, k.foreign.join(' '));
          check(ctx, 'no horizontal scroll', await k.p.evaluate(() => document.documentElement.scrollWidth <= document.documentElement.clientWidth));
          if (SHOTS && want.msg && size === 'phone') await k.p.screenshot({ path: path.join(SHOTS, `${lang}-${size}-${want.msg}.png`) });
        } catch (e) { check(ctx, 'ran without exception', false, String(e)); }
        results.push(ctx); await k.c.close();
      }
    }
    // the optional nginx CSP header on top of the meta CSP: the success flow still works
    for (const lang of ['en', 'ar']) {
      await get(PORT_CSP, '/__reset');
      const k = await openPage(browser, lang, 'desktop', PORT_CSP);
      const ctx = { case: 'success with the optional nginx CSP header too', lang, size: 'desktop', checks: [] };
      try {
        await submit(k.p, ACCT[lang].email, ACCT[lang].pw); await k.p.click('#xd-del'); await waitMsgOrStep(k.p, 3);
        check(ctx, 'step 3 shown', await vis(k.p, 'xd-s3'));
        check(ctx, 'no CSP violation', (await k.p.evaluate(() => window.__csp)).length === 0);
      } catch (e) { check(ctx, 'ran without exception', false, String(e)); }
      results.push(ctx); await k.c.close();
    }
  } finally {
    await browser.close(); mock.kill(); mockCsp.kill();
  }
  const total = results.reduce((n, r) => n + r.checks.length, 0);
  const out = { date: new Date().toISOString(), chrome: 'installed Chrome via Playwright 1.62.1', mock: 'test/mock_office_api.py (127.0.0.1)',
                cases: results.length, checks: total, failed: fails, results };
  fs.writeFileSync(path.join(HERE, 'e2e-results.json'), JSON.stringify(out, null, 1));
  for (const r of results) { const bad = r.checks.filter(c => !c.ok); console.log((bad.length ? 'FAIL ' : 'ok   ') + r.lang + ' ' + r.size.padEnd(7) + ' ' + r.case + (bad.length ? '  <- ' + JSON.stringify(bad) : '')); }
  console.log(`\n${results.length} cases, ${total} checks, ${fails} failed`);
  process.exit(fails ? 1 : 0);
})();
