/* xrero.com/office/delete-account - delete an Xrero Office account without the app (DRAFT, 5 Dec 2026).
 *
 * Uses the account API the Xrero Office apps already use (same origin, nothing new on the server):
 *   POST /office/api/login  {email, password} -> 200 {ok, token, name} | 401 wrong email or password
 *                                                | 403 account disabled | 429 too many attempts
 *   POST /office/api/delete {token, password} -> 200 {ok, deleted}     | 401 token invalid or expired
 *                                                | 403 wrong password    (a second call after a deletion: 200 again)
 * Step 1 checks the email and password (login), step 2 asks "Delete permanently?", step 3 says it is done.
 * The token and the password live only in this closure while the page is open: no cookie (credentials "omit"),
 * no localStorage / sessionStorage, nothing in the address bar, and both are dropped on Cancel, after the
 * deletion and when the page is left. Every text goes in with textContent (no HTML from the server).
 */
(function () {
  'use strict';
  var d = document;
  var ar = (d.documentElement.getAttribute('lang') || '').slice(0, 2) === 'ar';
  var T = ar ? {
    cont: 'متابعة',
    checking: 'جارٍ التحقق…',
    del: 'حذف نهائي',
    deleting: 'جارٍ الحذف…',
    badEmail: 'اكتب عنوان البريد الإلكتروني لحسابك في إكسريرو أوفيس.',
    noPassword: 'اكتب كلمة المرور.',
    mismatch: 'البريد الإلكتروني أو كلمة المرور غير صحيحة، تحقّق منهما وحاول مرة أخرى. وإذا نسيت كلمة المرور، فاطلب الحذف بالبريد الإلكتروني كما هو موضّح في هذه الصفحة.',
    disabled: 'هذا الحساب موقوف، لذلك لا يمكن حذفه من هنا. أرسل رسالة إلى info@xrero.com من البريد الإلكتروني المسجّل في الحساب، وسنحذفه.',
    tooMany: 'محاولات كثيرة، انتظر بضع دقائق ثم حاول مرة أخرى.',
    generic: 'تعذّر الوصول إلى حسابك الآن. حاول مرة أخرى بعد قليل، أو اطلب الحذف بالبريد الإلكتروني كما هو موضّح في هذه الصفحة.',
    network: 'لا يوجد اتصال بموقع xrero.com. تحقّق من اتصالك بالإنترنت وحاول مرة أخرى.',
    deleteNetwork: 'تعذّر التأكد من الحذف. تحقّق من اتصالك ثم اضغط «حذف نهائي» مرة أخرى.',
    expired: 'انتهت صلاحية تسجيل الدخول في هذه الصفحة، ولم يُحذف شيء. اكتب بريدك الإلكتروني وكلمة المرور مرة أخرى.',
    wrongPassword: 'كلمة المرور غير صحيحة، ولم يُحذف شيء. اكتب بريدك الإلكتروني وكلمة المرور مرة أخرى.'
  } : {
    cont: 'Continue',
    checking: 'Checking…',
    del: 'Delete permanently',
    deleting: 'Deleting…',
    badEmail: 'Enter the email address of your Xrero Office account.',
    noPassword: 'Enter your password.',
    mismatch: 'That email and password don’t match. Check them and try again. If you forgot your password, ask for the deletion by email as this page explains.',
    disabled: 'This account is disabled, so it can’t be deleted here. Email info@xrero.com from the account’s email address and we will delete it.',
    tooMany: 'Too many attempts. Wait a few minutes and try again.',
    generic: 'Couldn’t reach your account right now. Try again in a moment, or ask for the deletion by email as this page explains.',
    network: 'No connection to xrero.com. Check your internet connection and try again.',
    deleteNetwork: 'We couldn’t confirm the deletion. Check your connection and press “Delete permanently” again.',
    expired: 'Your sign-in on this page expired, so nothing was deleted. Enter your email and password again.',
    wrongPassword: 'That password isn’t right, so nothing was deleted. Enter your email and password again.'
  };

  function $(id) { return d.getElementById(id); }
  var form = $('xd-form');
  if (!form || !window.fetch || !window.JSON) { return; }          // the <noscript> / email route stays visible
  var email = $('xd-email'), pass = $('xd-pass'), go = $('xd-go'), msg = $('xd-msg');
  var s1 = $('xd-s1'), s2 = $('xd-s2'), s3 = $('xd-s3'), who = $('xd-who'), nm = $('xd-name');
  var del = $('xd-del'), cancel = $('xd-cancel');
  var held = null;                                                // {token, password, email} between step 1 and 2
  var busy = false;

  form.hidden = false;                                            // the form is hidden until the script runs
  var nojs = $('xd-nojs');
  if (nojs) { nojs.hidden = true; }

  function show(step) {
    s1.hidden = step !== 1;
    s2.hidden = step !== 2;
    s3.hidden = step !== 3;
  }
  function say(t) { msg.textContent = t || ''; }
  function setBusy(on, btn, label) {
    busy = on;
    btn.disabled = on;
    btn.setAttribute('aria-busy', on ? 'true' : 'false');
    btn.textContent = label;
  }
  function forget() {
    if (held) { held.token = null; held.password = null; }
    held = null;
    pass.value = '';
  }

  function post(path, body) {
    var ctl = typeof AbortController === 'function' ? new AbortController() : null;
    var timer = ctl ? setTimeout(function () { ctl.abort(); }, 25000) : null;
    var opts = {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
      credentials: 'omit',
      cache: 'no-store',
      redirect: 'error',
      referrerPolicy: 'no-referrer'
    };
    if (ctl) { opts.signal = ctl.signal; }
    return fetch(path, opts).then(function (r) {
      return r.json().then(function (j) { return { status: r.status, j: j || {} }; },
                           function () { return { status: r.status, j: {} }; });
    }).then(function (x) {
      if (timer) { clearTimeout(timer); }
      return x;
    }, function (e) {
      if (timer) { clearTimeout(timer); }
      throw e;
    });
  }

  // the same mapping as the iPhone/iPad app (XreroAccount.friendly): server words are matched loosely
  function loginProblem(x) {
    var e = String(x.j.error || '').toLowerCase();
    if (x.j.disabled === true || x.status === 403 || e.indexOf('disabled') >= 0) { return T.disabled; }
    if (x.status === 401 || e.indexOf('invalid email or password') >= 0) { return T.mismatch; }
    if (x.status === 429) { return T.tooMany; }
    if (e.indexOf('valid email') >= 0) { return T.badEmail; }
    return T.generic;
  }

  form.addEventListener('submit', function (ev) {
    ev.preventDefault();
    if (busy) { return; }
    say('');
    var em = String(email.value || '').trim();
    var pw = String(pass.value || '');
    if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(em)) { say(T.badEmail); email.focus(); return; }
    if (!pw) { say(T.noPassword); pass.focus(); return; }
    setBusy(true, go, T.checking);
    post('/office/api/login', { email: em, password: pw }).then(function (x) {
      setBusy(false, go, T.cont);
      if (x.status === 200 && x.j.ok === true && typeof x.j.token === 'string' && x.j.token) {
        held = { token: x.j.token, password: pw, email: em.toLowerCase() };
        who.textContent = held.email;
        nm.textContent = x.j.name ? String(x.j.name) : '';
        nm.parentNode.hidden = !x.j.name;
        show(2);
        $('xd-s2h').focus();
      } else {
        say(loginProblem(x));
      }
    }, function () {
      setBusy(false, go, T.cont);
      say(T.network);
    });
  });

  cancel.addEventListener('click', function () {
    if (busy) { return; }
    forget();
    say('');
    show(1);
    pass.focus();
  });

  del.addEventListener('click', function () {
    if (busy || !held) { return; }
    say('');
    setBusy(true, del, T.deleting);
    cancel.disabled = true;
    post('/office/api/delete', { token: held.token, password: held.password }).then(function (x) {
      setBusy(false, del, T.del);
      cancel.disabled = false;
      if (x.status === 200 && x.j.ok === true && x.j.deleted === true) {
        forget();
        email.value = '';
        show(3);
        $('xd-s3h').focus();
      } else if (x.status === 401) {
        forget();
        show(1);
        say(T.expired);
        email.focus();
      } else if (x.status === 403) {
        forget();
        show(1);
        say(T.wrongPassword);
        pass.focus();
      } else {
        say(x.status === 429 ? T.tooMany : T.generic);   // the account is still there: "Delete permanently" again
      }
    }, function () {
      setBusy(false, del, T.del);
      cancel.disabled = false;
      say(T.deleteNetwork);                              // a repeated delete is safe: the server answers 200 again
    });
  });

  window.addEventListener('pagehide', function () { forget(); show(1); });
})();
