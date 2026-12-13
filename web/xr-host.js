/* xr-host.js - Xrero Office on iPhone / iPad / Mac (Designed for iPad).
 *
 * Runs the Xrero desktop web editors (the same web-apps + sdkjs as Windows/macOS) without the desktop's native
 * shell and without a server: files are converted on the device by ONLYOFFICE x2t compiled to WebAssembly
 * (x2t-worker.js), exactly the converter the desktop runs natively (.docx/.xlsx/.pptx <-> Editor.bin).
 *
 * Injected at document start into every frame (WKUserScript forMainFrameOnly:false; the browser harness injects
 * it into the HTML). It provides window.AscDesktopEditor - the object the desktop shell normally injects - and
 * talks to the host through window.XreroHost:
 *     XreroHost.openFile()             -> Promise<{name, data: ArrayBuffer}>   document to edit
 *     XreroHost.saveFile(name, bytes)  -> Promise<void>                         write it back
 *     XreroHost.putMedia(name, bytes)  -> Promise<void>   XreroHost.mediaUrl(name) -> string   document pictures
 *     XreroHost.x2tBase                -> string                                folder of x2t.js/x2t.wasm/x2t-worker.js
 *     XreroHost.fontUrl(id) / fontsSprite(scale) -> string                      fonts + font-picker previews
 *     XreroHost.pickFile(filter)       -> Promise<{name, data}|null>            picture picker (optional)
 *     XreroHost.command(cmd, param), XreroHost.log(msg), XreroHost.lang, XreroHost.theme
 */
