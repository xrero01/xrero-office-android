// Layout check of the owner's preview (static files, opened from disk) in real Chrome, desktop and phone width.
// node tools/shoot_preview.js <website-preview dir>
// Writes <dir>/shots/*.png and <dir>/shots/layout-check.json. Uses the Playwright copy the site scripts already use
// (nothing is installed) and the installed Chrome, like site_redesign/src/bake_ar.js.
const path = require('path'), fs = require('fs'), url = require('url');
const { chromium } = require('C:/Users/Moustafa/Desktop/Xrero/Videos/xrero_film/node_modules/playwright');
const dir = path.resolve(process.argv[2]);
const out = path.join(dir, 'shots'); fs.mkdirSync(out, { recursive: true });
const pages = ['privacy-en.html', 'privacy-ar.html', 'office-delete-account-en.html', 'office-delete-account-ar.html'];
const sizes = { desktop: { width: 1366, height: 900 }, phone: { width: 375, height: 812 } };
(async () => {
  const b = await chromium.launch({ executablePath: 'C:/Program Files/Google/Chrome/Application/chrome.exe' });
  const report = [];
  for (const [sz, vp] of Object.entries(sizes)) {
    const c = await b.newContext({ viewport: vp, deviceScaleFactor: 1, isMobile: sz === 'phone', hasTouch: sz === 'phone' });
    // nothing may leave the machine: every http(s) request is answered locally with 204 and recorded
    const external = [];
    await c.route(/^https?:/, r => { external.push(r.request().url()); r.fulfill({ status: 204, body: '' }); });
    for (const f of pages) {
      const p = await c.newPage(); const errs = [], failed = [];
      p.on('console', m => { if (m.type() === 'error') errs.push(m.text()); });
      p.on('pageerror', e => errs.push(String(e)));
      p.on('requestfailed', r => failed.push(r.url() + ' ' + (r.failure() || {}).errorText));
      await p.goto(url.pathToFileURL(path.join(dir, f)).href, { waitUntil: 'load' });
      await p.waitForTimeout(700);
      const info = await p.evaluate(() => {
        const D = document, de = D.documentElement;
        const off = [...D.querySelectorAll('body *')].filter(e => { const r = e.getBoundingClientRect();
          return r.width && (r.right > de.clientWidth + 1 || r.left < -1) && getComputedStyle(e).position !== 'fixed'; })
          .slice(0, 5).map(e => e.tagName + '.' + e.className + ' ' + Math.round(e.getBoundingClientRect().right));
        const o = D.getElementById('office');
        const fonts = [...D.fonts].filter(x => x.status === 'loaded').map(x => x.family);
        return { lang: de.lang, dir: de.dir, scrollW: de.scrollWidth, clientW: de.clientWidth, overflowing: off,
                 h2: [...D.querySelectorAll('article h2')].map(h => h.textContent).slice(0, 16),
                 office: o ? { top: Math.round(o.getBoundingClientRect().top + scrollY), font: getComputedStyle(o).fontFamily } : null,
                 fonts: [...new Set(fonts)] };
      });
      const tag = f.replace('.html', '') + '-' + sz;
      await p.screenshot({ path: path.join(out, tag + '-top.png') });
      if (info.office) {
        // the new section: several viewport shots from its heading down
        const end = await p.evaluate(() => { const h = document.querySelectorAll('article h2'); return Math.round(h[4].getBoundingClientRect().top + scrollY); });
        let y = info.office.top - 80, n = 0;
        while (y < end && n < 14) {
          await p.evaluate(y => window.scrollTo(0, y), y); await p.waitForTimeout(150);
          await p.screenshot({ path: path.join(out, tag + '-office-' + String(++n).padStart(2, '0') + '.png') });
          y += vp.height - 120;
        }
        info.officeShots = n;
        // section 2 (the Xrero Office bullet) and the rights/children paragraphs
        for (const id of ['collect', 'rights', 'children']) {
          await p.evaluate(id => document.getElementById(id).scrollIntoView(), id); await p.evaluate(() => scrollBy(0, -90));
          await p.waitForTimeout(120); await p.screenshot({ path: path.join(out, tag + '-' + id + '.png') });
        }
      } else {
        await p.screenshot({ path: path.join(out, tag + '-full.png'), fullPage: true });
      }
      report.push({ page: f, size: sz, consoleErrors: errs, failedRequests: failed.filter(u => u.startsWith('file:')), ...info });
      await p.close();
    }
    report.push({ size: sz, externalRequestsBlocked: [...new Set(external)] });
    await c.close();
  }
  await b.close();
  fs.writeFileSync(path.join(out, 'layout-check.json'), JSON.stringify(report, null, 1));
  for (const r of report) if (r.page) console.log(r.page, r.size, 'lang=' + r.lang, 'dir=' + r.dir, 'scrollW=' + r.scrollW + '/' + r.clientW,
    'overflow=' + r.overflowing.length, 'errors=' + r.consoleErrors.length, 'failed=' + r.failedRequests.length, 'officeShots=' + (r.officeShots || '-'), 'fonts=' + r.fonts.join('|'));
  else console.log(r.size, 'external requests blocked:', r.externalRequestsBlocked.length, r.externalRequestsBlocked.slice(0, 6).join(' '));
})();
