#!/usr/bin/env python3
"""dexlink.py <app apk | folder of apks> <test apk> [--allow Lprefix/ ...] - the ciRelease link gate.

A static link check of an instrumentation APK against the R8-shrunk app it tests: every class, method and field the
test dex refers to must be defined in the test dex, in the app's dex or in the platform (android.*, java.*, ...).
AGP leaves the libraries the app already has (Compose, coroutines, androidx.test's shared parts, ...) out of the test
APK, so a class of theirs that only the tests use is removed by the app's R8 unless app/proguard-ci.pro keeps it: the
test process then dies at run time with NoClassDefFoundError / NoSuchMethodError (engine CI run 47626111711: all four
ciRelease runs died in AndroidJUnitRunner.onCreate on androidx.tracing.Trace). This finds it before any emulator.

Prints what is missing and exits 1 when anything is (2 on bad arguments). --allow PREFIX ignores type descriptors
starting with PREFIX: references that are never resolved at run time (hamcrest's integration adapters name easymock /
jmock, which nothing here uses).
"""
import struct, sys, zipfile, os, collections

FRAMEWORK = ("Landroid/", "Ljava/", "Ljavax/", "Ldalvik/", "Lorg/json/", "Lorg/xml/", "Lorg/w3c/", "Lsun/",
             "Llibcore/", "Lorg/apache/http/", "Lcom/android/internal/", "Ljunit/")


def uleb(b, o):
    r = s = 0
    while True:
        x = b[o]; o += 1
        r |= (x & 0x7f) << s
        if x < 0x80: return r, o
        s += 7


class Dex:
    def __init__(self, b):
        self.b = b
        u = lambda o: struct.unpack_from('<I', b, o)[0]
        (self.ns, so, self.nt, to, self.np, po, self.nf, fo, self.nm, mo, self.nc, co) = [u(52 + 4 + 4 * i) for i in range(12)]
        self.strs = []
        for i in range(self.ns):
            off = u(so + 4 * i)
            _, p = uleb(b, off)
            e = b.index(b'\0', p)
            self.strs.append(b[p:e].decode('utf-8', 'replace'))
        self.types = [self.strs[u(to + 4 * i)] for i in range(self.nt)]
        self.protos = []
        for i in range(self.np):
            ret, poff = u(po + 12 * i + 4), u(po + 12 * i + 8)
            ps = []
            if poff:
                n = u(poff)
                ps = [self.types[struct.unpack_from('<H', b, poff + 4 + 2 * k)[0]] for k in range(n)]
            self.protos.append('(' + ''.join(ps) + ')' + self.types[ret])
        self.fields = []
        for i in range(self.nf):
            c, t, n = struct.unpack_from('<HHI', b, fo + 8 * i)
            self.fields.append((self.types[c], self.strs[n], self.types[t]))
        self.methods = []
        for i in range(self.nm):
            c, p, n = struct.unpack_from('<HHI', b, mo + 8 * i)
            self.methods.append((self.types[c], self.strs[n], self.protos[p]))
        self.classes = {}
        for i in range(self.nc):
            cls, _, sup, ioff, _, _, cdoff, _ = struct.unpack_from('<8I', b, co + 32 * i)
            name = self.types[cls]
            supn = None if sup == 0xffffffff else self.types[sup]
            ifs = []
            if ioff:
                n = u(ioff)
                ifs = [self.types[struct.unpack_from('<H', b, ioff + 4 + 2 * k)[0]] for k in range(n)]
            ms, fs = set(), set()
            if cdoff:
                o = cdoff
                sf, o = uleb(b, o); inf, o = uleb(b, o); dm, o = uleb(b, o); vm, o = uleb(b, o)
                for cnt in (sf, inf):
                    idx = 0
                    for _ in range(cnt):
                        d, o = uleb(b, o); _, o = uleb(b, o); idx += d
                        f = self.fields[idx]; fs.add((f[1], f[2]))
                for cnt in (dm, vm):
                    idx = 0
                    for _ in range(cnt):
                        d, o = uleb(b, o); _, o = uleb(b, o); _, o = uleb(b, o); idx += d
                        m = self.methods[idx]; ms.add((m[1], m[2]))
            self.classes[name] = (supn, ifs, ms, fs)


def dexes(path):
    zs = []
    if os.path.isdir(path):
        for r, _, fs in os.walk(path):
            zs += [os.path.join(r, f) for f in fs if f.endswith('.apk')]
    else:
        zs = [path]
    out = []
    for z in zs:
        with zipfile.ZipFile(z) as zf:
            for n in zf.namelist():
                if n.startswith('classes') and n.endswith('.dex'):
                    out.append(Dex(zf.read(n)))
    return out


def main(argv):
    allow, pos = [], []
    it = iter(argv)
    for a in it:
        if a == '--allow':
            allow.append(next(it, ''))
        else:
            pos.append(a)
    if len(pos) != 2 or not all(allow):
        print(__doc__)
        return 2
    app = dexes(pos[0]); test = dexes(pos[1])
    if not app or not test:
        print(f"no dex found in {pos[0] if not app else pos[1]}")
        return 2
    A, T = {}, {}
    for d in app: A.update(d.classes)
    for d in test: T.update(d.classes)
    print(f"app classes {len(A)}, test classes {len(T)}")
    allc = dict(A); allc.update(T)
    fw = lambda t: t.startswith(FRAMEWORK)
    ok = lambda t: t.startswith(tuple(allow)) if allow else False
    base = lambda t: t.lstrip('[')
    missing_cls = collections.Counter()
    missing_m, missing_f = set(), set()

    def find(cls, key, kind, seen=None):
        """True when cls (or a super type) defines key, or the chain leaves the known classes (platform)"""
        seen = seen or set()
        if cls in seen: return False
        seen.add(cls)
        if cls not in allc: return True if fw(cls) else None
        sup, ifs, ms, fs = allc[cls]
        if key in (ms if kind == 'm' else fs): return True
        for p in ([sup] if sup else []) + ifs:
            r = find(p, key, kind, seen)
            if r: return True
        return False

    for d in test:
        for t in d.types:
            bt = base(t)
            if bt.startswith('L') and bt not in allc and not fw(bt) and not ok(bt):
                missing_cls[bt] += 1
        for (c, n, p) in d.methods:
            bc = base(c)
            if bc in T or fw(bc) or not bc.startswith('L'): continue
            if bc not in A: continue                      # a missing class, listed above
            if not find(bc, (n, p), 'm'): missing_m.add(f"{bc}->{n}{p}")
        for (c, n, t) in d.fields:
            bc = base(c)
            if bc in T or fw(bc) or bc not in A: continue
            if not find(bc, (n, t), 'f'): missing_f.add(f"{bc}->{n}:{t}")
    print(f"\nMISSING CLASSES ({len(missing_cls)}):")
    for c in sorted(missing_cls): print("  " + c)
    print(f"\nMISSING METHODS ({len(missing_m)}):")
    for m in sorted(missing_m): print("  " + m)
    print(f"\nMISSING FIELDS ({len(missing_f)}):")
    for f in sorted(missing_f): print("  " + f)
    n = len(missing_cls) + len(missing_m) + len(missing_f)
    if n:
        print(f"\nFAIL: {n} reference(s) of the test APK are not in the app it tests - keep the classes in "
              "app/proguard-ci.pro (-keep class <name> { *; })")
        return 1
    print("\nPASS: every class, method and field the test APK uses is in the test APK, the app or the platform")
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