(function () {
  'use strict';
  if (window.AscDesktopEditor) return;
  var H = window.XreroHost || (window.parent && window.parent !== window && window.parent.XreroHost) || null;
  if (!H) { console.warn('[xr-host] no XreroHost'); return; }
  window.XreroHost = H;

  var log = function () { try { H.log && H.log([].slice.call(arguments).join(' ')); } catch (e) {} };
  var noop = function () {};
  var DOC_URL = '/xr-doc';                    // the engine turns it into file:///xr-doc (+ /media/<name>)
  var MEDIA_PREFIX = 'file://' + DOC_URL + '/media/';
  var opened = null;                          // {name, ext, bin: ArrayBuffer}
  var media = {};                             // name -> ArrayBuffer (document pictures, for saving)
  var picked = {};                            // "xr-pick:<n>" -> {name, data}
  var pickSeq = 0;

  // Theme / direction the desktop shell normally passes in. 20.3 (M6): "same as system" - the engine resolves it to its
  // modern light / dark themes (theme-white / theme-night: neutral chrome, line tabs, modern icons) and follows iOS
  // live: the app sends 'renderervars:changed' when the appearance changes (EditorWebView), no reload. In desktop mode
  // customization.uiTheme is ignored; desktopinit copies THIS object into window.uitheme. Colours: neutralChrome below.
  var SYS = H.theme === 'dark' ? 'dark' : 'light';
  window.RendererProcessVariable = {
    theme: { id: 'theme-system', type: SYS, system: SYS },
    localthemes: {},
    rtl: H.lang === 'ar'
  };
  try {
    // the live switch (Themes.refreshTheme) only acts when a theme id is stored; a theme picked earlier in the
    // editor's own settings would otherwise win over iOS. The cached colours of the old theme go too.
    localStorage.setItem('ui-theme-id', 'theme-system');
    localStorage.removeItem('ui-theme');
  } catch (e) {}

  // Touch defaults, reset once per version (20.3 F0). The editors read some localStorage values BEFORE the ones the
  // app configures: a desktop-sized zoom (de-/pe-/pdfe-/sse-settings-zoom, *-last-zoom), the desktop tab look
  // (settings-tab-style / -background) and a right panel once closed or opened on another window size
  // (*-hide-right-settings). Values left by earlier builds would hide every corrected touch default, so they are
  // cleared once when 'xr-touch-defaults' is below TOUCH_DEFAULTS; bump it when a release changes a default these keys
  // would mask. Runs before the portrait-iPad rule below writes hide-right-settings again. Not limited to touch
  // screens: this file only runs in the iOS app (iPhone, iPad, Mac "Designed for iPad"), whose defaults are all touch
  // ones. Replaces the 20.2 one-off 'xr-mig-202-zoom'.
  var TOUCH_DEFAULTS = 1;
  try {
    if ((parseInt(localStorage.getItem('xr-touch-defaults'), 10) || 0) < TOUCH_DEFAULTS) {
      ['de', 'pe', 'pdfe', 'sse'].forEach(function (p) {
        ['-settings-zoom', '-last-zoom', '-hide-right-settings'].forEach(function (k) { localStorage.removeItem(p + k); });
      });
      ['settings-tab-style', 'settings-tab-background', 'xr-mig-202-zoom'].forEach(function (k) { localStorage.removeItem(k); });
      localStorage.setItem('xr-touch-defaults', String(TOUCH_DEFAULTS));
    }
  } catch (e) {}

  // Xrero header controls that need the Windows shell (account, PDF->Word converter, Designs): not on this platform.
  // EN/AR and Share stay: the app handles 'xrero:lang:<code>' and 'xrero:share'.
  // Plan S6: the design follows the WINDOW the editor opened in, not the device. The app passes layout=compact|regular
  // (and platform=mac on a Mac) in the launcher page's query (EditorWebView.Coordinator.layout): compact = the phone
  // design (an iPhone, or a window under 600 pt wide - iPad Split View / Slide Over, a small Stage Manager or Mac
  // window), regular = the tablet design. Read from the top page in every frame, so the editor frame and the launcher
  // (xr-editor.html, same rule) always agree. Without the parameter (the browser harness) the screen size decides,
  // as before. The design is fixed for the page's life: later resizes only adjust CSS (markWindow below).
  var TOPQ = (function () { try { return top.location.search; } catch (e) { return ''; } })();
  var topParam = function (k) { var m = new RegExp('[?&]' + k + '=([^&]*)').exec(TOPQ); return m ? decodeURIComponent(m[1]) : ''; };
  var LAYOUT = /^(compact|regular)$/.test(topParam('layout')) ? topParam('layout')
    : (Math.min(screen.width, screen.height) < 600 ? 'compact' : 'regular');
  var MAC = topParam('platform') === 'mac';
  var PHONE = LAYOUT === 'compact';
  // the regular design on a touch screen (iPad): touch-sized rows, the full ribbon. A Mac keeps pointer density.
  var TABLET = LAYOUT === 'regular' && !MAC && ((navigator.maxTouchPoints || 0) > 1 || /xrtouch/.test(TOPQ));

  // Plan S6, live resize: the page is never reloaded for a new window size (a reload loses undo and the selection),
  // so a window resized after opening only gets CSS-level adjustments. html.xr-compact = the design the page opened
  // with; html.xr-narrow = the window is under 600 pt NOW. Set at start and again at the end of a resize drag (300 ms
  // quiet), never on the typing path; static CSS below (hideDesktopOnly) reacts to them.
  function markWindow() {
    var h = document.documentElement;
    if (!h || !h.classList) return;
    h.classList.toggle('xr-compact', PHONE);
    h.classList.toggle('xr-narrow', window.innerWidth < 600);
  }
  markWindow();
  document.addEventListener('DOMContentLoaded', markWindow);
  (function () {
    var t = 0;
    window.addEventListener('resize', function () { clearTimeout(t); t = setTimeout(markWindow, 300); });
  })();

  // portrait (or narrow) iPads: the settings panel on the right takes a third of the width - start every document
  // with it closed (the editors remember "closed by the user" per editor; the panel's side button still opens it).
  // Orientation, not a width: the 13-inch iPad Pro is 1032 pt wide in PORTRAIT, so the old "< 1000" kept it open.
  // Same rule as hideRightMenu in xr-editor.html.
  var narrowWindow = function () { return window.innerWidth < window.innerHeight || window.innerWidth < 1100; };
  if (TABLET && narrowWindow()) {
    try { ['de', 'pe', 'sse', 'pdfe'].forEach(function (p) { localStorage.setItem(p + '-hide-right-settings', 'true'); }); } catch (e) {}
  }
  // portrait iPads (plan S4): the slide strip on the left starts 160 pt wide instead of 300, so the slide gets the
  // room (read by the editor's LeftMenu when the strip opens; dragging its edge still resizes it for this session)
  if (TABLET && window.innerWidth < window.innerHeight && /presentationeditor/.test(location.pathname)) {
    try { localStorage.setItem('pe-mainmenu-width', '160'); } catch (e) {}
  }
  // ...and when the window turns portrait / narrow later (rotation, Split View), close it again through the panel's
  // own button (the editor's controller then keeps its state and the remembered setting in step). Only on a WIDTH
  // change: the keyboard changes the height alone, and a panel the user opened must not shut while they type.
  if (TABLET) {
    var lastW = window.innerWidth, rmTimer = 0;
    window.addEventListener('resize', function () {
      clearTimeout(rmTimer);
      rmTimer = setTimeout(function () {
        var w = window.innerWidth;
        if (w === lastW) return;
        lastW = w;
        if (!narrowWindow()) return;
        closeRightPanel();
      }, 300);
    });
  }
  // Collapse the right settings panel to its button column through the editor's RightMenu controller (the same
  // clearSelection the editors call themselves) and remember it like a user's close. Fallback: the active side button.
  function closeRightPanel() {
    var btn = document.querySelector('#right-menu .btn.active');      // only the editor frame has the panel
    if (!btn || !btn.offsetParent) return;                            // already closed / not an editor frame
    var apps = { de: window.DE, pe: window.PE, sse: window.SSE, pdfe: window.PDFE };
    for (var p in apps) {
      var ctl = null;
      try { ctl = apps[p] && apps[p].getController && apps[p].getController('RightMenu'); } catch (e) {}
      if (ctl && ctl.rightmenu && ctl.rightmenu.clearSelection) {
        try {
          ctl.rightmenu.clearSelection();
          Common.localStorage.setItem(p + '-hide-right-settings', 1);
          Common.Utils.InternalSettings.set(p + '-hide-right-settings', true);
          return;
        } catch (e) { log('right panel', e); }
      }
    }
    try { btn.click(); } catch (e) { log('right panel', e); }
  }

  // Save As / Download As (File menu format tiles, Ctrl+Shift+S): a COPY in a format the user picks, handed to the
  // share sheet; the original file is never touched. Only formats the on-device converter writes correctly are offered - checked by
  // converting the EN + AR store samples to each one and back (all text kept; OOXML templates get their own content
  // type only when x2t is told the format code). Left out on purpose: PDF / PDF/A / pictures / HTML / EPUB / FB2 / MD
  // (x2t-wasm cannot write them yet), TXT and CSV (this WebAssembly build writes Arabic as broken single bytes), ODS /
  // OTS (its writer drops header cells). Codes = Asc.c_oAscFileType = x2t's AVS_OFFICESTUDIO_FILE_* values.
  var SAVE_AS = {
    documenteditor: [['docx', 0x41], ['dotx', 0x4c], ['odt', 0x43], ['ott', 0x4f], ['rtf', 0x44]],
    spreadsheeteditor: [['xlsx', 0x101], ['xltx', 0x106]],
    presentationeditor: [['pptx', 0x81], ['potx', 0x87], ['ppsx', 0x84], ['odp', 0x83], ['otp', 0x8a]]
  };
  function saveAsFormats() {
    var m = /\/(documenteditor|spreadsheeteditor|presentationeditor)\//.exec(location.pathname);
    return m ? SAVE_AS[m[1]] : [];
  }
  function saveAsTiles() {
    var f = saveAsFormats();
    if (!f.length) return '';
    return '#panel-saveas .format-item:not(:has(' + f.map(function (x) { return '.btn-doc-format[format="' + x[1] + '"]'; }).join(',') +
      ')){display:none!important}';
  }

  (function hideDesktopOnly() {
    // language / share / account are in the app's own top bar on iOS: the editors' header cluster is not needed
    var css = '#xr-b-ctx,#xr-designs-launch,#xr-design-ov,#xr-hdr-btns,#xr-acct-menu{display:none!important}' +
              // the editors' title row (Save / Undo / Redo / quick-access "..." and the file name): the app's native top
              // bar holds Back, the name with its Edited / Saved line, Undo / Redo and Save (plan M4a), so the row goes
              // on every device - about 44 pt more page. A hidden layout item takes no height (VBoxLayout skips it) and
              // phoneHeights sets its stored height to 0 for the File menu's offset.
              '#app-title{display:none!important}' +
              // the File tab on touch: its "get this file somewhere" entries are in the app's ⋯ menu (Share, Export,
              // Document info - plan M7b), and the rest of the backstage stays one tap away as ⋯ > All tools
              // (__xrAllTools). A trackpad / mouse keeps the tab (any-pointer:fine).
              '@media not all and (any-pointer:fine){.toolbar .tabs .ribtab:has(>a[data-tab="file"]){display:none!important}}' +
              // File menu: recent files live on the app's home screen; "Suggest a Feature" opens a desktop form
              '#fm-btn-recent,#fm-btn-suggest{display:none!important}' +
              // Slides' native Present (plan S4, __xrPresent): the app's full-screen overlay takes the taps, swipes and
              // its own close button, so the slide show's web control bar is not shown while it runs
              'body.xr-native-present #pe-preview .preview-controls{display:none!important}' +
              // File menu entries that would do nothing here (each checked in web-apps FileMenu + Desktop.js):
              // Open sends 'editor:event file:open', which the app has no handler for (files open from the home
              // screen); Print / Print preview call AscDesktopEditor.Print, a no-op without a printer bridge (M7b);
              // Spreadsheets' "Export to PDF" asks for a PDF, which the on-device converter cannot write yet
              '#fm-btn-local-open,#fm-btn-print,#fm-btn-print-with-preview,#fm-btn-export-pdf{display:none!important}' +
              // PDFs are saved in place by the PDF editor (savePdf): no "Download As" / "Save As" copy to offer there
              (/pdfeditor/.test(location.pathname) ? '#fm-btn-download,#fm-btn-save-desktop,#panel-saveas{display:none!important}' :
              // "Download As" format tiles: only the formats Save As really writes (SAVE_AS below); the rest are hidden
              saveAsTiles());
    // phones: the status bar keeps what a finger needs (page/slide count, Present, zoom); the text-language picker,
    // spell-check toggle and fit-to-page/width icons go (pinch and the zoom buttons cover fitting)
    // (PHONE = the compact design: an iPhone or a narrow window, plan S6 - no longer the screen size)
    if (PHONE) {
      // header: 46 pt tabs with 16 pt labels (the title row is hidden above: the app's top bar replaces it)
      css += '.toolbar .tabs>ul>li>a,.toolbar .tabs .ribtab>a{font-size:15px!important;line-height:46px!important;height:46px!important;' +
          'padding:0 12px!important}' +
        '.toolbar .box-tabs,.toolbar .tabs{height:46px!important}' +
        '.toolbar .tabs a{outline:none!important}' +
        // the ribbon: a tapped tab drops its panel over the page; on a phone every group of the tab wraps into rows
        // (nothing hidden in an overflow menu, nothing clipped - menus open in full), buttons 1.3x
        '.toolbar .box-controls{zoom:1.3;overflow:visible!important;height:auto!important;display:flex!important;' +
          'flex-wrap:wrap!important;align-items:flex-start;padding-bottom:6px}' +
        '.toolbar .box-controls>.panel.static{display:flex!important;flex-wrap:wrap}' +
        '.toolbar .box-panels{width:100%!important;flex:1 1 100%!important;min-width:0}' +
        '.toolbar .box-panels>.panel.active{display:flex!important;flex-wrap:wrap!important;width:auto!important;' +
          'row-gap:6px;align-items:flex-start}' +
        '.toolbar .box-panels>.panel.active>*{float:none!important}' +
        '.toolbar .box-panels>.panel.active>.separator{display:none!important}' +
        '.toolbar .box-panels .more-box{display:none!important}' +
        '.toolbar .box-panels .group.field-styles{height:54px!important;position:relative!important;min-width:160px}' +
        '.toolbar .box-panels .group.field-styles>.combo-dataview{position:relative!important;top:0!important;left:0!important}' +
        '.toolbar.folded .box-controls{box-shadow:0 8px 20px rgba(0,0,0,.18)}' +
        '.toolbar .tabs .scroll{line-height:46px!important;height:46px!important;background:transparent!important}' +
        // ⋯ > Find on a phone opens the editor's search bar: its "open the Find panel" buttons lead to the left panel,
        // which phones do not have (Slides keep it)
        (/presentationeditor/.test(location.pathname) ? '' : '#search-bar-open-panel,#search-bar-open-panel-redact{display:none!important}');
      // phones: an iOS-style bottom bar - 50 pt tall, 44 pt round buttons, the page / slide count as a pill.
      // It keeps what a finger needs (count, Present, previous / next page, zoom - +, sheet tabs); the text-language
      // picker, spell check, word count, track-changes toggle, select / hand tools and fit icons go (their features
      // stay in the ribbon tabs). Set before the editor measures its layout (the status bar height is read once).
      var hide = ['btn-cnt-lang', 'btn-doc-lang', 'btn-doc-spell', 'btn-zoom-topage', 'btn-zoom-towidth', 'status-label-zoom',
                  'label-zoom', 'slot-status-btn-info', 'status-btn-multiple-pages', 'btn-doc-review', 'label-action',
                  'status-btn-select-tool', 'status-btn-hand-tool', 'status-label-action'];
      css += hide.map(function (id) { return '#statusbar #' + id; }).join(',') + '{display:none!important}' +
        'body{--statusbar-height:50px!important}' +
        '#statusbar{height:50px!important;border-top:.5px solid var(--xr-sep,rgba(0,0,0,.12))!important}' +
        '#statusbar>.statusbar{height:50px!important;align-items:center!important;padding:0 10px!important;box-sizing:border-box}' +
        '#statusbar .status-group{display:flex;align-items:center;height:50px!important;gap:6px}' +
        '#statusbar .status-group.cnt-flex-center{justify-content:flex-end;flex:1 1 auto}' +
        '#statusbar .separator{display:none!important}' +
        '#statusbar .btn-toolbar{min-width:44px!important;height:40px!important;border-radius:12px!important;' +
          'align-items:center;justify-content:center;background:rgba(127,127,127,.12)!important}' +
        '#statusbar .btn-toolbar:not([style*="none"]){display:inline-flex}' +
        '#statusbar .btn-toolbar .icon{transform:scale(1.35)}' +
        '#statusbar label{font-size:15px!important;font-weight:600!important;line-height:36px!important;height:36px!important;' +
          'padding:0 14px!important;border-radius:18px;background:rgba(127,127,127,.12);margin:0!important}' +
        // Slides: the Present button as a proper pill
        '#statusbar #slot-status-btn-preview .btn-toolbar{background:transparent!important;min-width:0!important}' +
        '#statusbar #slot-status-btn-preview .dropdown-toggle{display:none!important}' +
        // (a true capsule: 36 pt high, radius 18)
        '#statusbar #slot-status-btn-preview .btn:not(.dropdown-toggle){height:36px!important;border-radius:18px!important;' +
          'padding:0 16px!important;font-size:15px!important;font-weight:600!important}' +
        // Slides fit the screen by themselves: no zoom buttons next to Present and the slide count
        (/presentationeditor/.test(location.pathname) ? '#statusbar #btn-zoom-down,#statusbar #btn-zoom-up{display:none!important}' : '') +
        // Spreadsheets: the sheet tabs need the room (no tab-scroll arrows or zoom; the tabs scroll by swiping)
        (/spreadsheeteditor/.test(location.pathname) ? '#statusbar #status-btn-tabback,#statusbar #status-btn-tabnext,' +
          '#statusbar #status-zoom-box,#statusbar #status-tabs-scroll{display:none!important}' +
          '#statusbar #status-addtabs-box{flex:0 0 auto!important;padding:0 6px 0 0!important}' : '') +
        // PDF: pages change by scrolling; the previous / next arrows make room for zoom
        (/pdfeditor/.test(location.pathname) ? '#statusbar #slot-status-btn-prev,#statusbar #slot-status-btn-next{display:none!important}' : '') +
        // Excel: bigger sheet tabs
        '#statusbar #status-sheets-bar li>span,#statusbar #status-sheets-bar li a{line-height:40px!important;height:40px!important;font-size:15px!important;padding:0 14px!important}';
    } else if (TABLET) {
      // iPad: the full ribbon fits; rows and the status bar get touch-sized (40 pt rows, 50 pt status bar, 44 pt
      // buttons) in the same iOS style
      var SSE = /spreadsheeteditor/.test(location.pathname);
      css += '.toolbar .tabs>ul>li>a,.toolbar .tabs .ribtab>a{font-size:14px!important;line-height:40px!important;height:40px!important;' +
          'padding:0 14px!important}' +
        '.toolbar .box-tabs,.toolbar .tabs{height:40px!important}' +
        '.toolbar .tabs a{outline:none!important}' +
        '.toolbar .tabs .scroll{line-height:40px!important;height:40px!important;background:transparent!important}' +
        '.toolbar .box-controls .btn-toolbar{min-width:30px}' +
        // the ribbon's own height rule is "tabs row + controls row" with the stock 28 / 32 px tabs row (a less constant,
        // not a variable). The 40 pt tabs above took 8-12 px from the controls row, so the bottom of "Edit PDF" and
        // the second row of small icons were cut off: give the box the 40 pt row plus the full controls row
        // (fitRibbon below makes the layout reserve the same height, so nothing lies over the page)
        '.toolbar:not(.folded),.top-title>.toolbar:not(.folded),.toolbar.folded.expanded,.top-title>.toolbar.folded.expanded{' +
          'height:calc(40px + var(--toolbar-height-controls,66px))!important}' +
        '.toolbar.folded:not(.expanded),.top-title>.toolbar.folded:not(.expanded){height:40px!important}' +
        '#statusbar #btn-cnt-lang,#statusbar #btn-doc-lang,#statusbar #btn-doc-spell,#statusbar #btn-zoom-topage,' +
          '#statusbar #btn-zoom-towidth,#statusbar #status-btn-select-tool,#statusbar #status-btn-hand-tool{display:none!important}' +
        // labels the editors leave empty (the "action" label, a blank page counter) drew as empty grey pills
        // (:empty only - the same labels carry real status text, e.g. a save or recalculation message, when set)
        '#statusbar label:empty{display:none!important}' +
        'body{--statusbar-height:50px!important}' +
        '#statusbar{height:50px!important;border-top:.5px solid var(--xr-sep,rgba(0,0,0,.12))!important}' +
        // the iPadOS window-resize corner sits at the bottom RIGHT (in Arabic too): keep 28 pt free there. The bar is
        // made the positioning box so the spreadsheet's absolutely placed zoom / sheet boxes respect that margin.
        '#statusbar>.statusbar{height:50px!important;align-items:center!important;padding:0 12px!important;box-sizing:border-box;' +
          'position:relative;margin-right:28px!important}' +
        '#statusbar .separator{display:none!important}' +
        '#statusbar .btn-toolbar{min-width:44px!important;height:44px!important;border-radius:10px!important;' +
          'align-items:center;justify-content:center}' +
        '#statusbar .btn-toolbar .icon{transform:scale(1.2)}' +
        '#statusbar #slot-status-btn-preview .btn:not(.dropdown-toggle){height:36px!important;border-radius:18px!important;' +
          'padding:0 14px!important;font-size:14px!important;font-weight:600!important}' +
        (!SSE ?
          // Word / Slides / PDF: flex groups, the count pill at the start, zoom at the end
          '#statusbar .status-group{display:flex;align-items:center;height:50px!important;gap:6px}' +
          '#statusbar .status-group.cnt-flex-center{justify-content:flex-end;flex:1 1 auto}' +
          '#statusbar label{font-size:14px!important;font-weight:600!important;line-height:34px!important;height:34px!important;' +
            'padding:0 12px!important;border-radius:17px;background:rgba(127,127,127,.12);margin:0!important}'
        :
          // Spreadsheets lay their status bar out themselves: the sheet tabs sit in an absolutely placed box between
          // the tab buttons and the zoom box, its offsets measured from those boxes' widths. Growing the boxes
          // (flex:1 like the other editors) pushed the tabs to zero width and the zoom box over + / list.
          // So: no flex growth here; the scroll arrows go (tabs scroll by swiping) with a zero width the measurement
          // reads; + and the sheet list are 44 pt; tabs 40 pt with 15 px text and a 2 pt underline on the active one.
          // (a trackpad / mouse keeps the arrows: any-pointer:fine; VoiceOver uses the sheet list button)
          '@media not all and (any-pointer:fine){#statusbar #status-tabs-scroll{display:none!important;width:0!important;padding:0!important}}' +
          '#statusbar #status-addtabs-box{display:flex!important;align-items:center;gap:4px;padding:0 6px!important;flex:0 0 auto!important;' +
            'height:50px!important}' +
          '#statusbar #status-zoom-box{display:flex!important;align-items:center;gap:6px;height:50px!important}' +
          '#statusbar #status-zoom-box .btn-toolbar{margin:0!important}' +
          '#statusbar #status-label-zoom{font-size:14px!important;font-weight:600!important;line-height:34px!important;height:34px!important;' +
            'padding:0 12px!important;border-radius:17px;background:rgba(127,127,127,.12);margin:0!important;display:inline-block}' +
          '#statusbar #status-sheets-bar li>span{font-size:15px!important;line-height:40px!important;height:40px!important;' +
            'margin-top:5px!important;padding-top:0!important;padding-bottom:0!important}' +
          '#statusbar #status-sheets-bar li:not(.icon-visible)>span{padding-left:14px!important;padding-right:14px!important}' +
          '#statusbar #status-sheets-bar li.active>span,#statusbar #status-sheets-bar li.selected>span{' +
            'box-shadow:inset 0 -2px 0 var(--highlight-toolbar-tab-underline-spreadsheet,#1E9E5A)!important}') +
        // plan S6 live resize: an iPad editor opened full width, then narrowed (Split View / Slide Over / Stage
        // Manager) keeps its tablet design; only the tab row tightens so more tabs fit beside each other (the right
        // panel closes through narrowWindow above; the ribbon's own overflow takes the groups that no longer fit)
        'html.xr-narrow:not(.xr-compact) .toolbar .tabs>ul>li>a,html.xr-narrow:not(.xr-compact) .toolbar .tabs .ribtab>a{' +
          'padding:0 9px!important;font-size:13px!important}';
    }
    var add = function () {
      if (document.getElementById('xr-host-css')) return;
      var s = document.createElement('style'); s.id = 'xr-host-css'; s.textContent = css;
      (document.head || document.documentElement).appendChild(s);
    };
    if (document.documentElement) add();
    document.addEventListener('DOMContentLoaded', add);
  })();

  // plan S3: spreadsheets on touch. The status bar's Average / Count / Sum box goes: the app's native Sum capsule
  // shows the selection's total and opens a sheet with Sum, Average, Min, Max and Count (a trackpad / mouse keeps the
  // box). Phones: the formula bar is 44 pt with 17 px text (17 px also keeps WebKit from zooming the page when the
  // field takes focus) and the name box is a 36 pt "A1" chip; a tap on the chip selects its text, so the address
  // typed next replaces it (Return goes there: the editor's own name-box handler). The bar's height is the editor's
  // own --celleditor-height token, read when it lays out, so this is set before that (as the status bar height is).
  // The named-ranges arrow beside the name box goes on phones (Formula tab > Named ranges keeps the feature).
  (function sheetTouch() {
    if (!/spreadsheeteditor/.test(location.pathname)) return;
    var css = '@media not all and (any-pointer:fine){#statusbar #status-math-box{display:none!important}}';
    if (PHONE) {                                   // the compact design (plan S6)
      css += 'body{--celleditor-height:44px!important;--celleditor-line-height:24px!important}' +
        '#cell-editing-box .ce-group-name{display:flex!important;align-items:center;height:44px!important}' +
        '#cell-editing-box #ce-cell-name{width:76px!important;height:36px!important;margin:0 4px!important;padding:0 8px!important;' +
          'border:0 none!important;border-radius:18px!important;box-shadow:none!important;background:rgba(127,127,127,.14)!important;' +
          'font-size:17px!important;font-weight:600!important;line-height:36px!important;text-align:center!important;' +
          'direction:ltr!important;box-sizing:border-box}' +
        '#cell-editing-box #ce-cell-name-menu{display:none!important}' +
        '#cell-editing-box #ce-func-label{height:44px!important;width:36px!important;margin:0!important;border-bottom:0 none!important}' +
        '#cell-editing-box .ce-group-content{margin:0 0 0 120px!important}' +
        '.rtl #cell-editing-box .ce-group-content{margin:0 120px 0 0!important}' +
        '#cell-editing-box #ce-cell-content{font-size:17px!important;line-height:24px!important;padding-top:10px!important}' +
        '#ce-btn-expand{height:44px!important}';
    }
    var add = function () {
      if (document.getElementById('xr-sheet-css')) return;
      var s = document.createElement('style'); s.id = 'xr-sheet-css'; s.textContent = css;
      (document.head || document.documentElement).appendChild(s);
    };
    if (document.documentElement) add();
    document.addEventListener('DOMContentLoaded', add);
    // the chip: select its whole text once iOS has placed the caret for the tap (focus events only, never typing)
    document.addEventListener('focusin', function (e) {
      var t = e.target;
      if (!t || t.id !== 'ce-cell-name') return;
      setTimeout(function () { try { if (document.activeElement === t) t.setSelectionRange(0, t.value.length); } catch (x) {} }, 80);
    }, true);
  })();

  // 20.3 (M6): neutral, coherent editor chrome on every device. The engine's own modern themes (theme-white /
  // theme-night, picked by "same as system" above) do the layout; this only re-points their colour TOKENS, so every
  // panel, menu and the canvas (asc_setSkin reads the same tokens) stay consistent and a live light/dark switch just
  // swaps the token set - nothing here fights individual elements. Surfaces are the iOS bar colours, no coloured
  // header slab; the kind accent (Xrero's own token file, not Office's hex values) appears only as the active tab's
  // underline; Xrero teal is the primary-button tint; the chrome uses the system font (never the canvas: the page is
  // drawn by sdkjs with the document's fonts). Selectors carry :root + :is(...) so they outrank the theme blocks
  // (":root .theme-white"). Static CSS only - nothing runs while typing.
  (function neutralChrome() {
    var K = ':root body:is(.theme-white,.theme-night)';
    var css =
      // light tokens (labels: iOS label / secondaryLabel; accents >= 3:1 on the bar for the underline; every filled
      // button's label >= 4.5:1 on its fill: white on the tint 5:1 / 6.7:1 (pressed), white on --xr-present 4.6:1;
      // dark mode: BLACK labels on the light tints, 9:1 and more - white there was only 2.3:1)
      ':root body.theme-white{--xr-bar:#F9F9F9;--xr-canvas:#F2F2F7;--xr-label:#000;--xr-label2:rgba(60,60,67,.75);' +
        '--xr-sep:rgba(60,60,67,.29);--xr-tint:#1F7A8C;--xr-tint-hi:#196575;--xr-on-accent:#fff;' +
        '--xr-doc:#2F6BD8;--xr-sheet:#1E9E5A;--xr-slide:#E0612F;--xr-present:#C4502A;--xr-pdf:#C62828}' +
      ':root body.theme-night{--xr-bar:#1C1C1E;--xr-canvas:#000;--xr-label:#fff;--xr-label2:rgba(235,235,245,.7);' +
        '--xr-sep:rgba(84,84,88,.65);--xr-tint:#5CB8C9;--xr-tint-hi:#7ACBD8;--xr-on-accent:#000;' +
        '--xr-doc:#7AA7F0;--xr-sheet:#4CC38A;--xr-slide:#FF8A65;--xr-present:#FF8A65;--xr-pdf:#FF6B6B}' +
      K + '{' +
        ['document', 'spreadsheet', 'presentation', 'pdf', 'visio'].map(function (k) { return '--toolbar-header-' + k + ':var(--xr-bar)!important'; }).join(';') + ';' +
        [['document', 'doc'], ['spreadsheet', 'sheet'], ['presentation', 'slide'], ['pdf', 'pdf'], ['visio', 'doc']].map(function (k) {
          return '--highlight-toolbar-tab-underline-' + k[0] + ':var(--xr-' + k[1] + ')!important;' +
                 '--highlight-header-tab-underline-' + k[0] + ':var(--xr-' + k[1] + ')!important';
        }).join(';') + ';' +
        '--background-toolbar:var(--xr-bar)!important;--background-toolbar-tab:var(--xr-bar)!important;' +
        '--background-statusbar:var(--xr-bar)!important;--border-toolbar-active-panel-top:var(--xr-bar)!important;' +
        '--border-toolbar:var(--xr-sep)!important;--border-divider:var(--xr-sep)!important;' +
        '--text-toolbar-header:var(--xr-label)!important;' +
        '--toolbar-tab-line-height:2.5px!important;--toolbar-tab-line-radius:1.25px!important;' +
        '--canvas-background:var(--xr-canvas)!important;--canvas-content-background:#fff!important;' +
        '--background-primary-dialog-button:var(--xr-tint)!important;--background-accent-button:var(--xr-tint)!important;' +
        '--highlight-primary-dialog-button-hover:var(--xr-tint-hi)!important;--highlight-primary-dialog-button-pressed:var(--xr-tint-hi)!important;' +
        '--border-control-focus:var(--xr-tint)!important;--border-preview-select:var(--xr-tint)!important;' +
        '--font-family-base-custom:-apple-system,system-ui,"SF Arabic","Geeza Pro",sans-serif!important}' +
      // Arabic: the engine sets its own Arabic UI font on .rtl-font[applang=ar] - the same system font there
      ':root .rtl-font[applang]{--font-family-base-custom:-apple-system,system-ui,"SF Arabic","Geeza Pro",sans-serif!important}' +
      // tabs: text labels in the secondary label colour, the active one in the label colour (its underline: the kind
      // accent through the tokens above)
      K + ' .toolbar .tabs .ribtab>a{font-weight:500!important;color:var(--xr-label2)!important}' +
      K + ' .toolbar .tabs .ribtab.active>a{color:var(--xr-label)!important}' +
      // Slides' Present (the Windows build paints it Office red with a 6 px radius): the editor's single primary
      // action = the Slides accent as a true capsule (a deeper shade of it in light mode, so the white label reaches
      // 4.5:1); dark label on the light dark-mode accent (contrast)
      K + ' .xr-present-btn{background:var(--xr-present)!important;border-radius:18px!important;height:36px!important;' +
        'display:inline-flex!important;align-items:center}' +
      K + ' .xr-present-btn:hover{background:var(--xr-present)!important;filter:brightness(.92)}' +
      K + ' .xr-present-label{color:var(--xr-on-accent)!important;font-family:inherit!important}' +
      K + ' .xr-present-btn .dropdown-toggle .caret{border-top-color:var(--xr-on-accent)!important}' +
      // primary dialog buttons (OK / Insert / Replace ...) on the teal tint: the engine's label is --text-inverse
      // (white in both themes) - the label follows the tint instead (black on the light dark-mode teal)
      K + ' .btn.primary,' + K + ' .btn.primary:hover,' + K + ' .btn.primary:active,' + K + ' .btn.primary.active{color:var(--xr-on-accent)!important}' +
      // the editor's own theme picker (Settings > Appearance): the app follows iOS and sets the theme on every open,
      // so a choice there would not stick - not offered (tab style / background are fixed in xr-editor.html)
      K + ' #panel-settings :is(tr.appearance,tr.themes,tr.tab-style,tr.tab-background,tr.divider-group:has(+tr.appearance)){display:none!important}' +
      // touch: no < > scroll arrows on the tab row - it scrolls under the finger, with a soft 24 px fade at both ends.
      // (a trackpad / mouse keeps the arrows: any-pointer:fine)
      '@media not all and (any-pointer:fine){' +
        '.toolbar .tabs .scroll{display:none!important}' +
        '.toolbar .tabs>ul{overflow-x:auto!important;overflow-y:hidden!important;scrollbar-width:none;' +
          'padding-left:12px!important;padding-right:12px!important;' +
          '-webkit-mask-image:linear-gradient(to right,transparent 0,#000 24px,#000 calc(100% - 24px),transparent 100%);' +
          'mask-image:linear-gradient(to right,transparent 0,#000 24px,#000 calc(100% - 24px),transparent 100%)}' +
        '.toolbar .tabs>ul::-webkit-scrollbar{display:none}}';
    var add = function () {
      if (document.getElementById('xr-chrome-css')) return;
      var s = document.createElement('style'); s.id = 'xr-chrome-css'; s.textContent = css;
      (document.head || document.documentElement).appendChild(s);
    };
    if (document.documentElement) add();
    document.addEventListener('DOMContentLoaded', add);
  })();

  // ONLYOFFICE "New: Paste options / Multipage view / ..." tips: never in Xrero. The editors show a tip unless
  // localStorage holds its "<de|sse|pe>-help-tip-<name>" key -> report every such key as already seen.
  (function noFeatureTips() {
    var re = /-help-tip-/;
    try {
      var gi = Storage.prototype.getItem;
      Storage.prototype.getItem = function (k) { return re.test(String(k)) ? '1' : gi.apply(this, arguments); };
    } catch (e) {}
    var n = 0, t = setInterval(function () {               // also the editors' in-memory store (no localStorage case)
      var ls = window.Common && Common.localStorage;
      if (ls && ls.getItem && !ls.getItem.__xr) {
        var g = ls.getItem;
        ls.getItem = function (k) { return re.test(String(k)) ? '1' : g.apply(this, arguments); };
        ls.getItem.__xr = true;
      }
      if (++n > 1200) clearInterval(t);
    }, 25);
  })();

  // Touch devices: when the keyboard opens, WebKit scrolls the page to reveal the editors' hidden input field and
  // the whole editor slides sideways. Pin that field to the corner and keep the page itself from scrolling.
  (function pinForTouch() {
    if (!(navigator.maxTouchPoints > 0)) return;
    var css = 'html,body{overflow:hidden!important;overscroll-behavior:none}' +
              '#area_id_parent{position:fixed!important;left:0!important;top:0!important}';
    var add = function () {
      if (document.getElementById('xr-touch-css')) return;
      var s = document.createElement('style'); s.id = 'xr-touch-css'; s.textContent = css;
      (document.head || document.documentElement).appendChild(s);
    };
    if (document.documentElement) add();
    document.addEventListener('DOMContentLoaded', add);
    var reset = function () { if (window.scrollX || window.scrollY) window.scrollTo(0, 0); };
    window.addEventListener('scroll', reset, { passive: true });
    if (window.visualViewport) window.visualViewport.addEventListener('scroll', reset, { passive: true });
  })();

  function editor() { return (window.Asc && window.Asc.editor) || window.editor; }
  function ext(name) { var m = /\.([A-Za-z0-9]+)$/.exec(name || ''); return m ? m[1].toLowerCase() : 'docx'; }

  // ---------------------------------------------------------------- state channel (engine -> native controls)
  // The app's own controls (top bar, keyboard bar, menus) show the editor's state: undo / redo available, modified /
  // saved, what is selected, bold / italic / underline, alignment, paragraph direction, list, title. The engine reports
  // these through callbacks that ALSO fire on caret moves and while typing, so this is built for the keystroke path:
  //  - every handler is O(1): it reads the callback's value and calls hub.set(key, value), a compare that returns
  //    at once when nothing changed (typing in one paragraph changes nothing after the first key);
  //  - a change goes into `pending`, and at most ONE requestAnimationFrame per frame posts the whole diff to the app
  //    as one 'state' command (JSON object of the changed keys only). Nothing is posted from inside a callback;
  //  - each callback is timed (hub.on). Budget: under 0.2 ms on average. WebKit's clock is coarse (it may round to
  //    1 ms), so a single reading means little, but the average over many callbacks is still a fair estimate - the
  //    CI bridge check reads it through window.__xrState() and fails above the budget.
  // Keys and values (EditorState.swift mirrors them): canUndo, canRedo, modified, saved (booleans); bold, italic,
  // underline (booleans); align 'left'|'center'|'right'|'justify'|'distributed'|'none'; direction 'ltr'|'rtl';
  // list 'none'|'bullet'|'number'; selection 'text'|'table'|'image'|'shape'|'chart'|'equation'|'header'|'slide'|
  // 'cells'|'none'; title (string); Word only (Aa format sheet): font (string), size (points), strike (boolean),
  // style (paragraph style name), spacing (line multiple, -1 = other), color ('auto' or 'RRGGBB').
  // Engine constants are read by name (Asc.* / AscCommon.*, listed in xr-contract.json).
  var hub = (function () {
    var state = {}, pending = null, cost = { n: 0, ms: 0, max: 0 }, failed = {};
    // the next frame; and a 250 ms timer as well, because a page that is not on screen gets no frames (WebKit pauses
    // requestAnimationFrame) and the app must still learn the state. Whichever comes first posts; the other finds
    // nothing pending.
    var frame = function (f) { if (window.requestAnimationFrame) window.requestAnimationFrame(f); setTimeout(f, 250); };
    var now = (window.performance && performance.now) ? function () { return performance.now(); } : Date.now;
    function flush() {
      var d = pending; pending = null;
      if (d && H.command) H.command('state', JSON.stringify(d));
    }
    function set(k, v) {
      if (state[k] === v) return;
      state[k] = v;
      if (!pending) { pending = {}; frame(flush); }
      pending[k] = v;
    }
    // an engine callback with its time measured; its errors are logged once and never reach the engine
    function on(api, name, fn) {
      api.asc_registerCallback(name, function () {
        var t = now();
        try { fn.apply(null, arguments); } catch (e) { if (!failed[name]) { failed[name] = 1; log('state', name, e && e.message || e); } }
        var dt = now() - t;
        cost.n++; cost.ms += dt; if (dt > cost.max) cost.max = dt;
      });
    }
    // CI / debugging: the current state and the measured callback cost (never called by the editor itself)
    window.__xrState = function () { return JSON.stringify({ state: state, n: cost.n, ms: cost.ms, max: cost.max }); };
    // the last value of a key (read on a tap only, e.g. the edit menu's Bold / Italic toggles)
    function get(k) { return state[k]; }
    return { set: set, on: on, get: get };
  })();

  var ALIGN = null, SEL_RANK = { chart: 7, image: 6, shape: 5, table: 4, equation: 3, text: 2, header: 1, slide: 0 };
  function alignName(v) {
    if (!ALIGN) {               // built once from the engine's own constants (AscCommon.align_*)
      var C = window.AscCommon || {};
      ALIGN = {};
      ALIGN[C.align_Left] = 'left'; ALIGN[C.align_Center] = 'center'; ALIGN[C.align_Right] = 'right';
      ALIGN[C.align_Justify] = 'justify'; ALIGN[C.align_Distributed] = 'distributed';
    }
    return (v == null ? null : ALIGN[v]) || 'none';
  }
  // asc_onFocusObject: the list of what the caret / selection is in (paragraph, table, image ...); the most specific wins
  function selectionKind(objs) {
    var E = window.Asc && Asc.c_oAscTypeSelectElement, best = 'none';
    if (!E || !objs) return best;
    for (var i = 0; i < objs.length; i++) {
      var t = objs[i].get_ObjectType(), k = null;
      if (t === E.Paragraph || t === E.Hyperlink) k = 'text';
      else if (t === E.Table) k = 'table';
      else if (t === E.Image) {                 // Word: pictures, shapes and charts all come as Image
        var v = objs[i].get_ObjectValue();
        k = v && v.get_ChartProperties && v.get_ChartProperties() ? 'chart' : v && v.get_ShapeProperties && v.get_ShapeProperties() ? 'shape' : 'image';
      }
      else if (t === E.Shape) k = 'shape';
      else if (t === E.Chart) k = 'chart';
      else if (t === E.Math) k = 'equation';
      else if (t === E.Header) k = 'header';
      else if (t === E.Slide) k = 'slide';
      if (k && (best === 'none' || SEL_RANK[k] > SEL_RANK[best])) best = k;
    }
    return best;
  }
  // Word's list state (the same reads the editor's own Bullets / Numbering buttons make); the format is looked up
  // only when the list or its level changes, not on every caret move inside one list
  var listKey = null, listKind = 'none';
  function wordList(api) {
    var id = api.asc_GetCurrentNumberingId();
    if (id === null || id === undefined) { listKey = null; return 'none'; }
    var lvl = api.asc_GetCurrentNumberingLvl(), key = id + ':' + lvl;
    if (key !== listKey) {
      listKey = key;
      var F = Asc.c_oAscNumberingFormat, f = api.asc_GetNumberingPr(id).get_Lvl(lvl).get_Format();
      listKind = (f === F.Bullet || f === F.None) ? 'bullet' : 'number';
    }
    return listKind;
  }
  var styleNames = [];
  // The Aa sheet's style row (plan S1; on a tap only): the paragraph style by name, matched without regard to case
  window.__xrStyle = function (name) {
    var api = window.__xrApi, want = String(name).toLowerCase(), hit = null;
    if (!api) return 'no editor';
    for (var i = 0; i < styleNames.length && !hit; i++) if (styleNames[i].toLowerCase() === want) hit = styleNames[i];
    api.put_Style(hit || String(name));
    return hit ? 'ok' : 'ok (not in the style list)';
  };
  function watchState(api) {
    var cells = /spreadsheeteditor/.test(location.pathname), word = /documenteditor/.test(location.pathname);
    hub.on(api, cells ? 'asc_onCanUndoChanged' : 'asc_onCanUndo', function (v) { hub.set('canUndo', !!v); });
    hub.on(api, cells ? 'asc_onCanRedoChanged' : 'asc_onCanRedo', function (v) { hub.set('canRedo', !!v); });
    if (cells) {
      hub.on(api, 'asc_onSelectionChanged', function (info) {
        var S = Asc.c_oAscSelectionType, t = info.asc_getSelectionType();
        hub.set('selection', t === S.RangeImage ? 'image' : (t === S.RangeChart || t === S.RangeChartText) ? 'chart' :
          (t === S.RangeShape || t === S.RangeShapeText) ? 'shape' : 'cells');
        var x = info.asc_getXfs();
        if (!x) return;
        hub.set('bold', x.asc_getFontBold() === true);
        hub.set('italic', x.asc_getFontItalic() === true);
        hub.set('underline', x.asc_getFontUnderline() === true);
        hub.set('align', alignName(x.asc_getHorAlign()));
      });
      // plan S3: the A1 chip's address, the Sum capsule's figures and whether a cell is being edited (the formula
      // keys). The engine sends these on selection changes, not per keystroke; each handler stays O(1).
      hub.on(api, 'asc_onSelectionNameChanged', function (info) {
        hub.set('cell', typeof info === 'string' ? info : (info && info.asc_getName ? String(info.asc_getName()) : ''));
      });
      hub.on(api, 'asc_onSelectionMathChanged', function (m) {
        // one string, so the hub's compare stays one comparison: count|numbers|sum|average|min|max, the values as the
        // engine formats them for its own status bar (the app re-formats plain numbers for the capsule)
        hub.set('math', m ? [m.asc_getCount(), m.asc_getCountNumbers(), m.asc_getSum(), m.asc_getAverage(), m.asc_getMin(),
          m.asc_getMax()].map(function (v) { return v == null ? '' : String(v).replace(/\|/g, ' '); }).join('|') : '');
      });
      hub.on(api, 'asc_onEditCell', function (s) {
        var E = Asc.c_oAscCellEditorState;
        if (s === E.editStart) hub.set('cellEdit', true);
        else if (s === E.editEnd) hub.set('cellEdit', false);
      });
      return;
    }
    hub.on(api, 'asc_onBold', function (v) { hub.set('bold', !!v); });
    hub.on(api, 'asc_onItalic', function (v) { hub.set('italic', !!v); });
    hub.on(api, 'asc_onUnderline', function (v) { hub.set('underline', !!v); });
    hub.on(api, 'asc_onPrAlign', function (v) { hub.set('align', alignName(v)); });
    hub.on(api, 'asc_onTextDirection', function (rtl) { hub.set('direction', rtl ? 'rtl' : 'ltr'); });
    if (!word) hub.on(api, 'asc_onListType', function (v) {
      var t = v && v.get_ListType ? v.get_ListType() : -1;
      hub.set('list', t === 0 ? 'bullet' : t === 1 ? 'number' : 'none');
    });
    hub.on(api, 'asc_onFocusObject', function (objs) {
      hub.set('selection', selectionKind(objs));
      if (word) hub.set('list', wordList(api));
    });
    // Slides (plan S4): the app's native slide strip and Present mode follow the slide count, the current slide and
    // the slide show. These fire on a slide change / a show step only, never per keystroke (O(1) anyway).
    if (/presentationeditor/.test(location.pathname)) {
      hub.on(api, 'asc_onCountPages', function (n) { hub.set('slides', n | 0); });
      hub.on(api, 'asc_onCurrentPage', function (i) { hub.set('slide', i | 0); });
      // (also a show started from the editor's own Present pill: the app's overlay takes over, its web bar goes)
      hub.on(api, 'asc_onStartDemonstration', function () {
        hub.set('presenting', true);
        if (document.body) document.body.classList.add('xr-native-present');
      });
      hub.on(api, 'asc_onEndDemonstration', function () {
        hub.set('presenting', false);
        if (document.body) document.body.classList.remove('xr-native-present');
      });
      hub.on(api, 'asc_onDemonstrationSlideChanged', function (i) { hub.set('showSlide', i | 0); });
    }
    if (!word) return;
    // Word's text format for the Aa format sheet (plan S1): the same callbacks the ribbon's font / size / style /
    // line-spacing / colour controls listen to, each O(1) like the ones above
    hub.on(api, 'asc_onFontFamily', function (f) { hub.set('font', f && f.asc_getName ? String(f.asc_getName() || '') : ''); });
    hub.on(api, 'asc_onFontSize', function (v) { hub.set('size', typeof v === 'number' ? v : (parseFloat(v) || 0)); });
    hub.on(api, 'asc_onStrikeout', function (v) { hub.set('strike', !!v); });
    hub.on(api, 'asc_onParaStyleName', function (n) { hub.set('style', String(n || '')); });
    // only "multiple" spacing (Asc.linerule_Auto) has a value the sheet offers (1, 1.15, 1.5, 2); anything else is -1
    hub.on(api, 'asc_onParaSpacingLine', function (s) {
      var r = s && s.get_LineRule ? s.get_LineRule() : null, l = s && s.get_Line ? s.get_Line() : null;
      hub.set('spacing', (r === Asc.linerule_Auto && l != null) ? Math.round(l * 100) / 100 : -1);
    });
    // the document's own style names (the ribbon's style gallery list), so the sheet's "Heading 1" finds the
    // document's style whatever case its file stored it in ("heading 1"); kept here, never posted to the app
    hub.on(api, 'asc_onInitEditorStyles', function (p) {
      var m = p && p.get_MergedStyles ? p.get_MergedStyles() : [];
      styleNames = [];
      for (var i = 0; i < m.length; i++) styleNames.push(String(m[i].get_Name()));
    });
    hub.on(api, 'asc_onTextColor', function (c) {
      if (!c) return;
      hub.set('color', c.get_auto && c.get_auto() ? 'auto'
        : ((1 << 24) | (c.get_r() << 16) | (c.get_g() << 8) | c.get_b()).toString(16).slice(1).toUpperCase());
    });
  }

  // ---------------------------------------------------------------- x2t (WebAssembly) in a worker
  var worker = null, seq = 0, waiting = {};
  function x2t(name, data, to, mediaList, opts) {
    if (!worker) {
      worker = new Worker(H.x2tBase + 'x2t-worker.js?base=' + encodeURIComponent(H.x2tBase));
      worker.onmessage = function (e) { var w = waiting[e.data.id]; delete waiting[e.data.id]; w && (e.data.ok ? w.ok(e.data) : w.fail(new Error(e.data.error))); };
      worker.onerror = function (e) { log('x2t worker error', e.message); };
    }
    opts = opts || {};
    return new Promise(function (ok, fail) {
      var id = ++seq; waiting[id] = { ok: ok, fail: fail };
      worker.postMessage({ id: id, name: name, data: data, to: to, media: mediaList || [],
                           changes: opts.changes || [], fromChanges: !!opts.fromChanges, fonts: opts.fonts || null,
                           formatTo: opts.formatTo || 0 });
    });
  }
  // the editors' font files as absolute URLs (for x2t when it has to draw text: PDF editing). 21.0: the font engine
  // reads window.__fonts_files (AllFonts.js) once and then DELETES it, so at Save time the list was empty and x2t got
  // no fonts - text typed into PDF form fields was saved without its drawing (the value was there, but every other app
  // showed an empty field). The list is kept here as AllFonts.js sets it (this script runs first, at document start).
  var keptFontIds = null;
  try {
    if (!Object.getOwnPropertyDescriptor(window, '__fonts_files')) {
      Object.defineProperty(window, '__fonts_files', { configurable: true, enumerable: true,
        get: function () { return keptFontIds; },
        set: function (v) { keptFontIds = v; } });
    }
  } catch (e) {}
  function fontUrls() {
    var ids = window.__fonts_files || keptFontIds || [];
    return ids.map(function (id) { return new URL(H.fontUrl(id), location.href).href; });
  }

  // PDF: opened as-is by the PDF editor (its own WebAssembly engine renders it); saving = the original file + the
  // editor's compiled changes (annotations, forms, edited/added/deleted pages) applied by x2t, exactly what the
  // desktop's native PDF engine does (EditPdf + AddToPdfFromBinary). Always against the ORIGINAL bytes: the
  // changes describe the difference to the document as it was opened.
  function savePdf(ed, done, t0) {
    var dr = ed.WordControl && ed.WordControl.m_oDrawingDocument && ed.WordControl.m_oDrawingDocument.m_oDocumentRenderer;
    var changes = null;
    try { changes = dr && dr.Save ? dr.Save() : null; } catch (e) { log('save: pdf changes failed', e && e.stack || e); return done(2); }
    if (!changes || changes.length <= 4) {
      log('save: pdf has no changes');
      return H.saveFile(opened.name, opened.bin.slice(0)).then(function () { done(0); }, function (e) { log('save failed', e); done(2); });
    }
    var ch = changes.slice(0);                       // own copy (transferable)
    // pictures inserted in this session (the PDF bar's signature, check mark, cross, date; Insert > Image): the
    // changes name them by file, so the converter needs them in its media folder (plan S7)
    var pics = Object.keys(media).map(function (n) { return { name: n, data: media[n].slice(0) }; });
    x2t('origin.pdf', opened.bin.slice(0), 'out.pdf', pics, { changes: [{ name: 'changes0.bin', data: ch.buffer }], fromChanges: true, fonts: fontUrls() })
      .then(function (r) {
        if (r.data.byteLength < 8) throw new Error('empty pdf');
        return H.saveFile(opened.name, r.data).then(function () {
          log('saved', opened.name, r.data.byteLength, 'bytes (' + changes.length + ' bytes of PDF changes) in', Date.now() - t0, 'ms');
          done(0);
        });
      }).catch(function (e) { log('save failed', e && e.message || e); done(2); });
  }

  // ---------------------------------------------------------------- clipboard (Cut / Copy / Paste)
  // The desktop sdkjs hands the ribbon's / context menu's Cut, Copy and Paste to the shell
  // (asc_desktop_copypaste -> AscDesktopEditor.Copy/Cut/Paste); without these the buttons threw and did nothing.
  // Copy / Cut: sdkjs' own BROWSER path does the work (it writes text/plain + text/html to the system pasteboard
  // through the copy event and keeps its internal format for Xrero-to-Xrero pastes). It only takes that path when
  // no desktop shell is present, so the shell is hidden for the length of that one synchronous call - still inside
  // the user's tap, which WebKit requires for execCommand('copy').
  // Paste: WebKit gives a page no pasteboard access, so the app reads UIPasteboard on this tap only and hands the
  // text to __xrPaste below. Never on the keystroke path.
  var clipText = null;                        // plain text of Xrero's own last copy (recognised again on paste)
  function squash(s) { return String(s == null ? '' : s).replace(/[\s ​-‏‪-‮⁦-⁩]+/g, ''); }
  function webClipboard(method) {
    var api = window.__xrApi, fn = api && (api[method] || api['asc_' + method]);  // Word/Slides: Copy, Cells: asc_Copy
    if (typeof fn !== 'function') return false;
    var shell = window.AscDesktopEditor, r = false;
    window.AscDesktopEditor = undefined;
    try { r = fn.call(api); } catch (e) { log('clipboard', method, 'failed', e && e.message || e); }
    finally { window.AscDesktopEditor = shell; }
    return r;
  }
  function copyCut(cut) {
    var api = window.__xrApi, text = '';
    try { text = (api && api.asc_GetSelectedText && api.asc_GetSelectedText()) || ''; } catch (e) {}   // before a cut
    var C = window.AscCommon && AscCommon.g_clipboardBase;
    if (C) C.LastCopyBinary = null;           // refilled by the engine only when it really copied something
    var ok = !!webClipboard(cut ? 'Cut' : 'Copy') && !(C && !C.LastCopyBinary);
    clipText = text;
    // ok=false: WebKit did not write the pasteboard - the app writes the plain text itself
    H.command && H.command('copied', JSON.stringify({ ok: ok, text: String(text) }));
  }
  // Called by the app (EditorWebView.paste) with the pasteboard's plain text. Xrero's own copy (the pasteboard
  // still holds the text it wrote) goes back in with full formatting; anything else is inserted as plain text.
  window.__xrPaste = function (text) {
    var api = window.__xrApi, C = window.AscCommon && AscCommon.g_clipboardBase;
    if (!api || !api.asc_PasteData) return 'no editor';
    if (text == null || text === '') return 'empty';
    var F = (window.AscCommon && AscCommon.c_oAscClipboardDataFormat) || { Text: 1, Internal: 4 };
    try {
      if (C && C.IsWorking && C.IsWorking()) return 'busy';
      if (api.asc_enableKeyEvents) api.asc_enableKeyEvents(true, true);
      var internal = null, own = null;
      ((C && C.LastCopyBinary) || []).forEach(function (b) {
        if (b.type === F.Internal) internal = b.data; else if (b.type === F.Text) own = b.data;
      });
      var t = squash(text);
      if (internal == null || (t !== squash(own) && t !== squash(clipText))) log('paste detail: plain text (internal copy ' + (internal == null ? 'absent' : 'differs') + ')');
      if (internal != null && t && (t === squash(own) || t === squash(clipText))) {
        api.asc_PasteData(F.Internal, internal, null, own != null ? own : text);
        return 'internal';
      }
      api.asc_PasteData(F.Text, String(text));
      return 'text';
    } catch (e) { return 'error: ' + (e && e.message || e); }
  };

  // ---- native edit menu on touch (plan S5, phase 1: text selection in Word)
  // A long press on the page (the engine's desktop touch manager turns a press of over 750 ms without movement into a
  // right click: checkDesktopModeContextMenuEnd) opened the desktop right-click menu - a mouse menu with small rows
  // that took the focus, so the keyboard could go down, and nothing was selected. On touch, iOS selects the word and
  // shows its edit menu instead. So: when asc_onContextMenu comes from that emulated right click, it is swallowed here
  // (the web menu never opens), the word under the finger is selected when nothing is (the engine's right click has
  // just put the caret there), and the app is told where to show its UIEditMenu ('editmenu' command; the app's
  // actions come back through __xrEditMenu below, one EditorController.call each).
  // Touch vs pointer: the touch manager marks ITS emulated right click with global_mouseEvent.ButtonOverride = right
  // for the length of the synchronous mouse down / up that raises the menu; a real right click (trackpad or mouse on
  // iPad / Mac, Shift+F10) leaves it at -1, so pointer input keeps the desktop menu, as the plan asks.
  // Never on the keystroke path: the only per-key cost is the `open` check in the keydown listener (O(1)).
  // Off with the app setting xr.editMenu = NO (XreroHost.editMenu '0'): the desktop menu on touch, as before.
  // A tap is never a long press, and only a word the finger is ON is selected: the touch manager times its 750 ms
  // between its own touch-down and touch-up HANDLERS (new Date() in each), so when the page is busy in between - the
  // keyboard coming back after the Rename alert, a redraw - a short tap reached it as a long press. Its right click put
  // the caret at the end of the text, the word there was selected, and the next typed word replaced it (CI runs 136 /
  // 138: "Delta" / "Alpha" gone from the saved file after a rename, the tap having landed on blank paper below them).
  // So: (1) the finger's own times decide (the events' timeStamp is when the touch happened, however late the page
  // handles it): a press shorter than iOS's own long press (500 ms) stays a tap - the right click has already put the
  // caret where the finger was, as a tap does; no menu, nothing selected. (2) A long press on blank paper (beside or
  // below the text) gives the caret and the menu (Paste, Select All), as in Pages: no word nobody touched is selected.
  // (3) A gesture with more than one finger (pinch to zoom, a two-finger scroll) is never a long press: the touch
  // manager emulates its right click when the LAST finger lifts more than 750 ms after the last finger went down, which
  // a pinch always is - it opened the menu and selected the word at the lifted finger (CI run 156, both devices and
  // languages: "edit menu: at ... text selected=true" after each pinch), and the next key typed replaced that word.
  // iOS shows no edit menu for a pinch either. Pointer input never reaches this (fromTouch): a Pencil / trackpad press
  // goes down the engine's mouse path (Word's touch manager only takes pointerType 'touch').
  var editMenu = (function () {
    var open = false, word = /documenteditor/.test(location.pathname);
    var downAt = -1, upAt = -1;                 // the primary finger's down / up (event timeStamp, ms)
    var multi = false;                          // a second finger touched the page during this gesture
    // read by the CI touch gate's probe (AutotestScreen): how often a touch was kept as a tap / a multi-finger gesture
    // was let through without the menu. Plain numbers: nothing reads them on the keystroke path.
    var stats = window.__xrEditMenuStats = { kept: 0, multi: 0 };
    function fromTouch() {
      var C = window.AscCommon, m = C && C.global_mouseEvent;
      return !!m && C.g_mouse_button_right !== undefined && m.ButtonOverride === C.g_mouse_button_right;
    }
    function hide() {
      if (!open) return;
      open = false;
      H.command && H.command('editmenu', '');
    }
    // the next touch on the page or a key closes the native menu (it would point at a stale place after a scroll)
    if (word) {
      window.addEventListener('touchstart', hide, { capture: true, passive: true });
      window.addEventListener('keydown', hide, true);
      // one event family, the one the touch manager itself listens to (pointer events on iOS 13+, else touch events),
      // so both times come from the same clock; capture on the window: recorded before the engine's own handler runs
      var opts = { capture: true, passive: true };
      if (window.PointerEvent) {
        window.addEventListener('pointerdown', function (e) {
          if (e.pointerType !== 'touch') return;
          // the first finger starts a new gesture; any other finger down while it lasts makes it a multi-finger one
          if (e.isPrimary) { downAt = e.timeStamp; upAt = -1; multi = false; late.down(e); } else multi = true;   /*XR-ANDROID*/ // F-041: late.down
        }, opts);
        window.addEventListener('pointermove', function (e) { if (e.pointerType === 'touch' && e.isPrimary) late.move(e); }, opts);   /*XR-ANDROID*/ // F-041
        window.addEventListener('pointercancel', function (e) { if (e.pointerType === 'touch' && e.isPrimary) late.cancel(); }, opts);   /*XR-ANDROID*/ // F-041
        window.addEventListener('pointerup', function (e) {
          if (e.pointerType === 'touch' && e.isPrimary && downAt >= 0) { upAt = e.timeStamp; late.up(e); }   /*XR-ANDROID*/ // F-041: late.up
        }, opts);
      } else {
        window.addEventListener('touchstart', function (e) {
          if (e.touches && e.touches.length === 1) { downAt = e.timeStamp; upAt = -1; multi = false; }
          else if (e.touches && e.touches.length > 1) multi = true;
        }, opts);
        window.addEventListener('touchend', function (e) {
          if ((!e.touches || e.touches.length === 0) && downAt >= 0) upAt = e.timeStamp;
        }, opts);
      }
    }
    /*XR-ANDROID*/ // F-041, Android first (the same change for iOS: docs/ios-notes/F-041.md). The other half of the
    // rule above: a LONG press the busy page handled late. The touch manager's 750 ms are counted between its own
    // touch-down and touch-up handlers, so when the page's thread is busy as the finger goes down (a long task, or the
    // app's UI thread stalled: the CI tablet's 650 ms stall at touch-down in runs 47897201732 and 49163840054), a finger
    // held 1.3 s reaches it as a ~0.6 s press: a tap - the caret goes to the finger, no menu, no word selected. So the
    // finger's own times decide here too: a primary finger held still on the document view for 750 ms or more by its
    // events' timeStamp, whose gesture raised no long press in the engine (take() not called), gets the long press's
    // result after the engine's own tap has put the caret at the finger: the word under it selected, the edit menu.
    var late = (function () {
      var gesture = null;   // {x, y, view, moved, taken} of the primary finger's current gesture
      var SLOP = 10;        // CSS px a finger may wander and still be held still (the engine's own MoveMinDist is 20)
      function inView(t) {
        var v = document.getElementById('id_main_view');
        return !!t && (t.id === 'id_viewer' || t.id === 'id_viewer_overlay' || (!!v && v.contains(t)));
      }
      return {
        down: function (e) { gesture = { x: e.clientX, y: e.clientY, view: inView(e.target), moved: false, taken: false }; },
        move: function (e) {
          if (gesture && (Math.abs(e.clientX - gesture.x) > SLOP || Math.abs(e.clientY - gesture.y) > SLOP)) gesture.moved = true;
        },
        cancel: function () { gesture = null; },
        taken: function () { if (gesture) gesture.taken = true; },
        up: function (e) {
          var g = gesture;
          if (!g || !word || H.editMenu === '0' || !g.view || g.moved || multi) return;
          var held = upAt - downAt;
          if (!(held >= 750)) return;
          var ux = e.clientX, uy = e.clientY;
          // after every handler of this lift (the engine's touch-end runs after these capture listeners)
          setTimeout(function () {
            if (g.taken || g !== gesture || open) return;
            gesture = null;
            var m = window.AscCommon && window.AscCommon.global_mouseEvent;
            if (!m) return;
            var a = document.getElementById('editor_sdk'), r = a && a.getBoundingClientRect();
            log('edit menu: a ' + Math.round(held) + ' ms long press reached the engine as a tap (the page was busy) - menu shown');
            show(ux - (r ? r.left : 0), uy - (r ? r.top : 0), m.X, m.Y);
          }, 0);
        }
      };
    })();
    function take(data) {
      if (!word || H.editMenu === '0' || !fromTouch()) return false;
      late.taken();   /*XR-ANDROID*/ // F-041: the engine saw this long press itself
      if (multi) {
        // a pinch / two-finger gesture: no menu, no word selected (see (3) above)
        stats.multi++;
        log('edit menu: a multi-finger gesture reached the engine as a long press - ignored');
        return true;
      }
      var held = downAt >= 0 && upAt >= downAt ? upAt - downAt : -1;
      if (held >= 0 && held < 500) {
        // a tap the busy page handled late: the desktop menu stays shut and nothing is selected (see above)
        stats.kept++;
        log('edit menu: a ' + Math.round(held) + ' ms tap reached the engine as a long press - kept as a tap');
        return true;
      }
      var x = data.get_X ? data.get_X() : 0, y = data.get_Y ? data.get_Y() : 0;
      // the finger, in the engine's own mouse coordinates (its emulated right click has just set them)
      var m = window.AscCommon.global_mouseEvent, mx = m.X, my = m.Y;
      // after the engine's own mouse up: the selection it made (caret at the finger, or a picture / table) is final
      setTimeout(function () { show(x, y, mx, my); }, 0);
      return true;
    }
    // the finger is on text (the engine's own hit test, as for a hyperlink under the mouse: inside a line's text, not
    // the blank page beside or below it). Text in a shape keeps the word rule (the hit test there is the shape's own).
    function onText(api, ld, mx, my) {
      try {
        var W = window.AscCommonWord;
        if (W && W.docpostype_DrawingObjects !== undefined && ld.GetDocPosType() === W.docpostype_DrawingObjects) return true;
        var p = api.WordControl.m_oDrawingDocument.ConvertCoordsFromCursor2(mx, my);
        return !!p && p.Page >= 0 && !!ld.IsInText(p.X, p.Y, p.Page);
      } catch (e) { log('edit menu: hit test', e && e.message || e); return true; }
    }
    function show(x, y, mx, my) {
      var api = window.__xrApi, ld = api && api.WordControl && api.WordControl.m_oLogicDocument, sel = false;
      try {
        // a press on a selection keeps it (that is "tap on a selection"); otherwise the word under the finger - only
        // when the finger is on text (on blank paper: the caret the right click put at the nearest text, no selection)
        var had = !!ld && ld.IsSelectionUse() && !ld.IsSelectionEmpty(), on = null, picked = null;   /*XR-ANDROID*/ // F-041: why no word (log below)
        if (ld && !had && (on = onText(api, ld, mx, my)) && (picked = ld.SelectCurrentWord())) {
          ld.UpdateSelection(); ld.UpdateInterface();
        }
        sel = !!ld && ld.IsSelectionUse() && !ld.IsSelectionEmpty();
        // F-041 (CI run 49145293818): a long press on a word once gave the menu with no word selected; say why
        if (!sel) log('edit menu: no selection - had=' + had + ' onText=' + on + ' word=' + picked + ' at ' + Math.round(mx) + ',' + Math.round(my));   /*XR-ANDROID*/
      } catch (e) { log('edit menu: select word', e && e.message || e); }
      // web view points: the menu's point is relative to the editor area (#editor_sdk, where the desktop menu is
      // placed), the editor area to this frame, the frame to the app's page (which never scrolls)
      var ox = 0, oy = 0;
      try {
        var a = document.getElementById('editor_sdk'), r = a && a.getBoundingClientRect();
        if (r) { ox += r.left; oy += r.top; }
        var f = window.frameElement && window.frameElement.getBoundingClientRect();
        if (f) { ox += f.left; oy += f.top; }
      } catch (e) {}
      open = true;
      // the line around the finger: the menu shows above it, so it never covers the selected word
      // ro: the reading view (plan S2) - the app offers Copy and Select All only (the engine refuses edits anyway)
      H.command && H.command('editmenu', JSON.stringify({ x: Math.round(ox + x - 30), y: Math.round(oy + y - 14), w: 60, h: 28,
        type: hub.get('selection') || 'none', sel: sel, ro: read.on }));
    }
    return { take: take };
  })();
  // The edit menu's actions (the app calls them on the tap): 'cut' | 'copy' | 'selectall' | 'bold' | 'italic'.
  // Paste is the app's own (it reads the pasteboard on that tap, as for the ribbon's Paste). Returns 'ok' or why not.
  window.__xrEditMenu = function (action) {
    var api = window.__xrApi;
    if (!api) return 'no editor';
    try {
      if (action === 'cut' || action === 'copy') { copyCut(action === 'cut'); return 'ok'; }
      if (action === 'selectall') { api.asc_EditSelectAll(); return 'ok'; }
      if (action === 'bold') { api.put_TextPrBold(!hub.get('bold')); return 'ok'; }
      if (action === 'italic') { api.put_TextPrItalic(!hub.get('italic')); return 'ok'; }
    } catch (e) { return 'error: ' + (e && e.message || e); }
    return 'unknown action';
  };
  // Plan S6: Bold / Italic / Underline from the app's menu bar (Format) and from ⌘B / ⌘I / ⌘U, which the editor
  // view owns as key commands (EditorController.toggleFormat; on a key press or a menu pick only, never per
  // keystroke). The new value is flipped from the ENGINE's current one (hub: the engine's own asc_onBold & co., which
  // put_TextPrBold fires before it returns), not from the app's copy of the state, which arrives a frame (or 250 ms)
  // later - two quick presses, or a held key repeating, would otherwise both set the same value. `key`: a key press
  // does nothing while the focus is in one of the editor's own text boxes (Find & Replace, a comment, the font size -
  // anything typed into but the engine's own input, #area_id): there the chord must not format the document behind
  // it. Returns 'ok', 'skip: ...' or why not.
  window.__xrToggle = function (name, key) {
    var api = window.__xrApi, el = document.activeElement;
    var put = { bold: 'put_TextPrBold', italic: 'put_TextPrItalic', underline: 'put_TextPrUnderline' }[name];
    if (!api) return 'no editor';
    if (!put || !api[put]) return 'unknown format';
    if (key && el && el.id !== 'area_id' && (el.tagName === 'INPUT' || el.tagName === 'TEXTAREA' || el.isContentEditable))
      return 'skip: focus in ' + (el.id || el.tagName);
    try { api[put](!hub.get(name)); } catch (e) { return 'error: ' + (e && e.message || e); }
    return 'ok';
  };

  // ---- Undo / Redo from the app's top bar (plan M4a; EditorController.call on a tap, never per keystroke).
  // A word still being composed (QuickType or a marked-text keyboard: the engine holds it as a "composite input") is
  // committed first, the way the engine's own touch manager does before it acts (apiCompositeEnd) - an undo in the
  // middle of a composition would leave the composite input pointing at text the undo just removed. Spreadsheets
  // name the call asc_Undo / asc_Redo. Returns 'ok', 'nothing to undo' / 'nothing to redo' or the reason it could not.
  function endComposition(why) {
    try {
      var c = window.AscCommon && AscCommon.g_inputContext;
      // always end it: the engine's own apiCompositeEnd returns at once when no composition is open, so no
      // instance flag (not in the engine contract, could be renamed) decides whether the half-typed word commits
      if (c && c.apiCompositeEnd) { c.apiCompositeEnd(); return 'ok'; }
      return 'no input context';
    } catch (e) { log(why + ': composition', e && e.message || e); return 'error'; }
  }
  // The Aa format sheet (plan S1) never opens over a word still being composed: the app calls this first (on the
  // Aa tap only), so the sheet's changes apply to committed text and the composite input never outlives the focus
  window.__xrEndComposition = function () { return window.__xrApi ? endComposition('format sheet') : 'no editor'; };
  // ---- Paragraph direction follows the keyboard (plan C1, Word). The app calls this ONCE per keyboard switch
  // (UITextInputMode.currentInputModeDidChangeNotification), never per keystroke. Only an EMPTY paragraph at a plain
  // caret changes: a paragraph with text (or a word still being composed, which is text in the paragraph) and a
  // selection are left alone, and a paragraph already in that direction gets no undo step. `rtl` true = Arabic /
  // Hebrew keyboard, false = a left-to-right one. Returns 'ok rtl' | 'ok ltr' | 'same' | 'skip: <why>' | an error.
  window.__xrKbDirection = function (rtl) {
    var api = window.__xrApi, ld = api && api.WordControl && api.WordControl.m_oLogicDocument;
    if (!ld || !ld.GetCurrentParagraph || !api.asc_setRtlTextDirection) return 'no editor';
    try {
      if (ld.IsSelectionUse() && !ld.IsSelectionEmpty()) return 'skip: selection';
      var p = ld.GetCurrentParagraph(false, false, { FirstInSelection: true });
      if (!p || !p.Is_Empty) return 'skip: no paragraph';
      if (!p.Is_Empty()) return 'skip: has text';
      rtl = !!rtl;
      if (!!api.asc_isRtlTextDirection() === rtl) return 'same';
      api.asc_setRtlTextDirection(rtl);
      return 'ok ' + (rtl ? 'rtl' : 'ltr');
    } catch (e) { return 'error: ' + (e && e.message || e); }
  };
  window.__xrUndo = function (redo) {
    var api = window.__xrApi;
    if (!api) return 'no editor';
    endComposition('undo');
    var can = redo ? (api.asc_getCanRedo || api.getCanRedo) : (api.asc_getCanUndo || api.getCanUndo);
    try { if (can && !can.call(api)) return redo ? 'nothing to redo' : 'nothing to undo'; } catch (e) {}
    var fn = redo ? (api.Redo || api.asc_Redo) : (api.Undo || api.asc_Undo);
    if (!fn) return 'no undo';
    try { fn.call(api); return 'ok'; } catch (e) { return 'error: ' + (e && e.message || e); }
  };

  // ---- Spreadsheets on touch (plan S3): the formula keys over the keyboard and the Sum sheet's "Insert below".
  // Called by the app on a tap only (KeyboardBar's spreadsheet row / SumSheet), never per keystroke.
  // __xrCellKey(k): '=' '(' ')' ':' 'sep' (the locale's argument separator) go into the open cell editor at its cursor
  // (the engine's own paste-text path, the formula-bar line kept in step as insertInCellEditor does); 'not editing'
  // tells the app to type the key through the keyboard path instead, which starts an edit like a typed letter.
  // 'commit' / 'cancel' close the editor keeping / dropping the text; 'tab' commits and moves one cell on; 'sum' is
  // the toolbar's AutoSum.
  window.__xrCellKey = function (k) {
    var api = window.__xrApi, wb = api && api.wb;
    if (!api || !wb || !api.asc_getCellEditMode) return 'no editor';
    try {
      var editing = api.asc_getCellEditMode();
      if (k === 'commit' || k === 'cancel' || k === 'tab') {
        if (editing) api.asc_closeCellEditor(k === 'cancel');
        if (k === 'tab' && !api.asc_getCellEditMode()) wb._onChangeSelection(true, 1, 0, false, false);
        return 'ok';
      }
      if (k === 'sum') return window.__xrCellFunc('SUM');
      var ch = k === 'sep' ? (api.asc_getFunctionArgumentSeparator ? api.asc_getFunctionArgumentSeparator() : ',') || ',' : k;
      if (!/^[=():,;]$/.test(ch)) return 'bad key';
      if (!editing) return 'not editing:' + ch;
      var ce = wb.cellEditor, keep = ce.skipTLUpdate;
      ce.skipTLUpdate = false;              // the formula bar's text follows (CellEditor skips it right after a keypress)
      try { ce.pasteText(ch); } finally { ce.skipTLUpdate = keep; }
      return 'ok';
    } catch (e) { return 'error: ' + (e && e.message || e); }
  };
  // __xrCellFunc(name): the toolbar's AutoSum path with another function (SUM, AVERAGE, MIN, MAX, COUNTA): with a
  // range selected the engine writes the formula into the cell below it (or beside a row), as the ribbon's Σ does.
  window.__xrCellFunc = function (name) {
    var api = window.__xrApi;
    if (!api || !api.asc_insertInCell) return 'no editor';
    if (!/^(SUM|AVERAGE|MIN|MAX|COUNTA|COUNT)$/.test(name)) return 'bad function';
    try {
      api.asc_insertInCell(api.asc_getFormulaLocaleName(name) || name, Asc.c_oAscPopUpSelectorType.Func, true);
      log('sheet: insert ' + name);
      return 'ok';
    } catch (e) { return 'error: ' + (e && e.message || e); }
  };

  // ---- Save As / Download As: the copy itself (formats: SAVE_AS at the top)
  var pendingCopy = null;                     // {bin, done} while the app asks which format
  // The app answers 'saveas' with the chosen extension ('' = cancelled). The engine waits (its save action is open)
  // until done() runs. done(1), never done(0): the document itself was NOT saved, so it must stay "modified".
  window.__xrSaveAs = function (want) {
    var p = pendingCopy; pendingCopy = null;
    if (!p) return 'nothing pending';
    var f = saveAsFormats().filter(function (x) { return x[0] === want; })[0];
    if (!f) { log('save as: cancelled'); p.done(1); return 'cancelled'; }
    if (!H.exportFile) { log('save as: host cannot export'); p.done(2); return 'no export'; }
    var name = opened.name.replace(/\.[^.\/]+$/, '') + '.' + f[0], t0 = Date.now();
    var list = Object.keys(media).map(function (n) { return { name: n, data: media[n].slice(0) }; });
    x2t('Editor.bin', p.bin.buffer, 'out.' + f[0], list, { formatTo: f[1] }).then(function (r) {
      if (r.data.byteLength < 8) throw new Error('empty ' + f[0]);
      return H.exportFile(name, r.data).then(function () {
        log('exported copy', name, r.data.byteLength, 'bytes in', Date.now() - t0, 'ms');
        p.done(1);
      });
    }).catch(function (e) { log('save as failed', e && e.message || e); p.done(2); });
    return 'ok';
  };

  // ---- the title menu's Rename / Move (plan M4b; EditorController.call after the app moved the file)
  // The app moves the file itself (a coordinated move of the open document, which then writes every later save to its
  // new place), so the page is NOT reloaded: undo, selection and the keyboard stay. Only the page's own idea of the
  // file is updated here - its name, used for the save log and for the names of Save As / Export copies, so a copy
  // made after the rename is named after the new name. The extension must stay the same: it chose the save format
  // when the document opened ('other format' = refused, nothing changed).
  window.__xrRename = function (name) {
    name = String(name || '');
    if (!opened) return 'nothing open';
    if (!name || /[\/\\]/.test(name)) return 'bad name';
    if (ext(name) !== opened.ext) return 'other format';
    opened.name = name;
    if (H) H.title = name;
    hub.set('title', name);
    log('renamed to', name);
    return 'ok';
  };

  // The engine's document as Editor.bin bytes (save, Save As, the ⋯ menu's Export). In a web page the engine hands it
  // over base64-encoded and usually already carrying its "DOCY;v10;0;" header; the header is added when it is not.
  function engineBin(ed) {
    var file = ed.asc_nativeGetFile3(), d = file.data, bin;
    if (typeof d === 'string') {
      var raw = atob(d); bin = new Uint8Array(raw.length);
      for (var i = 0; i < raw.length; i++) bin[i] = raw.charCodeAt(i);
    } else bin = d;
    if (!/^(DOCY|XLSY|PPTY|VSDY);/.test(String.fromCharCode.apply(null, bin.subarray(0, 5)))) {
      var h = new TextEncoder().encode(file.header), b2 = new Uint8Array(h.length + bin.length);
      b2.set(h, 0); b2.set(bin, h.length); bin = b2;
    }
    return bin;
  }

  // ---- the app's ⋯ document menu (plan M7b; EditorController.call on a tap, never on the keystroke path)
  // The editor's own app object and its LeftMenu controller (Find and the File backstage live there in every editor).
  function leftMenu() {
    var app = window.DE || window.PE || window.SSE || window.PDFE, lm = null;
    try { lm = app && app.getController && app.getController('LeftMenu'); } catch (e) {}
    return lm && lm.leftMenu ? lm : null;
  }

  // Export ▸ <format>: a copy of the document AS IT IS ON SCREEN (unsaved changes included) in a format the on-device
  // converter writes correctly (SAVE_AS above), handed to the app as an 'export' message -> share sheet. Unlike Save
  // As it opens no engine save action: the document's own file and its Edited / Saved state stay as they are.
  // 'exporting' tells the app to show its capsule; 'export-failed' ends it when the conversion fails.
  // spike = true: the PDF spike (plan M7b) - asks x2t for a PDF (Asc.c_oAscFileType.PDF) to learn whether this
  // WebAssembly build can write one. Only the CI hook passes it; the app's menu never offers PDF.
  window.__xrExport = function (want, spike) {
    var ed = editor();
    if (!ed || !opened) return 'nothing open';
    if (opened.ext === 'pdf') return 'no export for pdf';
    var f = spike && want === 'pdf' ? ['pdf', 0x201] : saveAsFormats().filter(function (x) { return x[0] === want; })[0];
    if (!f) return 'format not offered: ' + want;
    if (!H.exportFile) return 'no export';
    var bin;
    try { bin = engineBin(ed); } catch (e) { log('export: serialize failed', e && e.message || e); return 'serialize failed'; }
    var name = opened.name.replace(/\.[^.\/]+$/, '') + (spike ? '-spike.' : '.') + f[0], t0 = Date.now();
    var list = Object.keys(media).map(function (n) { return { name: n, data: media[n].slice(0) }; });
    H.command && H.command('exporting', f[0]);
    x2t('Editor.bin', bin.buffer, 'out.' + f[0], list, { formatTo: f[1], fonts: spike ? fontUrls() : null }).then(function (r) {
      if (r.data.byteLength < 8) throw new Error('empty ' + f[0]);
      return H.exportFile(name, r.data).then(function () {
        log((spike ? 'pdf spike: x2t wrote ' : 'exported copy ') + name + ' ' + r.data.byteLength + ' bytes in ' + (Date.now() - t0) + ' ms');
      });
    }).catch(function (e) {
      var why = String(e && e.message || e);
      log((spike ? 'pdf spike: x2t cannot write a pdf here: ' : 'export failed: ') + why);
      H.command && H.command('export-failed', why);
    });
    return 'ok';
  };

  // Find: the editor's own Find & Replace panel (phase 1 of the plan; a native find bar can replace it later). The
  // 'replace' shortcut opens the panel itself in every editor - 'search' would open the small search bar, which is
  // anchored to the title row the app hides. The File backstage is closed first (Find does nothing over it).
  // Phones have no left panel (xr-editor.html: layout.leftMenu off, except Slides): there the 'search' shortcut opens
  // the editor's search bar, a small window placed under the ribbon at the window's edge (no title-row anchor needed).
  function searchShown(lm) {
    var app = window.DE || window.PE || window.SSE || window.PDFE, vp = null;
    try { vp = app.getController('Viewport'); } catch (e) {}
    return !!((lm.isSearchPanelVisible && lm.isSearchPanelVisible()) || (vp && vp.isSearchBarVisible && vp.isSearchBarVisible()));
  }
  window.__xrFind = function () {
    var lm = leftMenu();
    if (!lm || !lm.onShortcut) return 'no left menu';
    try {
      if (lm.leftMenu.menuFile && lm.leftMenu.menuFile.isVisible()) lm.leftMenu.menuFile.hide();
      var panel = document.getElementById('left-menu');
      lm.onShortcut(panel && panel.offsetWidth > 0 ? 'replace' : 'search');
      return searchShown(lm) ? 'ok' : 'not shown';
    } catch (e) { return 'error: ' + (e && e.message || e); }
  };
  window.__xrSearchShown = function () { var lm = leftMenu(); return !!lm && searchShown(lm); };

  // All tools: the editor's File backstage (protection, properties, page setup, templates ...), which the hidden File
  // tab no longer opens on touch. The backstage's own "Close Menu" entry leads back to the document.
  window.__xrAllTools = function () {
    var lm = leftMenu();
    if (!lm || !lm.leftMenu.showMenu) return 'no left menu';
    try {
      if (window.Common && Common.UI && Common.UI.Menu && Common.UI.Menu.Manager) Common.UI.Menu.Manager.hideAll();
      lm.leftMenu.showMenu('file');
      return lm.leftMenu.menuFile && lm.leftMenu.menuFile.isVisible() ? 'ok' : 'not shown';
    } catch (e) { return 'error: ' + (e && e.message || e); }
  };

  // Document info: the counts for the app's native sheet, posted as one 'docinfo' message (JSON). Word counts in the
  // background (startGetDocInfo -> asc_onDocInfo ... asc_onGetDocInfoEnd, the same run the File > Info panel uses);
  // slides and sheets are counted at once. The callbacks are registered once and fire during every such run, also
  // the web backstage's own Info panel: only a run the app asked for (docInfoPending) is posted.
  var docInfoHooked = false, docInfoLast = null, docInfoPending = false;
  window.__xrDocInfo = function () {
    var api = window.__xrApi, post = function (o) { H.command && H.command('docinfo', JSON.stringify(o)); };
    if (!api) return 'no editor';
    try {
      if (/presentationeditor/.test(location.pathname)) { post({ slides: api.getCountPages() }); return 'ok'; }
      if (/spreadsheeteditor/.test(location.pathname)) { post({ sheets: api.asc_getWorksheetsCount() }); return 'ok'; }
      if (/pdfeditor/.test(location.pathname)) { post({ pages: api.getCountPages ? api.getCountPages() : -1 }); return 'ok'; }
      if (!api.startGetDocInfo) { post({}); return 'no doc info'; }
      if (!docInfoHooked) {
        docInfoHooked = true;
        api.asc_registerCallback('asc_onDocInfo', function (o) {
          if (!o) return;
          docInfoLast = { pages: o.get_PageCount(), words: o.get_WordsCount(), paragraphs: o.get_ParagraphCount(),
                          chars: o.get_SymbolsCount(), charsSpaces: o.get_SymbolsWSCount() };
        });
        api.asc_registerCallback('asc_onGetDocInfoEnd', function () {
          if (!docInfoPending) return;
          docInfoPending = false;
          post(docInfoLast || {});
        });
      }
      docInfoLast = null;
      docInfoPending = true;
      api.startGetDocInfo();
      return 'ok';
    } catch (e) { docInfoPending = false; post({}); return 'error: ' + (e && e.message || e); }
  };

  // ---- Slides on the phone (plan S4): the app's native slide strip and its native Present mode. Each call runs on a
  // tap (or once after a slide change), never on the keystroke path. Engine names: xr-contract.json.
  function slidesApi() {
    var api = window.__xrApi;
    if (!api || !/presentationeditor/.test(location.pathname)) return null;
    var wc = api.WordControl;
    return wc && wc.m_oLogicDocument ? api : null;
  }

  // Thumbnails for the native strip: slides from..to drawn by the engine itself (the same DrawPage call its own
  // thumbnail panel makes, with empty placeholders left out) into one small canvas, as JPEG data URLs.
  // Returns JSON {n, cur, w, h, slides: [{i, img, hidden}]}.
  window.__xrSlideThumbs = function (from, to, width) {
    var api = slidesApi();
    if (!api) return 'no slides';
    var wc = api.WordControl, doc = wc.m_oLogicDocument, dd = wc.m_oDrawingDocument, n = api.getCountPages();
    var mmW = doc.GetWidthMM(), mmH = doc.GetHeightMM();
    var w = Math.max(32, Math.min(480, (width | 0) || 192)), h = Math.max(18, Math.round(w * mmH / (mmW || 1)));
    var c = document.createElement('canvas'), out = [];
    c.width = w; c.height = h;
    var ctx = c.getContext('2d');
    var a = Math.max(0, from | 0), b = Math.min(n - 1, to == null ? n - 1 : to | 0);
    for (var i = a; i <= b; i++) {
      var img = '', hidden = false;
      try {
        ctx.setTransform(1, 0, 0, 1, 0, 0);
        ctx.fillStyle = '#fff'; ctx.fillRect(0, 0, w, h);
        var g = new AscCommon.CGraphics();
        g.IsNoDrawingEmptyPlaceholder = true;
        g.IsThumbnail = true;
        g.init(ctx, w, h, mmW, mmH);
        g.m_oFontManager = (dd && dd.m_oFontManager) || AscCommon.g_fontManager;
        g.transform(1, 0, 0, 1, 0, 0);
        var marks = api.ShowParaMarks;
        api.ShowParaMarks = false;
        try { doc.DrawPage(i, g); } finally { api.ShowParaMarks = marks; }
        img = c.toDataURL('image/jpeg', 0.82);
      } catch (e) { log('slide thumb', i, e && e.message || e); }
      try { var s = doc.Slides && doc.Slides[i]; hidden = !!(s && s.isVisible && !s.isVisible()); } catch (e) {}
      out.push({ i: i, img: img, hidden: hidden });
    }
    return JSON.stringify({ n: n, cur: api.getCurrentPage(), w: w, h: h, slides: out });
  };

  // The layouts the '+' tile offers (the editor's own "Add slide" list: title, picture, engine index).
  window.__xrSlideLayouts = function () {
    var c = null;
    try { c = window.PE && PE.getCollection && PE.getCollection('SlideLayouts'); } catch (e) {}
    if (!c || !c.length) return '[]';
    return JSON.stringify(c.map(function (m) {
      var d = m.get('data') || {};
      return { idx: d.idx, title: String(m.get('title') || ''), img: String(m.get('imageUrl') || '') };
    }));
  };

  // A strip action on slide i: go | add (arg = layout index, none = the engine's own choice) | duplicate | delete |
  // hide (arg true / false) | earlier | later. The slide is made current first (GoToPage also selects it in the
  // engine's thumbnail list, which DeleteSlide / HideSlides / the moves act on). Returns 'ok <count> <current>'.
  window.__xrSlideDo = function (op, i, arg) {
    var api = slidesApi();
    if (!api) return 'no slides';
    var n = api.getCountPages();
    try {
      if (typeof i === 'number' && i >= 0 && i < n && i !== api.getCurrentPage()) api.goToPage(i);
      // Duplicate / Delete / Hide / Move act on the slides selected in the engine's thumbnail list, which holds no
      // pages while that list is collapsed (phones): the strip's slide is the selection for this one call.
      var th = api.WordControl.Thumbnails, own = th && th.hasOwnProperty('GetSelectedArray'), sel = th && th.GetSelectedArray;
      if (th && sel && op !== 'go' && op !== 'add' && typeof i === 'number' && i >= 0 && i < n) {
        th.GetSelectedArray = function () { return [i]; };
      } else th = null;
      try {
      switch (op) {
        case 'go': break;
        case 'add': if (typeof arg === 'number') api.AddSlide(arg); else api.AddSlide(); break;
        case 'duplicate': api.DublicateSlide(); break;
        case 'delete': if (n <= 1) return 'last slide'; api.DeleteSlide(); break;
        case 'hide': api.asc_HideSlides(!!arg); break;
        case 'earlier': api.asc_moveSlidesPrevPos(); break;
        case 'later': api.asc_moveSlidesNextPos(); break;
        default: return 'unknown: ' + op;
      }
      } finally { if (th) { if (own) th.GetSelectedArray = sel; else delete th.GetSelectedArray; } }
      return 'ok ' + api.getCountPages() + ' ' + api.getCurrentPage();
    } catch (e) { return 'error: ' + (e && e.message || e); }
  };

  // Native Present: start = the editor's own slide show from the current slide (the status bar's Present path,
  // 'preview:start'), with its web controls hidden - the app's full-screen overlay takes the taps and swipes;
  // next / prev / end step or end it. The show's start / end / slide reach the app through the state channel.
  window.__xrPresent = function (op) {
    var api = slidesApi();
    if (!api) return 'no slides';
    try {
      if (op === 'start') {
        if (document.body) document.body.classList.add('xr-native-present');
        if (window.Common && Common.UI && Common.UI.Menu && Common.UI.Menu.Manager) Common.UI.Menu.Manager.hideAll();
        hub.set('showSlide', api.getCurrentPage() | 0);
        Common.NotificationCenter.trigger('preview:start', api.getCurrentPage(), false, false, true);
        hub.set('presenting', true);
        return 'ok';
      }
      if (op === 'next') { api.DemonstrationNextSlide(); return 'ok'; }
      if (op === 'prev') { api.DemonstrationPrevSlide(); return 'ok'; }
      if (op === 'end') {
        api.EndDemonstration();
        hub.set('presenting', false);
        if (document.body) document.body.classList.remove('xr-native-present');
        return 'ok';
      }
      return 'unknown: ' + op;
    } catch (e) { return 'error: ' + (e && e.message || e); }
  };

  // ---------------------------------------------------------------- PDF tool bar (plan S7)
  // The app's native PDF bar (PDFToolBar.swift) drives the PDF editor through these, one call per tap, through
  // EditorController.call. They make the same engine calls as the editor's own Comment tab (pdfeditor Toolbar.js /
  // common Draw.js): SetMarkerFormat(type, on, opacity, r, g, b) for highlight / underline / strikeout over text,
  // asc_StartDrawInk(stroke) / asc_StartInkEraser / asc_StopInkDrawer for the pen, AddFreeTextAnnot for typed text,
  // the comment command for a note. Pictures (signature, check mark, cross, date) are inserted the way the editor's
  // own Insert > Image does on the desktop (asc_addImage -> OpenFilenameDialog -> LocalFileGetImageUrl): the app
  // answers that picker request with the picture it has just drawn, so the document stores it as its own media and
  // saving passes it to the converter. Engine names are listed in xr-contract.json.
  var pdfTool = 'none';                         // what the app's bar last switched on (the engine has no single read)
  function pdfOnly() { return /pdfeditor/.test(location.pathname) && window.__xrApi; }
  function rgb(hex) {
    var h = String(hex || 'FFD60A').replace(/[^0-9a-fA-F]/g, '');
    if (h.length !== 6) h = 'FFD60A';
    return [parseInt(h.substr(0, 2), 16), parseInt(h.substr(2, 2), 16), parseInt(h.substr(4, 2), 16)];
  }
  function pdfStop(api) {
    try { api.asc_StopInkDrawer(); } catch (e) {}
    try { api.SetMarkerFormat(null, false); } catch (e) {}
  }
  // tool: none | highlight | underline | strike | pen | eraser; hex 'RRGGBB'; opacity 0...100
  window.__xrPdfTool = function (tool, hex, opacity) {
    var api = pdfOnly();
    if (!api) return 'no pdf editor';
    var c = rgb(hex), op = Math.max(10, Math.min(100, +opacity || 100)), T = window.AscPDF && AscPDF.ANNOTATIONS_TYPES;
    try {
      pdfStop(api);
      if (tool === 'highlight' || tool === 'underline' || tool === 'strike') {
        if (!T) return 'no annotation types';
        var type = tool === 'highlight' ? T.Highlight : tool === 'underline' ? T.Underline : T.Strikeout;
        api.SetMarkerFormat(type, true, op, c[0], c[1], c[2]);
      } else if (tool === 'pen') {
        var s = new Asc.asc_CStroke();
        s.put_type(Asc.c_oAscStrokeType.STROKE_COLOR);
        s.put_color(new Asc.asc_CColor(c[0], c[1], c[2]));
        s.asc_putPrstDash(Asc.c_oDashType.solid);
        s.put_width(1);                         // mm, the Draw tab's middle pen size
        s.put_transparent(Math.round(op * 2.55));
        api.asc_StartDrawInk(s, 0);
      } else if (tool === 'eraser') {
        api.asc_StartInkEraser();
      } else tool = 'none';
      pdfTool = tool;
      log('pdf bar: tool ' + tool + (tool === 'none' || tool === 'eraser' ? '' : ' #' + c.map(function (v) { return (v < 16 ? '0' : '') + v.toString(16); }).join('') + ' ' + op + '%'));
      return 'ok';
    } catch (e) { pdfTool = 'none'; return 'error: ' + (e && e.message || e); }
  };
  // a text box where the user types (Fill & Sign > Text: the typewriter kind, no border) or a note (the editor's
  // own comment, Annotate > Note)
  window.__xrPdfAdd = function (what) {
    var api = pdfOnly();
    if (!api) return 'no pdf editor';
    try {
      pdfStop(api); pdfTool = 'none';
      if (what === 'text') {
        var I = window.AscPDF && AscPDF.FREE_TEXT_INTENT_TYPE;
        api.AddFreeTextAnnot(I ? I.freeTextTypeWriter : 2);
      } else if (what === 'note') {
        if (!(window.Common && Common.NotificationCenter)) return 'no comments';
        Common.NotificationCenter.trigger('app:comment:add', 'toolbar');
      } else return 'unknown';
      log('pdf bar: add ' + what);
      return 'ok';
    } catch (e) { return 'error: ' + (e && e.message || e); }
  };
  // a picture the app has staged as the next picker answer (EditorWebView: "pick"), as a page object at `wmm` x `hmm`
  // millimetres in the middle of the visible page, selected so it can be dragged and resized at once
  window.__xrPdfPlace = function (what, wmm, hmm) {
    var api = pdfOnly();
    if (!api) return 'no pdf editor';
    try {
      pdfStop(api); pdfTool = 'none';
      var before = pdfCount(api).drawings, tries = 0;
      api.asc_addImage();
      var t = setInterval(function () {
        var n = pdfCount(api).drawings;
        if (n <= before && ++tries < 40) return;
        clearInterval(t);
        var size = n > before && wmm > 0 && hmm > 0 ? pdfSize(api, +wmm, +hmm) : '';
        log('pdf bar: placed ' + what + (n > before ? ' ' + size : ' - NOT added'));
        if (H.command) H.command('pdf-placed', (n > before ? 'ok:' : 'fail:') + what);
      }, 100);
      return 'ok';
    } catch (e) { return 'error: ' + (e && e.message || e); }
  };
  // the picture just added (selected by the editor) to wmm x hmm millimetres, kept on its centre. ImgApply first (the
  // editor's own Image settings call); when the picture still has the size the editor gave it (its pixels at 96 dpi:
  // a check mark came out 68 mm wide), the same size step ImgApply makes, done on the picture itself as one undo step.
  function pdfSel(api) {
    try { var c = api.getPDFDoc().GetController(), sel = (c && c.selectedObjects) || []; return sel[sel.length - 1] || null; }
    catch (e) { return null; }
  }
  function pdfSize(api, wmm, hmm) {
    var o = pdfSel(api), x = o && o.spPr && o.spPr.xfrm;
    if (!x) return 'size: no picture selected';
    var w0 = x.extX, h0 = x.extY, cx = x.offX + w0 / 2, cy = x.offY + h0 / 2, how = 'ImgApply';
    try { api.ImgApply({ Width: wmm, Height: hmm }); } catch (e) { how = 'ImgApply error ' + (e && e.message || e); }
    x = o.spPr.xfrm;
    if (Math.abs(x.extX - wmm) > 0.5 || Math.abs(x.extY - hmm) > 0.5) {
      var d = api.getPDFDoc();
      try {
        d.StartAction(AscDFH.historydescription_Presentation_SetImageProps);
        o.applyDrawingSize({ Width: wmm, Height: hmm });
        x = o.spPr.xfrm;
        x.setOffX(cx - wmm / 2); x.setOffY(cy - hmm / 2);
        if (o.recalculate) o.recalculate();
        d.Recalculate();
        d.FinalizeAction(true);
        how = 'direct';
      } catch (e) { how = 'direct error ' + (e && e.message || e); try { d.FinalizeAction(true); } catch (e2) {} }
    }
    x = o.spPr.xfrm;
    return 'size ' + w0.toFixed(1) + 'x' + h0.toFixed(1) + ' -> ' + x.extX.toFixed(1) + 'x' + x.extY.toFixed(1) + ' mm (' + how + ')';
  }
  function pdfCount(api) {
    var r = { annots: 0, drawings: 0, inks: 0 };
    try {
      var d = api.getPDFDoc(), n = api.getCountPages();
      for (var p = 0; p < n; p++) {
        var pi = d.GetPageInfo(p);
        if (!pi) continue;
        r.drawings += (pi.drawings || []).length;
        (pi.annots || []).forEach(function (a) { r.annots++; try { if (a.IsInk && a.IsInk()) r.inks++; } catch (e) {} });
      }
    } catch (e) { r.error = String(e && e.message || e); }
    return r;
  }
  // CI / diagnostics: what the bar switched on, what the engine says is on, and the page objects
  window.__xrPdfState = function () {
    var api = pdfOnly();
    if (!api) return JSON.stringify({ error: 'no pdf editor' });
    var o = pdfCount(api);
    o.tool = pdfTool;
    try { var sx = pdfSel(api); sx = sx && sx.spPr && sx.spPr.xfrm; if (sx) o.selmm = [+sx.extX.toFixed(1), +sx.extY.toFixed(1)]; } catch (e) {}
    try { o.marker = api.isMarkerFormat ? (api.curMarkerType == null ? -1 : api.curMarkerType) : null; } catch (e) {}
    try { o.ink = api.isInkDrawerOn() ? (api.isDrawInkMode() ? 'draw' : 'erase') : 'off'; } catch (e) {}
    return JSON.stringify(o);
  };

  // ---------------------------------------------------------------- reading view (plan S2)
  // Word documents and PDFs the app opens from Recent / Browse / Open-in / Share start in reading state, and the app's
  // Edit / Done (EditorTopBar, ReadingView.swift) switches it with __xrReadMode(false / true). Reading state is:
  //  - the engine's own view restriction (asc_setRestriction with View added - the path the editor's Protect >
  //    read-only takes, DocProtection.js): every edit, undo included, is refused by the engine itself. No reload, so
  //    the undo history, the selection and the zoom stay. The restriction the document had before (a protected file,
  //    the PDF editor's annotate mode) is put back on Edit, never replaced by "none";
  //  - the keyboard input field read-only (the engine's own isDisableKeyboard flag, which its view mode uses), so a
  //    tap on the page never brings the keyboard up; select, Copy, Find, pinch and scrolling keep working - no pointer
  //    event on the canvas is blocked;
  //  - html.xr-read hiding the edit chrome: the tab row with its ribbon and the status bar (the app shows a floating
  //    page capsule instead), on iPad also the side icon columns (#left-menu, #right-menu: the insert / settings
  //    panels) and Word's rulers (the engine's own View > Rulers switch, put back on Edit), the layout re-measured so
  //    the page gets their room. The text caret is hidden too: a blinking caret says "you can type here" (the engine
  //    still places it for selection and Copy). Edit fades the chrome back in (200 ms; at once with Reduce Motion).
  // A page loaded in reading state (XreroHost.read '1': a reload after a language switch or a crash keeps the mode)
  // hides the chrome at content-ready, before its first paint; the restriction follows one task later, after the
  // editor's own DocProtection has applied the document's protection (a promise right after content-ready).
  // The capsule's "page / pages" follows the engine while reading: its page count (asc_onCountPages - Word paginates
  // after content-ready, so the count at opening is still 0 or 1), its current page (asc_onCurrentPage) and, in Word,
  // every scroll of the view (asc_onDocumentPlaceChanged, switched on only while reading): a scroll by VoiceOver, a
  // page jump or momentum after the finger left moves the capsule as a finger does.
  // Never on the keystroke path: those callbacks return at once while editing, and the touch listeners only check the
  // reading flag (O(1)).
  var READS = /documenteditor|pdfeditor/.test(location.pathname), PDFED = /pdfeditor/.test(location.pathname);
  var read = { on: false, want: H.read === '1', ready: false, prev: null, poll: 0, last: 0, setting: false, watching: false,
               rulers: null, place: false };
  (function readingCss() {
    if (!READS) return;
    var chrome = ['#toolbar', '#statusbar', '#left-menu', '#right-menu', '#viewport-hbox-layout>.layout-resizer'];
    var sel = function (pre) { return chrome.map(function (c) { return pre + ' ' + c; }).join(','); };
    var css = sel('html.xr-read') + '{display:none!important}' +
      'html.xr-read #id_target_cursor{visibility:hidden!important}' +
      '@keyframes xr-edit-in{from{opacity:0}to{opacity:1}}' +
      sel('html.xr-edit-in') + '{animation:xr-edit-in .2s ease-out}' +
      '@media (prefers-reduced-motion:reduce){' + sel('html.xr-edit-in') + '{animation:none}}';
    var add = function () {
      if (document.getElementById('xr-read-css')) return;
      var s = document.createElement('style'); s.id = 'xr-read-css'; s.textContent = css;
      (document.head || document.documentElement).appendChild(s);
    };
    if (document.documentElement) add();
    document.addEventListener('DOMContentLoaded', add);
  })();
  function toolbarView() {
    var app = window.DE || window.PDFE, ctl = null;
    try { ctl = app && app.getController && app.getController('Toolbar'); } catch (e) {}
    return (ctl && ctl.toolbar) || null;
  }
  // the page count and the page on screen (0-based) for the app's capsule: Word's first visible page, the PDF viewer's
  // current one. Read only while reading (on entering, when the engine reports a page / count / scroll change, while a
  // finger moves, after a page jump).
  function readPage() {
    var api = window.__xrApi;
    if (!api || !READS) return;
    var n = 0, p = 0;
    try { n = api.getCountPages() | 0; } catch (e) {}
    try { p = (PDFED ? api.getCurrentPage() : wordVisiblePage(api)) | 0; } catch (e) {}
    hub.set('pages', n);
    hub.set('page', Math.max(0, Math.min(p, n - 1)));
  }
  // Word's page on screen: the drawn page with the most of its height in the view. Not the engine's
  // GetCurrentVisiblePage: it measures the pages in CSS pixels against the canvas's DEVICE-pixel height, so on a 3x
  // iPhone the second page "won" while the first filled the screen (CI run 154: page 2/6 at the top of the document,
  // 4/6 after Go to Page 3). Same rule, one unit.
  function wordVisiblePage(api) {
    var wc = api.WordControl, dd = wc && wc.m_oDrawingDocument, el = wc && wc.m_oEditor && wc.m_oEditor.HtmlElement;
    var pages = dd && dd.m_arrPages, a = dd ? dd.m_lDrawingFirst : -1;
    if (!pages || !el || !(a >= 0)) return api.GetCurrentVisiblePage();
    var h = el.clientHeight || el.getBoundingClientRect().height, best = a, most = -Infinity;
    for (var i = a, b = Math.max(a, dd.m_lDrawingEnd); i <= b && i < pages.length; i++) {
      var r = pages[i] && pages[i].drawingPage;
      if (!r) continue;
      var shown = Math.min(r.bottom, h) - Math.max(r.top, 0);
      if (shown > most) { most = shown; best = i; }
    }
    return best;
  }
  // Word's page jump: the engine's own GoToPage (its current page, rulers, caret and page callback), then its scroll
  // again with the view's height in CSS pixels. GoToPage divides by the canvas's DEVICE-pixel height (the unit slip of
  // GetCurrentVisiblePage above), so it lands too far down on a Retina screen: CI run 158, Go to Page 3 showed page 4
  // on the 3x iPhone and page 3 with its top cut off on the 2x iPad. The engine's own ScrollToPosition does it this
  // way (CSS height = canvas height / retinaPixelRatio).
  function wordGoTo(api, i) {
    api.goToPage(i);
    var wc = api.WordControl, el = wc && wc.m_oEditor && wc.m_oEditor.HtmlElement, sv = wc && wc.m_oScrollVerApi;
    var B = window.AscCommon && AscCommon.AscBrowser, k = (B && B.retinaPixelRatio) || 1;
    if (k === 1 || !el || !sv || !sv.scrollTo || !wc.GetVerticalScrollTo) return;
    var h = el.height / k, D = wc.m_dDocumentHeight, max = wc.m_dScrollY_max;
    if (!(D > h + 10) || !(max > 0)) return;
    sv.scrollTo(0, Math.min(max, wc.GetVerticalScrollTo(0, i) * max / (D - h) + 1));
  }
  // while reading, a finger on the page (or a trackpad scroll) shows the capsule: 'moving' true, the page read every
  // 200 ms until 1.2 s after the last touch (the engine's own momentum scroll runs on after the finger lifts)
  function readTouch() {
    if (!read.on) return;
    read.last = Date.now();
    if (read.poll) return;
    hub.set('moving', true);
    read.poll = setInterval(function () {
      readPage();
      if (Date.now() - read.last > 1200) { clearInterval(read.poll); read.poll = 0; hub.set('moving', false); }
    }, 200);
  }
  if (READS) ['touchstart', 'touchmove', 'wheel'].forEach(function (t) {
    window.addEventListener(t, readTouch, { capture: true, passive: true });
  });
  // the keyboard input field: read-only while reading (setReadOnlyWrapper honours isDisableKeyboard), back to the
  // engine's own value on Edit (asc_setRestriction's checkViewMode has normally reset it already)
  function readKeyboard(on) {
    var ic = window.AscCommon && AscCommon.g_inputContext, api = window.__xrApi;
    if (!ic || !ic.setReadOnlyWrapper || !('isDisableKeyboard' in ic)) return '-';
    var want = !!on || !!(api && api.isViewMode);
    if (ic.isDisableKeyboard !== want) { ic.isDisableKeyboard = want; ic.setReadOnlyWrapper(false); }
    return ic.HtmlArea && ic.HtmlArea.readOnly ? 'ro' : 'rw';
  }
  function readSet(api, v) {
    read.setting = true;                                     // our own change: readWatch leaves it alone
    try { api.asc_setRestriction(v); } finally { read.setting = false; }
  }
  function readRestriction() {
    var api = window.__xrApi, R = window.Asc && Asc.c_oAscRestrictionType;
    if (!api || !R || !api.asc_setRestriction) return;
    readWatch(api);
    var cur = typeof api.restrictions === 'number' ? api.restrictions : R.None;
    if (read.on) {
      if (read.prev === null) read.prev = cur;               // what the document had: put back on Edit
      if (!(cur & R.View)) readSet(api, cur | R.View);
    } else if (read.prev !== null) {
      var p = read.prev;
      read.prev = null;
      if (cur !== p) readSet(api, p);
    }
    readKeyboard(read.on);
  }
  // The editor sets its own restriction after opening (DocProtection applies the document's protection at app:ready,
  // which can come after this page's first reading switch - CI: a letter opened in reading state was writable again
  // for a while) or when a protection changes. While reading, such a change is what the document wants on Edit (prev)
  // and the view restriction + read-only input field are put back right after it (asc_setRestriction's checkViewMode
  // resets the input field). Fires only on restriction changes, never per keystroke.
  function readWatch(api) {
    if (read.watching || !api.asc_registerCallback) return;
    read.watching = true;
    api.asc_registerCallback('asc_onChangeRestrictions', function (r) {
      if (read.setting || !read.on) return;
      if (typeof r === 'number') read.prev = r;
      setTimeout(function () {
        try { if (read.on) readRestriction(); } catch (e) { log('reading view: restriction', e && e.message || e); }
      }, 0);
    });
    // the capsule's page / count (see above). Word sends asc_onCountPages at the end of every recalculation, so also
    // after each key while editing: the handler then returns at once (hub.on keeps it in the measured budget)
    var follow = function () { if (read.on) readPage(); };
    hub.on(api, 'asc_onCountPages', follow);
    hub.on(api, 'asc_onCurrentPage', follow);
    if (!PDFED) hub.on(api, 'asc_onDocumentPlaceChanged', follow);
  }
  /*XR-ANDROID*/ // F-015, Android first (the same change for iOS: docs/ios-notes/F-015.md). The status bar's
  // "Page X of Y" (on phones the page pill of the bottom bar) names the page on screen while editing too. The editors'
  // label follows asc_onCurrentPage, which sdkjs sends for the CARET's page only (HtmlPage.js OnCalculatePagesPlace
  // reports the page in view only in its mobile / view modes), so after a scroll it still said "Page 75 of 200" with
  // page 200 on screen (Android real-user run 47776416885, B12). Now:
  //  - after a move of the view (WordControl.OnScroll: every scroll, zoom and page jump goes through it) the page in
  //    view (wordVisiblePage: the reading capsule's rule, not GetCurrentVisiblePage's device-pixel slip) is reported
  //    as the current page, once per change;
  //  - the editor's own report of the caret's page is kept while that page is on screen (a tap, typing, Find, Go to
  //    page); when it is not - the end of every recalculation repeats it (a long document still paginating) - the
  //    page in view is reported again.
  // Keystroke path: OnScroll also runs at the end of each recalculation, but the view has not moved (one compare), and
  // the callback compares two numbers (hub.on keeps it in the measured budget). Test: scripts/engine/page_pill_test.js
  // (node) and EngineSpikeTest#r_ (emulator).
  function pillFollow(api) {
    var wc = api && api.WordControl, dd = wc && wc.m_oDrawingDocument;
    if (PDFED || !wc || !dd || typeof wc.OnScroll !== 'function' || wc.__xrPill) return;
    wc.__xrPill = true;
    var shown = -1, own = false, lastY = NaN, lastZ = NaN;
    var tell = function (p) {
      if (!(p >= 0) || p === shown) return;
      own = true;
      try { api.sendEvent('asc_onCurrentPage', p); } finally { own = false; }
    };
    hub.on(api, 'asc_onCurrentPage', function (i) {
      shown = i;
      if (own || (i >= dd.m_lDrawingFirst && i <= dd.m_lDrawingEnd)) return;
      tell(wordVisiblePage(api) | 0);
    });
    var scrolled = wc.OnScroll;
    wc.OnScroll = function () {
      var r = scrolled.apply(this, arguments);
      try {
        if (wc.m_dScrollY !== lastY || wc.m_nZoomValue !== lastZ) {
          lastY = wc.m_dScrollY; lastZ = wc.m_nZoomValue;
          tell(wordVisiblePage(api) | 0);
        }
      } catch (e) { log('page pill', e && e.message || e); }
      return r;
    };
  }
  // Word's view-scroll callback (asc_onDocumentPlaceChanged) on while reading only; off again on Edit, so editing
  // (where the engine scrolls with the caret) sends none
  function readScroll(on) {
    var api = window.__xrApi;
    if (PDFED || !api || !api.asc_SetDocumentPlaceChangedEnabled || read.place === on) return;
    read.place = on;
    api.asc_SetDocumentPlaceChangedEnabled(on);
  }
  // Word's rulers (iPad: a strip above and beside the page) go while reading, through the engine's own View > Rulers
  // switch (no setting is written); on Edit they come back only if they were shown
  function readRulers(on) {
    var api = window.__xrApi;
    if (PDFED || !api || !api.asc_SetViewRulers || !api.asc_GetViewRulers) return;
    if (on) {
      if (read.rulers === null) read.rulers = !!api.asc_GetViewRulers();
      if (api.asc_GetViewRulers()) api.asc_SetViewRulers(false);
    } else if (read.rulers !== null) {
      var shown = read.rulers;
      read.rulers = null;
      if (shown && !api.asc_GetViewRulers()) api.asc_SetViewRulers(true);
    }
  }
  // the chrome's height goes to the page (and comes back): the editors' own window-resize path re-lays the viewport
  // out (hidden layout items take no room) and resizes the canvas. iPad: once the ribbon is shown again it is measured
  // again (while hidden it measured nothing): fitRibbon gives it its real height (its start-up loop may be over by
  // then) and the toolbar re-checks which groups fit, so one that no longer does goes to its "more" menu.
  function readLayout() {
    try { window.dispatchEvent(new Event('resize')); } catch (e) { log('reading view: layout', e && e.message || e); }
    if (TABLET && !read.on) {
      try { fitRibbon(); } catch (e) {}
      try { var tb = toolbarView(); if (tb && tb.processPanelVisible) tb.processPanelVisible(null, true); } catch (e) {}
    }
  }
  function readChrome(on) {
    if (on === read.on) return;
    endComposition('reading view');
    try { if (window.Common && Common.UI && Common.UI.Menu && Common.UI.Menu.Manager) Common.UI.Menu.Manager.hideAll(); } catch (e) {}
    if (on) {
      var api = window.__xrApi;
      if (PDFED && api) { pdfStop(api); pdfTool = 'none'; }    // no pen / marker left on under the hidden PDF bar
      // a ribbon panel dropped over the page (phones: the folded tab row) goes up with it
      try { var tb = toolbarView(); if (tb && tb.isFolded && tb.isExpanded && tb.isExpanded() && tb.collapse) tb.collapse(); } catch (e) {}
    }
    read.on = on;
    var html = document.documentElement;
    html.classList.toggle('xr-read', on);
    // the launcher page around this frame (xr-editor.html): the strip under the home indicator takes the canvas grey
    try { if (window.top !== window) top.document.documentElement.classList.toggle('xr-read', on); } catch (e) {}
    html.classList.toggle('xr-edit-in', !on);
    if (!on) setTimeout(function () { html.classList.remove('xr-edit-in'); }, 260);
    if (!on && read.poll) { clearInterval(read.poll); read.poll = 0; hub.set('moving', false); }
    try { readRulers(on); } catch (e) { log('reading view: rulers', e && e.message || e); }
    try { readScroll(on); } catch (e) { log('reading view: scroll', e && e.message || e); }
    readLayout();
    if (on) readPage();
  }
  // the state the app's CI probe reads (ReadingView.swift, Autotest build): the editor's own facts, not the app's
  window.__xrReadState = function () {
    var api = window.__xrApi, ic = window.AscCommon && AscCommon.g_inputContext;
    var shown = function (id) { var e = document.getElementById(id); return e && e.offsetParent !== null && e.offsetHeight > 0 ? 1 : 0; };
    var view = 0;
    try { view = api && api.isRestrictionView && api.isRestrictionView() ? 1 : 0; } catch (e) {}
    // Word: where that page's top is in the view (CSS px), so the gate sees a Go to Page that lands past the top
    var top = '-';
    try {
      var pg = !PDFED && api.WordControl.m_oDrawingDocument.m_arrPages[hub.get('page') | 0];
      if (pg && pg.drawingPage) top = Math.round(pg.drawingPage.top);
    } catch (e) {}
    return 'read=' + (read.on ? 1 : 0) + ' view=' + view + ' input=' + (ic && ic.HtmlArea ? (ic.HtmlArea.readOnly ? 'ro' : 'rw') : '-') +
      ' toolbar=' + shown('toolbar') + ' status=' + shown('statusbar') + ' page=' + ((hub.get('page') | 0) + 1) + '/' + (hub.get('pages') | 0) +
      ' top=' + top;
  };
  // Edit / Done: 'ok <state>', or 'later' while the document is still opening (applied at content-ready then)
  window.__xrReadMode = function (on) {
    on = !!on;
    read.want = on;
    if (!READS) return 'no reading view here';
    if (!read.ready || !window.__xrApi) return 'later';
    try {
      readChrome(on);
      readRestriction();
      return 'ok ' + window.__xrReadState();
    } catch (e) { return 'error: ' + (e && e.message || e); }
  };
  // the capsule's Go to Page (0-based): the editor's own page jump (Word: GoToPage, the PDF viewer: navigateToPage)
  window.__xrReadGoTo = function (i) {
    var api = window.__xrApi;
    if (!api || !READS || !api.goToPage) return 'no editor';
    var n = 0;
    try { n = api.getCountPages() | 0; } catch (e) {}
    i = Math.max(0, Math.min(i | 0, n - 1));
    try { if (PDFED) api.goToPage(i); else wordGoTo(api, i); } catch (e) { return 'error: ' + (e && e.message || e); }
    readPage();
    setTimeout(readPage, 400);                     // after the scroll has landed
    return 'ok ' + (i + 1) + '/' + n;
  };
  // content-ready: a page loaded in reading state hides its chrome now (before the first paint) and restricts the
  // engine one task later
  function readOpen() {
    read.ready = true;
    if (READS && window.__xrApi) { try { readWatch(window.__xrApi); } catch (e) {} }
    if (READS && window.__xrApi) { try { pillFollow(window.__xrApi); } catch (e) { log('page pill', e && e.message || e); } }   /*XR-ANDROID*/ // F-015
    if (!READS || !read.want) return;
    try { readChrome(true); readKeyboard(true); } catch (e) { log('reading view: open', e && e.message || e); }
    setTimeout(function () {
      try {
        if (read.want) { readRestriction(); readRulers(read.on); readPage(); }
        log('reading view at open: ' + window.__xrReadState());
      } catch (e) { log('reading view: open', e && e.message || e); }
    }, 0);
    // the count once the opening has settled (the callbacks above normally have it already; logged for CI)
    setTimeout(function () {
      try { if (read.on) { readPage(); log('reading view 3 s after open: ' + window.__xrReadState()); } } catch (e) {}
    }, 3000);
  }

  var A = {
    // ---- identity / capabilities
    IsLocalFile: function () { return true; },
    IsFilePrinting: function () { return false; },
    // the slide show asks the desktop window to go full screen: the app hides its bars itself (SlidesChrome, plan S4)
    SetFullscreen: noop,
    // ... and runs a presenter window beside it: there is none on iOS (EndDemonstration calls endReporter)
    startReporter: noop, endReporter: noop, sendToReporter: noop, sendFromReporter: noop,
    isSupportPlugins: function () { return false; },
    isSupportMacroses: function () { return false; },
    isSupportNetworkFunctionality: function () { return false; },
    isBlockchainSupport: function () { return false; },
    IsSignaturesSupport: function () { return false; },
    IsProtectionSupport: function () { return false; },
    IsSupportMedia: function () { return false; },
    CryptoMode: 0,
    getEngineVersion: function () { return 0; },
    GetSupportedScaleValues: function () { return [1, 1.25, 1.5, 1.75, 2]; },
    getViewportSettings: function () { return '{}'; },
    GetInstallPlugins: function () { return JSON.stringify([{ url: '', pluginsData: [] }, { url: '', pluginsData: [] }]); },  // [system, user]
    GetFontThumbnailHeight: function () { return 28; },
    getDictionariesPath: function () { return ''; },
    CheckUserId: function () { return 'xr-ios'; },
    CreateEditorApi: function (api) {
      window.__xrApi = api;
      try { watchState(api); } catch (e) { log('state channel', e && e.message || e); }
      // phones: show the whole page width instead of 100% zoom running off the screen
      try {
        api.asc_registerCallback('asc_onDocumentContentReady', function () {
          if (Math.min(window.innerWidth, screen.width) < 700) {
            // presentations: the slide strip would take half the phone; start with the slide at full width
            // (through the UI's own toggle so its button stays in sync, then let the layout re-measure)
            // (the UI wires its controllers a moment after the engine reports ready: wait for that)
            if (/presentationeditor/.test(location.pathname)) {
              var tries = 0, t = setInterval(function () {
                var lm = window.PE && PE.getController && PE.getController('LeftMenu');
                if (!(lm && lm.api && lm.leftMenu && lm.leftMenu.btnThumbs)) { if (++tries > 40) clearInterval(t); return; }
                clearInterval(t);
                try {
                  lm.leftMenu.btnThumbs.toggle(false);
                  if (window.Common && Common.NotificationCenter) Common.NotificationCenter.trigger('layout:changed', 'leftmenu');
                  window.dispatchEvent(new Event('resize'));
                } catch (e) { log('thumbnails', e); }
              }, 250);
            }
          }
          readOpen();                     // reading view (plan S2): a page loaded in reading state hides its chrome now
          H.command && H.command('ready', '');
        });
      } catch (e) { log('ready hook', e); }
      var send = api.sendEvent;           // report engine errors to the host log (with where they came from)
      api.sendEvent = function (name) {
        // a long press on touch: the native edit menu instead of the desktop right-click menu (plan S5, editMenu)
        if (name === 'asc_onContextMenu' && arguments[1] && editMenu.take(arguments[1])) return;
        if (name === 'asc_onError') log('engine error id=' + arguments[1] + ' level=' + arguments[2] + ' @ ' + (new Error().stack || '').split('\n').slice(2, 6).join(' <- ').replace(/https?:\/\/[^ )]*\//g, ''));
        return send.apply(this, arguments);
      };
    },
    GetEncryptedHeader: function () { return 'ENCRYPTED;'; },
    getFontsSprite: function (scale) { return H.fontsSprite ? H.fontsSprite(scale || '') : ''; },
    CheckNeedWheel: function () { return false; },
    features: {},

    // ---- open: host bytes -> x2t -> Editor.bin (+ pictures) -> engine, the way the desktop does it
    LocalStartOpen: function () {
      var name, t0 = Date.now();
      H.openFile().then(function (f) {
        name = f.name;
        log('open', name, f.data.byteLength, 'bytes');
        if (ext(name) === 'pdf') return { data: f.data, media: [], ms: 0 };   // the PDF editor reads the file itself
        return x2t(name, f.data, 'Editor.bin');
      }).then(function (r) {
        log('converted to Editor.bin', r.data.byteLength, 'bytes,', r.media.length, 'pictures,', r.ms, 'ms convert,',
            Date.now() - t0, 'ms since open (incl. first x2t load)');
        opened = { name: name, ext: ext(name), bin: r.data };
        return Promise.all(r.media.map(function (m) { media[m.name] = m.data; return H.putMedia(m.name, m.data); }));
      }).then(function () {
        window.DesktopOfflineAppDocumentEndLoad(DOC_URL, 'binary_content://xr-open', opened.bin.byteLength);
      }).catch(function (e) {
        log('open failed', e && e.message || e);
        window.DesktopOfflineAppDocumentEndLoad(DOC_URL, '', 0);
      });
    },
    GetOpenedFile: function () { return opened ? (opened.ext === 'pdf' ? opened.bin.slice(0) : opened.bin) : null; },
    LocalFileGetSourcePath: function () { return ''; },
    LocalFileGetSaved: function () { return true; },
    LocalFileGetOpenChangesCount: function () { return 0; },
    LocalFileRecovers: function () { return '[]'; },
    LocalFileRecents: function () { return '[]'; },
    IsLocalFileExist: function () { return false; },
    SetDocumentName: function (n) { hub.set('title', String(n || '')); H.command && H.command('title', n); },
    SetLocalRestrictions: noop,
    SetAdvancedOptions: noop,
    onDocumentModifiedChanged: function (m) {
      if (m) hub.set('saved', false);           // 'saved' = written to the file and unchanged since
      hub.set('modified', !!m);
      H.command && H.command('modified', m ? '1' : '0');
    },
    onDocumentContentReady: function () { H.command && H.command('ready', ''); },
    LocalFileSaveChanges: noop,
    OnSave: noop,                         // 'save round finished' notice for the desktop shell
    AddChanges: noop,

    // ---- save: engine -> Editor.bin -> x2t -> original format -> host
    LocalFileSave: function (param, password, docinfo, fileType) {
      var ed = editor();
      var done = function (err) {
        if (err === 0) hub.set('saved', true);  // the file holds the document (a Save As copy ends with 1: not this file)
        try { window.DesktopOfflineAppDocumentEndSave(err, '', ''); } catch (e) { log('endsave', e); }
      };
      if (!ed || !opened) { log('save: nothing open'); return done(2); }
      log('save start', opened.name);
      var t0 = Date.now(), bin;
      if (opened.ext === 'pdf') return savePdf(ed, done, t0);
      try { bin = engineBin(ed); } catch (e) { log('save: serialize failed', e); return done(2); }
      if (/saveas=true/.test(param || '')) {
        // A format chosen in the File menu's "Download As" tiles (fileType != 0) is used directly when it really
        // works; without one (the desktop's Save As / Ctrl+Shift+S, which ask a native dialog) the app lists them.
        var fmts = saveAsFormats();
        if (!fmts.length) { log('save as: no formats here'); return done(1); }
        if (pendingCopy) pendingCopy.done(1);
        pendingCopy = { bin: bin, done: done };
        var direct = fmts.filter(function (x) { return x[1] === fileType; })[0];
        log('save as: asking for a format', fileType ? '(editor asked for ' + fileType + ')' : '');
        if (direct) return window.__xrSaveAs(direct[0]);
        return H.command && H.command('saveas', fmts.map(function (x) { return x[0]; }).join(','));
      }
      var list = Object.keys(media).map(function (n) { return { name: n, data: media[n].slice(0) }; });
      x2t('Editor.bin', bin.buffer, 'out.' + opened.ext, list).then(function (r) {
        return H.saveFile(opened.name, r.data).then(function () {
          log('saved', opened.name, r.data.byteLength, 'bytes in', Date.now() - t0, 'ms');
          done(0);
        });
      }).catch(function (e) { log('save failed', e && e.message || e); done(2); });
    },

    // ---- pictures: picked by the user -> stored as document media
    OpenFilenameDialog: function (filter, multi, cb) {
      if (!H.pickFile) return cb('');
      H.pickFile(filter).then(function (f) {
        if (!f) return cb('');
        var key = 'xr-pick:' + (++pickSeq); picked[key] = f; cb(key);
      }, function () { cb(''); });
    },
    LocalFileGetImageUrl: function (path) {               // returns the media name the engine records
      var f = picked[path];
      if (!f) return path;
      var n = 'image_xr' + Date.now().toString(36) + pickSeq + '.' + ext(f.name);
      media[n] = f.data; H.putMedia(n, f.data);
      delete picked[path];
      return n;
    },
    LocalFileGetImageUrlCorrect: function (url) { return url; },
    GetImageBase64: function () { return ''; },
    GetImageOriginalSize: function () { return { W: 0, H: 0 }; },
    GetImageFormat: function () { return 0; },
    IsImageFile: function (p) { return /\.(png|jpe?g|gif|bmp|webp|heic)$/i.test(p || ''); },
    GetDropFiles: function () { return []; },

    // ---- UI plumbing the desktop shell answers
    execCommand: function (cmd, param) {
      if (cmd === 'editor:event') {
        try { var o = JSON.parse(param); if (o.action === 'file:close') return H.command && H.command('close', ''); } catch (e) {}
      }
      if (cmd === 'go:folder' || (cmd === 'title:button' && /"home"/.test(param || ''))) return H.command && H.command('close', '');
      H.command && H.command(cmd, param || '');
    },
    Copy: function () { copyCut(false); },
    Cut: function () { copyCut(true); },
    Paste: function () { H.command && H.command('paste', ''); },
    sendSystemMessage: noop,
    CallInAllWindows: noop,
    SpellCheck: noop,
    Print: noop, Print_Start: noop, Print_Page: noop, Print_End: noop,
    DownloadFiles: noop,
    MediaStart: noop, CallMediaPlayerCommand: noop,
    SaveQuestion: function () { return 0; },
    LoadJS: function () { return 2; },
    RemoveFile: noop,
    PreloadCryptoImage: noop,
    buildCryptedStart: noop, buildCryptedEnd: noop,
    convertFile: noop,
    startExternalConvertation: noop,
    openExternalReference: noop,

    // ---- feature probes answered "not here" on purpose: the editors only test whether these exist, and undefined
    // keeps their non-desktop path (exactly what the unknown-member Proxy below returned). Listed so that the CI gate
    // (check_saved.py) can fail on every NEW 'missing AscDesktopEditor.*' line after an editor update.
    LocalFileOpenRecover: undefined,          // the desktop start page's crash-recovery list
    isSupportBinaryFontsSprite: undefined,    // font picker keeps the picture sprite the app serves (fontsSprite)
    onFileLockedClose: undefined              // spreadsheets: tell the desktop window a cell is being edited
  };

  // Unknown members: log once so the harness shows what else the editors ask for. CI fails on any such line
  // (scripts/check_saved.py): add the member above - implemented, or as a deliberate undefined probe.
  var seen = {};
  window.AscDesktopEditor = (typeof Proxy === 'function') ? new Proxy(A, {
    get: function (t, k) {
      if (k in t) return t[k];
      if (typeof k === 'string' && !seen[k]) { seen[k] = 1; log('missing AscDesktopEditor.' + k); }
      return undefined;
    }
  }) : A;


  // ---------------------------------------------------------------- engine patches (re-applied while it loads:
  // the local-mode module installs its own versions after the base ones)
  // phones: touch-sized header rows. The editors lay their rows out with fixed heights (title 28, tabs 32) read from
  // InternalSettings when the viewport is built - set larger ones as soon as the settings exist, before that.
  // (PHONE / TABLET: the design chosen from the window at open, top of this file - plan S6)
  function phoneHeights() {
    var S = window.Common && Common.Utils && Common.Utils.InternalSettings;
    if (!S || S.get('xr-phone')) return;
    S.set('xr-phone', true);
    // every device: no title row (hidden in hideDesktopOnly - the app's top bar replaces it), so the File menu panel,
    // placed at "tabs + title height", starts right under the tabs
    S.set('document-title-height', 0);
    if (!(PHONE || TABLET)) return;
    var tabs = PHONE ? 46 : 40;
    S.set('toolbar-height-tabs', tabs);
    S.set('toolbar-height-tabs-top-title', tabs);
    S.set('toolbar-height-compact', tabs);
    S.set('toolbar-height-normal', tabs + (S.get('toolbar-height-controls') || 84));
  }

  // phones: the ribbon's own overflow logic moves whole groups (font, paragraph, styles) into a "more" menu whose button
  // does not show on a phone-width folded toolbar - only cut / copy / paste stayed reachable. On phones every group stays
  // in its tab and the tab's row scrolls sideways under the finger instead.
  function phoneRibbon() {
    var M = window.Common && Common.UI && Common.UI.Mixtbar;
    if (!PHONE || !M || M.prototype.__xrPhone) return;
    M.prototype.__xrPhone = true;
    M.prototype.resizeToolbar = function () {
      var $active = this.$panels && this.$panels.filter('.active');
      if (this.$moreBar && $active && $active.length) {          // anything moved earlier goes back into its tab
        var back = this.$moreBar.children('.group,.separator,[data-hidden-tb-item]');
        if (back.length) $active.append(back);
      }
      $active && $active.find('.more-box').css('display', 'none');
    };
    M.prototype.resizeToolbar.__xr = true;
  }

  // iPad: the layout reserves "toolbar-height-normal" for the ribbon. phoneHeights sets it before the viewport is built
  // when it wins the race with the editor's start-up, but the controls row's real height is only known once the touch
  // CSS applies. So, once the ribbon exists: measure the tabs row and the controls row, store the real values and,
  // if the layout reserved less (the bottom of the ribbon was cut off), give the ribbon its height and re-lay out.
  function fitRibbon() {
    var S = window.Common && Common.Utils && Common.Utils.InternalSettings;
    if (!TABLET || !S) return;
    var tb = document.querySelector('#toolbar .toolbar'), tabs = tb && tb.querySelector('.box-tabs'),
      bc = tb && tb.querySelector('.box-controls');
    if (!tb || !tabs || !bc || !bc.offsetHeight || tb.classList.contains('folded')) return;
    var app = window.DE || window.PE || window.SSE || window.PDFE, vl = null;
    try { vl = app && app.getController('Viewport').viewport.vlayout; } catch (e) {}
    var item = vl && vl.getItem && vl.getItem('toolbar');
    if (!item) return;
    var ctrl = bc.offsetHeight, normal = tabs.offsetHeight + ctrl;
    if (S.get('toolbar-height-controls') !== ctrl) S.set('toolbar-height-controls', ctrl);
    if (S.get('toolbar-height-normal') !== normal) S.set('toolbar-height-normal', normal);
    if (item.height >= normal) return;
    item.height = normal;
    try { Common.NotificationCenter.trigger('layout:changed', 'toolbar'); } catch (e) { log('ribbon', e); }
  }

  function patchEngine() {
    phoneHeights();
    fitRibbon();
    phoneRibbon();
    // fonts: the desktop loads "ascdesktop://fonts/<id>"; the host maps ids to its bundled files
    if (window.AscFonts && AscFonts.CFontFileLoader) {
      var P = AscFonts.CFontFileLoader.prototype;
      if (!(P.LoadFontAsync && P.LoadFontAsync.__xr)) {
        P.LoadFontAsync = function (basePath, callback) {
          this.callback = callback;
          if (-1 !== this.Status) return true;
          this.Status = 2;
          var self = this;
          fetch(H.fontUrl(this.Id)).then(function (r) { if (!r.ok) throw r.status; return r.arrayBuffer(); }).then(function (buf) {
            self.Status = 0;
            var streams = AscFonts.g_fonts_streams, i = streams.length, d = new Uint8Array(buf);
            streams[i] = new AscFonts.FontStream(d, d.length);
            self.SetStreamIndex(i);
            self.callback && self.callback();
            self["externalCallback"] && self["externalCallback"]();
          }).catch(function (e) { self.Status = 1; log('font failed', self.Id, e); });
        };
        P.LoadFontAsync.__xr = true;
        P['LoadFontAsync'] = P.LoadFontAsync;
      }
    }
    // pictures: file:///xr-doc/media/<name>  <->  host media URL
    if (window.AscCommon && AscCommon.DocumentUrls) {
      var D = AscCommon.DocumentUrls.prototype;
      var out = function (u) { return (typeof u === 'string' && u.indexOf(MEDIA_PREFIX) === 0) ? H.mediaUrl(u.substring(MEDIA_PREFIX.length)) : u; };
      ['getImageUrl', 'getUrl'].forEach(function (fn) {
        var orig = D[fn];
        if (!orig || orig.__xr) return;
        D[fn] = function () { return out(orig.apply(this, arguments)); };
        D[fn].__xr = true;
      });
      var origLocal = D.getImageLocal;
      if (origLocal && !origLocal.__xr) {
        D.getImageLocal = function (url) {
          var base = H.mediaUrl('');
          if (typeof url === 'string' && url.indexOf(base) === 0) return decodeURIComponent(url.substring(base.length));
          return origLocal.apply(this, arguments);
        };
        D.getImageLocal.__xr = true;
      }
    }
  }
  var tries = 0, timer = setInterval(function () { patchEngine(); if (++tries > 2400) clearInterval(timer); }, 25);

  window.addEventListener('unhandledrejection', function (e) {
    var r = e.reason;
    log('unhandled rejection: ' + String(r && (r.stack || r.message) || r).slice(0, 400));
  });
  window.addEventListener('error', function (e) { log('error: ' + (e.message || '') + ' @ ' + (e.filename || '').split('/').pop() + ':' + e.lineno); });

  log('xr-host ready in', location.pathname.split('/').slice(-3).join('/'));
})();
