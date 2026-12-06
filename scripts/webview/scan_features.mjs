// scan_features.mjs <assembled web folder> --out <json> --md <md>
//
// Static half of the WebView minimum (.github/workflows/webview-gate.yml): parses EVERY JavaScript file the app ships
// (the assembled assets/web folder: editors, sdkjs, x2t.js, xr-host.js, inline <script>s of the HTML pages) with a
// standards-complete parser (acorn, ecmaVersion "latest") and lists the language syntax that needs a newer engine
// than Chromium 74 - with the first Android WebView version that supports each, read from MDN's browser-compat-data
// (BCD, the "webview_android" column). A script that uses syntax its engine does not know is a SyntaxError as a whole:
// none of it runs. So the highest syntax version found is a HARD floor for the app's WebView minimum.
//
// It also lists, as CANDIDATES only (heuristic, never a verdict on its own):
//   - calls of newer built-ins (Object.hasOwn, structuredClone, .at(), .findLast(), ...): only fatal when called
//     unguarded on a path that runs; method names can belong to other objects (Backbone collections have .at());
//   - newer CSS in stylesheets and in style strings of scripts (:has(), :is(), container queries, ...): an unknown
//     selector drops that one rule (a visual difference, not a failure) - unless it is used in querySelector() /
//     matches() / closest(), which throw. Those calls are listed separately.
// The dynamic half (run_chromium.py) runs the editors in real old Chromium builds and decides.
import fs from 'node:fs';
import path from 'node:path';
import { createRequire } from 'node:module';
import * as acorn from 'acorn';
import * as walk from 'acorn-walk';

const require = createRequire(import.meta.url);
const bcd = require('@mdn/browser-compat-data');
const bcdVersion = (() => { try { return require('@mdn/browser-compat-data/package.json').version; } catch { return bcd.__meta?.version || '?'; } })();

const args = process.argv.slice(2);
const webDir = path.resolve(args[0]);
const outJson = args[args.indexOf('--out') + 1];
const outMd = args[args.indexOf('--md') + 1];
const BASELINE = 74;          // Chromium of the API 29 emulator's stock WebView: anything at or below is not listed

// ------------------------------------------------------------------------------------------------ BCD lookups
function node(p) { return p.split('.').reduce((o, k) => (o ? o[k] : undefined), bcd); }
function verNum(v) {
  if (typeof v !== 'string') return null;
  const n = parseFloat(v.replace(/^[≤<=~]+/, ''));
  return Number.isFinite(n) ? n : null;
}
function firstFull(stmts) {
  const list = Array.isArray(stmts) ? stmts : [stmts];
  const ok = list.filter((s) => s && !s.flags && !s.prefix && !s.alternative_name && !s.partial_implementation
    && s.version_added && s.version_removed == null);
  const nums = ok.map((s) => verNum(s.version_added)).filter((n) => n != null);
  return nums.length ? Math.min(...nums) : null;
}
// one feature: the first existing BCD path wins; webview_android, else chrome_android, else chrome
function bcdMin(paths, fallback) {
  for (const p of paths) {
    const c = node(p)?.__compat;
    if (!c) continue;
    for (const b of ['webview_android', 'chrome_android', 'chrome']) {
      const v = firstFull(c.support?.[b]);
      if (v != null) return { version: v, source: `BCD ${p} (${b})` };
    }
  }
  return { version: fallback, source: `fallback (not in BCD ${bcdVersion}: ${paths.join(' | ')})` };
}

