# DRAFT for the owner: xrero.com/office/delete-account (EN) and /ar/office/delete-account (AR)

Status: **DRAFT. Nothing was published and nothing on the server was changed.** The live address
https://xrero.com/office/delete-account answers 404 today (checked 5 Dec 2026). Updated 6 Dec 2026: the page now
carries its own Content-Security-Policy in a `<meta>` tag, it was re-tested end to end (section 4), and the publish is
prepared and tested in `../website-deploy/` (not run).

Why it is needed: Google Play asks every app that lets users create an account for a web link where a user can ask
for the account and its data to be deleted **without the app** (Data safety, "Delete account URL"). The page must name
the app or the developer as shown on Google Play ("Xrero Office", developer "Xrero Technologies"), show the steps, and
say which data is deleted or kept and for how long. Today https://xrero.com/delete-account covers only Xrero business
workspaces (it asks for a company address), so it does not fit Xrero Office accounts.

## 1. Proposed mechanism: sign in on the page, then confirm (plus the e-mail route)

The page uses the account API that every Xrero Office app already uses. **No new server code.**

1. The user types the account's email address and password and presses **Continue**.
   The page calls `POST /office/api/login {email, password}` (the same call as the iPhone/iPad, Mac and Android apps
   and the /office/signin page) and gets `{ok, token, name}`.
2. The page shows **"Delete this account permanently?"** with the email address and name, and two buttons:
   **Delete permanently** and **Cancel**.
3. **Delete permanently** calls `POST /office/api/delete {token, password}` (the endpoint the in-app "Delete account"
   uses, `server/office_delete_endpoint.py` in the iOS repo): the account row is removed, or anonymised and disabled if
   something still references it. The page says "Your Xrero Office account was deleted".

Answers handled (same wording as the apps): wrong email or password (401), account disabled (403: send the e-mail
route), too many attempts (429), no connection, sign-in expired (401 on delete), wrong password (403 on delete). A
repeated delete after a lost answer is safe: the server answers 200 again when the user no longer exists.

**E-mail route** (on the same page, for a forgotten password or a disabled account): email info@xrero.com from the
account's address with the subject "Delete my Xrero Office account"; we confirm and delete within 30 days. This is the
route the reviewed Windows privacy text already promises. Note: there is **no password reset** for Xrero Office
accounts today, so this route is the only one for a user who forgot the password.

**In-app route** (named on the page): Mac, iPhone, iPad and Android have "Delete account". Windows has none, so for
Windows users this page is the self-service route.

Why not e-mail only: an e-mail-only page also satisfies Google, but the account server can already verify and delete
in one second, and the apps already do it. Self-service is faster for the user and needs no manual work from the team.

### Security and privacy of the page
- **No third-party code at all.** The site's generated pages load Google Ads, LinkedIn Insight, the OpenAI pixel, the
  visit beacon and the chat on every page. A page with a password field must not, so this page is **self-contained**
  (like /office/signin), styled with the site's own tokens, fonts (/xs2/fonts) and logo.
- One first-party script, content-named (`/xs2/js/office-delete-account.<hash>.js`), so a strict
  Content-Security-Policy works: `default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src
  'self'; font-src 'self'; connect-src 'self'; form-action 'none'; frame-ancestors 'none'; base-uri 'none'`.
  The policy is in the page itself (`<meta http-equiv="Content-Security-Policy">`, first in `<head>`), so it does not
  depend on an nginx change. A `<meta>` policy cannot carry `frame-ancestors`; the site already sends
  `X-Frame-Options: SAMEORIGIN` on every page, which blocks framing by other sites. The nginx header version in
  `nginx/office-delete-account.locations.conf` is optional hardening.
- `fetch` with `credentials: 'omit'`: no cookie is sent or stored (the API answers with Odoo's `session_id` cookie;
  the browser ignores it). `Referrer-Policy: no-referrer`. Nothing in localStorage / sessionStorage. The token and the
  password stay in the script's memory only between step 1 and step 2 and are dropped on Cancel, after deletion and
  when the page is left. The form is `method="post"`, hidden until the script runs, and `form-action 'none'` blocks a
  plain submit, so the password can never end up in a URL or a server log.
- The token that step 1 receives is the normal 10-year sign-in key. If the user presses Cancel, it is dropped from
  memory but stays valid on the server (the API has no "sign out" call). That is the same as signing in on
  /office/signin today. Optional later: a `POST /office/api/logout {token}` that revokes it.
