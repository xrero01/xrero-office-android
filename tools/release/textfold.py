"""Text folding and the shared banned-word rows for the Android release gates.

fold() / fold_rx() and the two "decision D" rows (D_ANY, D_AR) are copied from the reviewed website gate
v20/office-pages-2009/golive-21.0/tools/check_pages.py (round 11), so the Play listing and the in-app strings are
checked with the same Arabic folding the 21.0 pages were checked with:

* _fold_chars(): NFKD (Arabic presentation forms and full-width Latin -> plain letters), drop every combining mark
  (harakat, shadda, sukun, superscript alef, hamza/madda marks, Latin accents), every format character (ZWJ, ZWNJ,
  LRM, RLM, ALM, bidi controls, BOM, soft hyphen), the tatweel and the high hamza; map the alef forms -> ا,
  ى / Farsi yeh -> ي, ة and the other ha forms -> ه, Farsi / swash kaf and gaf -> ك, پ ڤ چ ژ -> ب ف ج ز.
* fold(): also turns every dash / underscore into '-', white space into one space, and a run of spaces and dashes
  that holds a dash into one '-'.
* fold_rx(): folds a pattern's letters and lets each literal space also be a '-' or nothing, so «مفتوح المصدر»
  also catches «مفتوح-المصدر» and «مفتوحالمصدر».

Only the standard library is used (CI runs plain python3).
"""
import functools
import re
import unicodedata

_FOLD_LETTERS = str.maketrans({
    'ٱ': 'ا', 'ٲ': 'ا', 'ٳ': 'ا', 'ٵ': 'ا',
    'ى': 'ي', 'ی': 'ي',
    'ة': 'ه', 'ە': 'ه', 'ہ': 'ه', 'ھ': 'ه',
    'ک': 'ك', 'ڪ': 'ك', 'گ': 'ك',
    'پ': 'ب', 'ڤ': 'ف', 'چ': 'ج', 'ژ': 'ز',
})
_FOLD_DROP = frozenset((0x0640, 0x0674))   # tatweel, high hamza


def _fold_chars(s):
    s = unicodedata.normalize('NFKD', s)
    s = ''.join(c for c in s if ord(c) not in _FOLD_DROP and unicodedata.category(c)[0] != 'M'
                and unicodedata.category(c) != 'Cf')
    return s.translate(_FOLD_LETTERS)


def fold(s):
    s = ''.join('-' if c == '\u2212' or unicodedata.category(c) in ('Pd', 'Pc') else c for c in _fold_chars(s))
    return re.sub(r' ?-[ -]*', '-', re.sub(r'\s+', ' ', s))


@functools.lru_cache(maxsize=None)
def fold_rx(rx):
    return _fold_chars(rx).replace(' ', '[ -]?')


def search_folded(pattern, text):
    """re.search of fold_rx(pattern) in fold(text); returns the match (its .string is the folded text) or None."""
    return re.search(fold_rx(pattern), fold(text))


# Owner decision D (17 Nov 2026): no open-source / AGPL wording in any store text. Same rows as check_pages.py.
D_ANY = r'(?i)AGPL|Affero|\bL?GPL(?:v?\d|\b)|open[\s-]?source|source[\s-]code|/office/source'
D_AR = (r'مفتوح المصدر|مفتوحة المصدر|المصدر المفتوح|مصدر مفتوح|الشيفرة المصدرية|الكود المصدري|شيفرة المصدر|'
        r'الشفرة المصدرية|شفرة المصدر|كود مصدري|التعليمات البرمجية المصدر|البرمجيات الحرة|برمجيات حرة|شيفرة مصدرية|'
        r'شفرة مصدرية|مصادر مفتوحة|المصادر المفتوحة|مفتوحة المصادر|مفتوح المصادر|البرمجيات الحرّة|برمجيات حرّة|'
        r'للمصدر المفتوح|للمصادر المفتوحة|للكود المصدري|للبرمجيات الحرة|للبرمجيات الحرّة|مصدره مفتوح|مصدرها مفتوح|'
        r'شيفرته المصدرية|شيفرتها المصدرية|شفرته المصدرية|شفرتها المصدرية|كوده المصدري|كودها المصدري|البرامج الحرة|'
        r'برامج حرة|البرامج الحرّة|برامج حرّة|كود المصدر|أكواد مصدرية|الأكواد المصدرية|شيفرات المصدر|'
        r'الشيفرات المصدرية|شفرات المصدر|الشفرات المصدرية|أوبن سورس|اوبن سورس|سورس كود|\b[وفبلك]?[جغ]نو\b|'
        r'(?i:\bGNU\b)|AGPL')