const SYNTAX = {
  optional_chaining: [['javascript.operators.optional_chaining'], 80],
  nullish_coalescing: [['javascript.operators.nullish_coalescing'], 80],
  logical_assignment: [['javascript.operators.logical_or_assignment', 'javascript.operators.logical_and_assignment'], 85],
  nullish_assignment: [['javascript.operators.nullish_coalescing_assignment'], 85],
  numeric_separators: [['javascript.grammar.numeric_separators'], 75],
  bigint_literal: [['javascript.builtins.BigInt'], 67],
  public_class_fields: [['javascript.classes.public_class_fields'], 72],
  static_class_fields: [['javascript.classes.static_class_fields'], 72],
  private_class_fields: [['javascript.classes.private_class_fields'], 74],
  private_class_methods: [['javascript.classes.private_class_methods'], 84],
  private_in: [['javascript.classes.private_class_fields_in', 'javascript.operators.in.private_class_fields'], 91],
  static_blocks: [['javascript.classes.static_initialization_blocks'], 94],
  optional_catch_binding: [['javascript.statements.try_catch.optional_catch_binding'], 66],
  for_await_of: [['javascript.statements.for_await...of', 'javascript.statements.for_await_of'], 63],
  async_generators: [['javascript.statements.async_function*', 'javascript.statements.async_generator_function'], 63],
  object_spread: [['javascript.operators.spread.spread_in_object_literals'], 60],
  object_rest: [['javascript.operators.destructuring.rest_in_objects'], 60],
  dynamic_import: [['javascript.operators.import'], 63],
  import_meta: [['javascript.operators.import_meta'], 64],
  top_level_await: [['javascript.operators.await.top_level'], 89],
  regexp_dotall_flag: [['javascript.builtins.RegExp.dotAll'], 62],
  regexp_named_groups: [['javascript.regular_expressions.named_capturing_group', 'javascript.builtins.RegExp.named_capture_groups'], 64],
  regexp_lookbehind: [['javascript.regular_expressions.lookbehind_assertion', 'javascript.builtins.RegExp.lookbehind_assertion'], 62],
  regexp_property_escapes: [['javascript.regular_expressions.unicode_character_class_escape', 'javascript.builtins.RegExp.property_escapes'], 64],
  regexp_indices_flag: [['javascript.builtins.RegExp.hasIndices'], 90],
  regexp_v_flag: [['javascript.builtins.RegExp.unicodeSets'], 112],
  regexp_modifiers: [['javascript.regular_expressions.modifier'], 125],
  hashbang: [['javascript.grammar.hashbang_comments'], 74],
};

// built-ins: [how to find it, BCD paths, fallback]
const API = {
  'Object.hasOwn': [{ obj: 'Object', prop: 'hasOwn' }, ['javascript.builtins.Object.hasOwn'], 93],
  'Object.fromEntries': [{ obj: 'Object', prop: 'fromEntries' }, ['javascript.builtins.Object.fromEntries'], 73],
  'Object.groupBy': [{ obj: 'Object', prop: 'groupBy' }, ['javascript.builtins.Object.groupBy'], 117],
  'Map.groupBy': [{ obj: 'Map', prop: 'groupBy' }, ['javascript.builtins.Map.groupBy'], 117],
  'Promise.any': [{ obj: 'Promise', prop: 'any' }, ['javascript.builtins.Promise.any'], 85],
  'Promise.allSettled': [{ obj: 'Promise', prop: 'allSettled' }, ['javascript.builtins.Promise.allSettled'], 76],
  'Promise.withResolvers': [{ obj: 'Promise', prop: 'withResolvers' }, ['javascript.builtins.Promise.withResolvers'], 119],
  'Array.fromAsync': [{ obj: 'Array', prop: 'fromAsync' }, ['javascript.builtins.Array.fromAsync'], 121],
  'Intl.Segmenter': [{ obj: 'Intl', prop: 'Segmenter' }, ['javascript.builtins.Intl.Segmenter'], 87],
  'Intl.ListFormat': [{ obj: 'Intl', prop: 'ListFormat' }, ['javascript.builtins.Intl.ListFormat'], 72],
  'Intl.DisplayNames': [{ obj: 'Intl', prop: 'DisplayNames' }, ['javascript.builtins.Intl.DisplayNames'], 81],
  'AbortSignal.timeout': [{ obj: 'AbortSignal', prop: 'timeout' }, ['api.AbortSignal.timeout_static'], 103],
  'AbortSignal.any': [{ obj: 'AbortSignal', prop: 'any' }, ['api.AbortSignal.any_static'], 116],
  'crypto.randomUUID': [{ prop: 'randomUUID' }, ['api.Crypto.randomUUID'], 92],
  structuredClone: [{ global: 'structuredClone' }, ['api.structuredClone'], 98],
  globalThis: [{ global: 'globalThis' }, ['javascript.builtins.globalThis'], 71],
  queueMicrotask: [{ global: 'queueMicrotask' }, ['api.queueMicrotask'], 71],
  WeakRef: [{ global: 'WeakRef' }, ['javascript.builtins.WeakRef'], 84],
  FinalizationRegistry: [{ global: 'FinalizationRegistry' }, ['javascript.builtins.FinalizationRegistry'], 84],
  AggregateError: [{ global: 'AggregateError' }, ['javascript.builtins.AggregateError'], 85],
  ClipboardItem: [{ global: 'ClipboardItem' }, ['api.ClipboardItem'], 76],
  CompressionStream: [{ global: 'CompressionStream' }, ['api.CompressionStream'], 80],
  DecompressionStream: [{ global: 'DecompressionStream' }, ['api.DecompressionStream'], 80],
  '.at()': [{ method: 'at' }, ['javascript.builtins.Array.at'], 92],
  '.findLast()': [{ method: 'findLast' }, ['javascript.builtins.Array.findLast'], 97],
  '.findLastIndex()': [{ method: 'findLastIndex' }, ['javascript.builtins.Array.findLastIndex'], 97],
  '.replaceAll()': [{ method: 'replaceAll' }, ['javascript.builtins.String.replaceAll'], 85],
  '.matchAll()': [{ method: 'matchAll' }, ['javascript.builtins.String.matchAll'], 73],
  '.flat()': [{ method: 'flat' }, ['javascript.builtins.Array.flat'], 69],
  '.flatMap()': [{ method: 'flatMap' }, ['javascript.builtins.Array.flatMap'], 69],
  '.toSorted()': [{ method: 'toSorted' }, ['javascript.builtins.Array.toSorted'], 110],
  '.toReversed()': [{ method: 'toReversed' }, ['javascript.builtins.Array.toReversed'], 110],
  '.toSpliced()': [{ method: 'toSpliced' }, ['javascript.builtins.Array.toSpliced'], 110],
  '.isWellFormed()': [{ method: 'isWellFormed' }, ['javascript.builtins.String.isWellFormed'], 111],
  '.replaceChildren()': [{ method: 'replaceChildren' }, ['api.Element.replaceChildren'], 86],
  '.checkVisibility()': [{ method: 'checkVisibility' }, ['api.Element.checkVisibility'], 105],
  '.showPicker()': [{ method: 'showPicker' }, ['api.HTMLInputElement.showPicker'], 99],
  '.requestSubmit()': [{ method: 'requestSubmit' }, ['api.HTMLFormElement.requestSubmit'], 76],
};