- Abuse: the page adds no new endpoint; it calls the two endpoints the apps already expose on the internet. Optional
  hardening (owner's choice, recommended): an nginx `limit_req` on `/office/api/login` and `/office/api/delete`
  (for example 10 requests per minute per IP, burst 5), after checking what the Odoo side already limits (the iOS app
  maps an HTTP 429 answer, so some limit may exist).

## 2. Files (built by `build_pages.py`, deterministic)

| File | Bytes | SHA-256 |
|---|---:|---|
| `out/pages/ar/office/delete-account.html` | 17612 | `3d57aa18d416448e3fa7b82ed321277ab6cf134f365eccc287758b64f912e0dd` |
| `out/pages/ar/office/delete-account.html.gz` | 5667 | `ca907325391d686e51f520bf994d29928b9b987e2cb69e536f1f00988dc3eebb` |
| `out/pages/en/office/delete-account.html` | 15106 | `fbab17975c0add64031f6a316bae16f22550d9ddf38369355892ae11e0598130` |
| `out/pages/en/office/delete-account.html.gz` | 5096 | `b896215453139423a1cd18c6c01b259378e08a881f31a13f457344900fe50fdb` |
| `out/xs2/js/office-delete-account.c30629685a.js` | 9091 | `c30629685a1e78217ea2b497da5ca870767f8dba7d8c4385699f48aec608fd0c` |
| `out/xs2/js/office-delete-account.c30629685a.js.gz` | 3220 | `3ad0d5f1dd5e2a42fb3e8aefc1914aaf746c4303bfda83f637e5305e09e25e9b` |

- `out/pages/en/office/delete-account.html` (+ `.gz`)
- `out/pages/ar/office/delete-account.html` (+ `.gz`)
- `out/xs2/js/office-delete-account.c30629685a.js` (+ `.gz`) - source `src/office-delete-account.js`
- `nginx/xrero-site-map.additions.conf` - the 4 map lines (the only nginx change the publish needs; not applied)
- `nginx/office-delete-account.locations.conf` - OPTIONAL hardening (CSP as a header), not needed, not applied
- "Last updated" is the build date (`--date 2026-12-06`); rebuild with the publication date
  (`../website-deploy/README.md`, "Rebuild").

## 3. Exactly what would change on the server (after the owner's OK; nothing done)

**The ready, tested commands are in `../website-deploy/`** (README, `deploy_office_web.sh`, `tools/remote_install.sh`,
`MANIFEST.tsv`). They supersede the list below where they differ: the publish now changes only the map (4 lines) and
the 10 files; step 4 (vhost) is optional because the page carries its own policy.

Same deploy pattern as the 21.0 Office pages (backup folder + rollback script, then a public fetch check).

1. **Backup** to `/root/backups/xrero-office-delete-account-<date>/`: the nginx map file, the xrero.com vhost file,
   and (for the privacy section, same publish) `pages/{en,ar}/privacy.html` + `.gz`. Write `rollback.sh` there.
2. **New files** (nothing is overwritten):
   - `/var/www/xrero-site/pages/en/office/delete-account.html` and `.html.gz`
   - `/var/www/xrero-site/pages/ar/office/delete-account.html` and `.html.gz`
   - `/var/www/xrero-site/xs2/js/office-delete-account.<hash>.js` and `.js.gz`
3. **nginx map** (`$xr_page`, the server copy of the site's `live/nginx/xrero-site-map.conf`; find it with
   `grep -rl xr_page /etc/nginx`): add the 4 lines of `nginx/xrero-site-map.additions.conf`. Also add them to the
   site source `site_redesign/live/nginx/xrero-site-map.conf` (and the generator's map list) so a later full site
   deploy keeps them.
4. **nginx vhost, OPTIONAL** (xrero.com server block): add the 2 exact-match locations of
   `nginx/office-delete-account.locations.conf`, after copying the server block's own `add_header` lines into them
   (nginx drops inherited `add_header` lines inside a location that sets its own).
5. `nginx -t` (check the exit code), reload, confirm new worker PIDs and no `emerg` in the error log.
6. **Odoo / account API: no change.** `/office/api/login` and `/office/api/delete` are used as they are.
7. **Optional, recommended in the same publish:**
   - `/delete-account` and `/ar/delete-account` (business page): one line "For a Xrero Office account, see Delete your
     Xrero Office account" linking to the new page (site source `src/pages/delete-account.py`, rebuild).
   - `/office/support` and `/ar/office/support`: a link to the new page.
   - `sitemap.xml`: the two URLs with hreflang (the page is `index,follow`).
   - nginx `limit_req` on the two API paths (section 1).
8. **Check by fetching, never by clicking production:** both URLs answer 200 with `lang`, canonical, the CSP header and
   the script URL answering 200; `curl -I` shows no `Set-Cookie` from the page itself; the old pages still answer as
   before. **No production account is created or deleted to test it** (the flow was tested against a local mock, see
   section 4). The owner may test once with his own throw-away account if he wants.

## 4. Tests run (5 Dec 2026, local only)

- `python test/static_check.py`: **PASS**. Both pages name Xrero Office (EN) / «إكسريرو أوفيس» (AR) and Xrero
  Technologies, list what is deleted and kept with the periods (90 days, 30 days), carry the mailto subject and the
  privacy-section link; one same-origin content-named script; no third-party resource; form hidden + POST; all 15
  ids the script uses exist; Arabic: Western digits, no «و» before Latin, brand spelling.
- `node --check src/office-delete-account.js`: OK.
- **End to end in a real browser** (the desktop app's browser pane) against `test/mock_office_api.py`, a local mock
  of the two endpoints that copies the real controller's answers and sends the proposed CSP header. Made-up accounts
  on `example.test`; nothing reached xrero.com.
  - EN: wrong password -> "That email and password don't match…", no step change, URL unchanged; right password ->
    step 2 with email and name, focus on its heading; **Cancel** -> step 1, password field emptied; Continue again ->
    **Delete permanently** -> step 3 "Your Xrero Office account was deleted", fields emptied, focus on the heading;
    signing in again with the deleted account -> the mismatch message; 5 failures -> "Too many attempts…" (429).
  - AR (`dir=rtl`): disabled account -> «هذا الحساب موقوف…» (no step 2); Arabic name shown in step 2; API offline
    during delete -> «تعذّر التأكد من الحذف…», buttons usable again; back online, «حذف نهائي» again -> success
    (repeated delete is safe).
  - Mock request log: 13 API calls, **0 with a Cookie header** (the mock set `session_id` on every answer), **0 with
    a Referer**, JSON bodies with only `{email, password}` / `{token, password}`; `document.cookie` empty,
    localStorage and sessionStorage empty. Console: no Content-Security-Policy violation (the only errors were the
    404s for the logo and favicon, which the mock does not serve).
  - 375 px wide (mobile emulation), EN and AR: no horizontal scroll, every button and field at least 48 px high,
    the email field left-to-right inside the right-to-left page.
- Not tested: the real server (by design), screen readers, and the look with the real fonts and logo (they load
  from /xs2 on xrero.com only).

### Re-test on 6 Dec 2026 (the final built pages, `--date 2026-12-06`)

`test/e2e_delete_page.js` drives the installed Chrome (Playwright 1.62.1, nothing installed) against
`test/mock_office_api.py` on 127.0.0.1; every request to another host is aborted and counted as a failure. Each case
runs in EN and AR, at 1280 px and at 375 px (phone, touch). Result in `test/e2e-results.json`: **70 cases, 716 checks,
0 failed**. Screenshots: `v20\android\store-drafts\website-preview\e2e-shots\`.

- Covered: wrong password (401), disabled account (403), rate limit (the mock answers 429 with nginx's HTML page, as
  `limit_req_status 429` would), no connection on sign-in and on delete, sign-in expired (401 on delete), wrong
  password on delete (403), success, Cancel, repeated delete; the message texts are read from the script source.
- Also checked in every case: URL unchanged, no Cookie and no Referer sent, JSON bodies with only the expected keys,
  no cookie or storage left, no CSP violation (both with the `<meta>` policy alone and with the optional header),
  no horizontal scroll, touch targets at least 48 px, focus moves to each step's heading.
- Note: when the API goes offline during delete, Chrome may resend the POST once on a reused connection. That is
  harmless (a repeated delete answers 200), and the test allows 3-4 calls there.
- `python test/static_check.py`: PASS (also checks the `<meta>` policy and that no inline script exists).

## 5. Gates before publishing (owner)

| Gate | What must be true |
|---|---|
| D1 | Owner approves the page text (EN + AR) and the mechanism (sign in + confirm, plus e-mail) |
| D2 | Published together with the privacy section (it links to /privacy#office and the section links back) |
| D3 | Backup + rollback script ready before the first write; nginx -t passes; public fetch check passes |
| D4 | The Play Console Data safety form gets this URL only after it answers 200 |
