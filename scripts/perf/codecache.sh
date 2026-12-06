#!/system/bin/sh
# codecache.sh <package> - run ON THE DEVICE as root (scripts/perf/run-ab.sh pushes it): what Chromium's code cache
# (V8 bytecode of scripts, compiled WebAssembly) holds for the app after its cold opens. Finding F-014, lever 2: the
# editors' scripts (29 MB sdk-all.js) and x2t.wasm come through WebViewClient.shouldInterceptRequest, not the network;
# whether Chromium keeps a code cache for them at all is read here, per build, instead of assumed.
P="$1"
D="/data/data/$P"
echo "code cache folders under $D:"
find "$D" -type d -name 'Code Cache' 2>/dev/null
for k in js wasm; do
  N=$(find "$D" -path "*Code Cache/$k/*" -type f 2>/dev/null | wc -l)
  KB=$(find "$D" -path "*Code Cache/$k/*" -type f -exec du -k {} + 2>/dev/null | awk '{s+=$1} END {print s+0}')
  echo "code cache $k: $N files, $KB KB"
done
for f in sdk-all.js sdk-all-min.js app.js x2t.wasm x2t.js; do
  H=$(find "$D" -path '*Code Cache*' -type f -exec grep -l -a "$f" {} + 2>/dev/null | wc -l)
  echo "entries naming $f: $H"
done
echo "biggest entries:"
find "$D" -path '*Code Cache*' -type f -exec ls -l {} + 2>/dev/null | sort -k5 -n -r | head -12