// CSS: [regex, BCD paths, fallback]; found in .css files and in string literals of scripts
const CSS = {
  ':has()': [/:has\(/, ['css.selectors.has'], 105],
  ':is()': [/:is\(/, ['css.selectors.is'], 88],
  ':where()': [/:where\(/, ['css.selectors.where'], 88],
  ':focus-visible': [/:focus-visible/, ['css.selectors.focus-visible'], 86],
  '@container': [/@container\b|container-type\s*:/, ['css.at-rules.container'], 105],
  '@layer': [/@layer\b/, ['css.at-rules.layer'], 99],
  'aspect-ratio': [/(^|[;{\s])aspect-ratio\s*:/, ['css.properties.aspect-ratio'], 88],
  'inset (shorthand)': [/(^|[;{\s])inset\s*:/, ['css.properties.inset'], 87],
  'gap in flex layout': [/(^|[;{\s])(row-|column-)?gap\s*:/, ['css.properties.gap.flex_context'], 84],
  'dynamic viewport units (dvh/svh/lvh)': [/\d(dvh|svh|lvh|dvw|svw|lvw)\b/, ['css.types.length.viewport_percentage_units_dynamic'], 108],
  'color-mix()': [/color-mix\(/, ['css.types.color.color-mix'], 111],
  'accent-color': [/(^|[;{\s])accent-color\s*:/, ['css.properties.accent-color'], 93],
  'scrollbar-gutter': [/scrollbar-gutter\s*:/, ['css.properties.scrollbar-gutter'], 94],
  'scrollbar-width': [/scrollbar-width\s*:/, ['css.properties.scrollbar-width'], 121],
  'text-wrap': [/text-wrap\s*:/, ['css.properties.text-wrap'], 114],
  'overflow: clip': [/overflow(-[xy])?\s*:\s*clip/, ['css.properties.overflow.clip'], 90],
  'content-visibility': [/content-visibility\s*:/, ['css.properties.content-visibility'], 85],
  '@property': [/@property\b/, ['css.at-rules.property'], 85],
  'CSS nesting (&)': [/\{[^{}]*&[\s.:#\[>+~]/, ['css.selectors.nesting'], 112],
};
const SELECTOR_CALLS = new Set(['querySelector', 'querySelectorAll', 'matches', 'closest', 'webkitMatchesSelector']);
const CSS_ONLY_IN_STYLESHEETS = new Set(['CSS nesting (&)']);   // too noisy to look for in script strings
// lookup tables for the walk (it visits every node of multi-megabyte bundles)
const API_GLOBAL = new Map(), API_PROP = new Map(), API_METHOD = new Map();
for (const [k, [how]] of Object.entries(API)) {
  if (how.global) API_GLOBAL.set(how.global, k);
  else if (how.method) API_METHOD.set(how.method, k);
  else (API_PROP.get(how.prop) || API_PROP.set(how.prop, []).get(how.prop)).push([k, how.obj]);
}

// ------------------------------------------------------------------------------------------------ the walk
const found = { syntax: {}, api: {}, css: {}, selectorCalls: {} };
const parseErrors = [];
let files = 0, bytes = 0, inlineScripts = 0;

function rel(f) { return path.relative(webDir, f).split(path.sep).join('/'); }
function lineOf(src, pos) { let n = 1; for (let i = 0; i < pos && i < src.length; i++) if (src.charCodeAt(i) === 10) n++; return n; }
function note(group, key, file, src, pos) {
  const g = found[group][key] || (found[group][key] = { count: 0, files: {} });
  g.count++;
  const fe = g.files[file] || (g.files[file] = { count: 0, samples: [] });
  fe.count++;
  if (fe.samples.length < 2 && src != null) {
    const ln = lineOf(src, pos);
    const s = Math.max(0, pos - 50);
    fe.samples.push({ line: ln, at: src.slice(s, pos + 70).replace(/\s+/g, ' ') });
  }
}

function regexFeatures(pattern, flags, cb) {
  if (flags.includes('s')) cb('regexp_dotall_flag');
  if (flags.includes('d')) cb('regexp_indices_flag');
  if (flags.includes('v')) cb('regexp_v_flag');
  if (/\(\?<(?![=!])[A-Za-z_$]/.test(pattern)) cb('regexp_named_groups');
  if (/\(\?<[=!]/.test(pattern)) cb('regexp_lookbehind');
  if ((flags.includes('u') || flags.includes('v')) && /\\[pP]\{/.test(pattern)) cb('regexp_property_escapes');
  if (/\(\?[ims]*-?[ims]+:/.test(pattern)) cb('regexp_modifiers');
}

function scanCssText(text, file, src, pos, stylesheet) {
  for (const [k, [re]] of Object.entries(CSS)) {
    if (!stylesheet && CSS_ONLY_IN_STYLESHEETS.has(k)) continue;
    if (re.test(text)) note('css', k, file, src, pos);
  }
}

function scanJs(src, file) {
  let ast, mode = 'script';
  const opts = { ecmaVersion: 'latest', allowHashBang: true, allowReturnOutsideFunction: true };
  try { ast = acorn.parse(src, { ...opts, sourceType: 'script' }); }
  catch (e1) {
    try { ast = acorn.parse(src, { ...opts, sourceType: 'module', allowAwaitOutsideFunction: true }); mode = 'module'; }
    catch (e2) { parseErrors.push({ file, error: String(e1.message) }); return; }
  }
  if (src.startsWith('#!')) note('syntax', 'hashbang', file, src, 0);
  const S = (k, n) => note('syntax', k, file, src, n.start);
  walk.full(ast, (n) => {
    switch (n.type) {
      case 'ChainExpression': S('optional_chaining', n); break;
      case 'LogicalExpression': if (n.operator === '??') S('nullish_coalescing', n); break;
      case 'AssignmentExpression':
        if (n.operator === '||=' || n.operator === '&&=') S('logical_assignment', n);
        if (n.operator === '??=') S('nullish_assignment', n);
        break;
      case 'Literal':
        if (n.bigint != null) S('bigint_literal', n);
        else if (n.regex) regexFeatures(n.regex.pattern, n.regex.flags, (k) => S(k, n));
        else if (typeof n.value === 'number' && n.raw && n.raw.includes('_')) S('numeric_separators', n);
        else if (typeof n.value === 'string' && n.value.length > 3 && /[:{@;]/.test(n.value)) scanCssText(n.value, file, src, n.start);
        break;
      case 'TemplateElement':
        if (n.value && n.value.cooked && /[:{@;]/.test(n.value.cooked)) scanCssText(n.value.cooked, file, src, n.start);
        break;
      case 'PropertyDefinition':
        if (n.key && n.key.type === 'PrivateIdentifier') S('private_class_fields', n);
        else S(n.static ? 'static_class_fields' : 'public_class_fields', n);
        break;
      case 'MethodDefinition': if (n.key && n.key.type === 'PrivateIdentifier') S('private_class_methods', n); break;
      case 'StaticBlock': S('static_blocks', n); break;
      case 'BinaryExpression': if (n.operator === 'in' && n.left.type === 'PrivateIdentifier') S('private_in', n); break;
      case 'CatchClause': if (!n.param) S('optional_catch_binding', n); break;
      case 'ForOfStatement': if (n.await) S('for_await_of', n); break;
      case 'FunctionDeclaration': case 'FunctionExpression': if (n.async && n.generator) S('async_generators', n); break;
      case 'ObjectExpression': if (n.properties.some((p) => p.type === 'SpreadElement')) S('object_spread', n); break;
      case 'ObjectPattern': if (n.properties.some((p) => p.type === 'RestElement')) S('object_rest', n); break;
      case 'ImportExpression': S('dynamic_import', n); break;
      case 'MetaProperty': if (n.meta.name === 'import') S('import_meta', n); break;
      case 'NewExpression': case 'CallExpression': {
        const c = n.callee;
        // new RegExp('...', 'flags')
        if (c.type === 'Identifier' && c.name === 'RegExp' && n.arguments[0]?.type === 'Literal' && typeof n.arguments[0].value === 'string') {
          const fl = n.arguments[1]?.type === 'Literal' && typeof n.arguments[1].value === 'string' ? n.arguments[1].value : '';
          regexFeatures(n.arguments[0].value, fl, (k) => S(k, n));
        }
        if (n.type === 'CallExpression' && c.type === 'MemberExpression' && !c.computed && c.property.type === 'Identifier') {
          const m = c.property.name;
          if (API_METHOD.has(m)) note('api', API_METHOD.get(m), file, src, n.start);
          if (SELECTOR_CALLS.has(m) && n.arguments[0]?.type === 'Literal' && typeof n.arguments[0].value === 'string') {
            const sel = n.arguments[0].value;
            for (const k of [':has()', ':is()', ':where()', ':focus-visible']) {
              if (CSS[k][0].test(sel)) note('selectorCalls', k, file, src, n.start);
            }
          }
        }
        break;
      }
      case 'MemberExpression':
        if (!n.computed && n.property.type === 'Identifier' && API_PROP.has(n.property.name)) {
          for (const [k, obj] of API_PROP.get(n.property.name)) {
            if (!obj || (n.object.type === 'Identifier' && n.object.name === obj)) note('api', k, file, src, n.start);
          }
        }
        break;
      case 'Identifier':
        if (API_GLOBAL.has(n.name)) note('api', API_GLOBAL.get(n.name), file, src, n.start);
        break;
      default:
    }
  });
  return mode;
}

function* listFiles(dir) {
  for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, e.name);
    if (e.isDirectory()) yield* listFiles(p);
    else yield p;
  }
}

const modules = [];
for (const f of listFiles(webDir)) {
  const ext = path.extname(f).toLowerCase();
  if (!['.js', '.mjs', '.css', '.html', '.htm'].includes(ext)) continue;
  const src = fs.readFileSync(f, 'utf8');
  files++; bytes += src.length;
  const r = rel(f);
  if (ext === '.css') { scanCssText(src, r, src, 0, true); continue; }
  if (ext === '.html' || ext === '.htm') {
    for (const m of src.matchAll(/<script(?![^>]*\bsrc=)[^>]*>([\s\S]*?)<\/script>/gi)) {
      if (m[1].trim()) { inlineScripts++; scanJs(m[1], r + ' (inline script)'); }
    }
    for (const m of src.matchAll(/<style[^>]*>([\s\S]*?)<\/style>/gi)) scanCssText(m[1], r + ' (inline style)', src, m.index, true);
    continue;
  }
  if (scanJs(src, r) === 'module') modules.push(r);
}

// ------------------------------------------------------------------------------------------------ verdicts
function rows(group, table, kind) {
  return Object.entries(found[group]).map(([k, v]) => {
    const def = table[k];
    const paths = group === 'syntax' ? def[0] : def[1];
    const fb = group === 'syntax' ? def[1] : def[2];
    const m = bcdMin(paths, fb);
    const filesSorted = Object.entries(v.files).sort((a, b) => b[1].count - a[1].count);
    return { feature: k, kind, minWebView: m.version, source: m.source, count: v.count, fileCount: filesSorted.length,
             files: filesSorted.slice(0, 8).map(([f, e]) => ({ file: f, count: e.count, samples: e.samples })) };
  }).sort((a, b) => b.minWebView - a.minWebView || a.feature.localeCompare(b.feature));
}
const syntax = rows('syntax', SYNTAX, 'HARD (syntax: the whole script fails to parse below this version)');
const api = rows('api', API, 'CANDIDATE (built-in: fails only where called unguarded)');
const css = rows('css', CSS, 'SOFT (style rule dropped below this version)');
const selectorCalls = rows('selectorCalls', Object.fromEntries(Object.entries(CSS).map(([k, v]) => [k, [v[0], v[1], v[2]]])), 'HARD-CANDIDATE (selector in a DOM query call throws)');
const max = (list) => list.reduce((m, r) => Math.max(m, r.minWebView), 0);
const report = {
  tool: { acorn: acorn.version, bcd: bcdVersion, node: process.version },
  web: webDir, files, megabytes: +(bytes / 1048576).toFixed(1), inlineScripts, modules, parseErrors,
  floors: {
    syntax: max(syntax), selectorCalls: max(selectorCalls), apiCandidates: max(api), css: max(css),
  },
  syntax: syntax.filter((r) => r.minWebView > BASELINE), api: api.filter((r) => r.minWebView > BASELINE),
  css: css.filter((r) => r.minWebView > BASELINE), selectorCalls,
  syntaxAtOrBelowBaseline: syntax.filter((r) => r.minWebView <= BASELINE).map((r) => `${r.feature} (${r.minWebView})`),
};
fs.writeFileSync(outJson, JSON.stringify(report, null, 1));

const md = [];
md.push(`## Static scan of the shipped web layer (${files} files, ${report.megabytes} MB of text; ${inlineScripts} inline scripts)`);
md.push(`acorn ${acorn.version}, MDN browser-compat-data ${bcdVersion} (webview_android column). Parse errors: ${parseErrors.length}.`);
md.push('');
md.push(`| Floor | WebView major |\n|---|---|\n| syntax (hard: the script cannot load at all below it) | **${report.floors.syntax}** |\n| selectors in DOM query calls (throw below it) | ${report.floors.selectorCalls || '-'} |\n| newest built-in named in the code (candidate only) | ${report.floors.apiCandidates || '-'} |\n| newest CSS (rule dropped below it) | ${report.floors.css || '-'} |`);
const table = (title, list) => {
  if (!list.length) return;
  md.push('', `### ${title}`, '', '| Feature | WebView | Uses | Files | First files |', '|---|---|---|---|---|');
  for (const r of list) md.push(`| ${r.feature} | ${r.minWebView} | ${r.count} | ${r.fileCount} | ${r.files.slice(0, 3).map((f) => `${f.file} (${f.count})`).join('<br>')} |`);
};
table('Syntax newer than Chromium 74', report.syntax);
table('Selectors in querySelector / matches / closest', report.selectorCalls);
table('Built-ins newer than Chromium 74 named in the code (candidates)', report.api);
table('CSS newer than Chromium 74', report.css);
if (parseErrors.length) md.push('', '### Files that did not parse', '', ...parseErrors.slice(0, 20).map((e) => `- ${e.file}: ${e.error}`));
fs.writeFileSync(outMd, md.join('\n') + '\n');
console.log(md.join('\n'));
