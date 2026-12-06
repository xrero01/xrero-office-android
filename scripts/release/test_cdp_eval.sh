#!/bin/bash
# test_cdp_eval.sh - self-test of the emulator smoke's editor-ready check (cdp_eval.py + editor_ready.js) against
# headless Chrome, so the check is proven able to PASS and to FAIL before it ever meets the real editor:
#   ready.html  an iframe whose __xrApi appears after 2 s with 0 pages, then reports 1 page after 6 s -> must MATCH
#   never.html  an iframe whose __xrApi stays at 0 pages                                            -> must TIME OUT
#   none.html   no editor at all                                                                    -> must TIME OUT
# Run by .github/workflows/release.yml (job "controls"). Needs python3, curl and Chrome (GitHub's ubuntu images have
# google-chrome; elsewhere set CHROME=<path>).
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
CHROME="${CHROME:-$(command -v google-chrome || command -v google-chrome-stable || command -v chromium || command -v chromium-browser)}"
W="$(mktemp -d)"
PIDS=()
cleanup() { kill "${PIDS[@]}" 2>/dev/null || true; sleep 1; rm -rf "$W" 2>/dev/null || true; }
trap cleanup EXIT

cat > "$W/ready.html" <<'EOF'
<!DOCTYPE html><html><body><iframe src="ready-frame.html"></iframe></body></html>
EOF
cat > "$W/ready-frame.html" <<'EOF'
<!DOCTYPE html><html><body><script>
var pages = 0;
setTimeout(function () { window.__xrApi = { getCountPages: function () { return pages; } }; }, 2000);
setTimeout(function () { pages = 1; }, 6000);
</script></body></html>
EOF
cat > "$W/never.html" <<'EOF'
<!DOCTYPE html><html><body><iframe src="never-frame.html"></iframe></body></html>
EOF
cat > "$W/never-frame.html" <<'EOF'
<!DOCTYPE html><html><body><script>
window.__xrApi = { getCountPages: function () { return 0; } };
</script></body></html>
EOF
cat > "$W/none.html" <<'EOF'
<!DOCTYPE html><html><body>no editor here</body></html>
EOF

# uncommon ports: a port another program already serves would hand Chrome the wrong page
HTTP=18765
python3 -m http.server "$HTTP" --bind 127.0.0.1 --directory "$W" > "$W/http.log" 2>&1 &
PIDS+=($!)
for _ in $(seq 1 20); do
  curl -fs "http://127.0.0.1:$HTTP/ready.html" 2>/dev/null | grep -q ready-frame && break
  sleep 0.5
done
curl -fs "http://127.0.0.1:$HTTP/ready.html" | grep -q ready-frame || { echo "::error::port $HTTP does not serve the test pages"; exit 1; }

start_chrome() {  # <debugging port> <page>
  "$CHROME" --headless=new --no-sandbox --disable-gpu --no-first-run --user-data-dir="$W/profile-$1" \
    --remote-debugging-port="$1" "http://127.0.0.1:$HTTP/$2" > "$W/chrome-$1.log" 2>&1 &
  PIDS+=($!)
}
start_chrome 19331 ready.html
start_chrome 19332 never.html
start_chrome 19333 none.html

echo "--- ready.html: must MATCH"
python3 "$HERE/cdp_eval.py" --port 19331 --expr-file "$HERE/editor_ready.js" --until '^ready pages=[1-9]' \
  --timeout 40 --interval 0.5

# a negative case counts only if the page itself answered (not just "DevTools not reachable")
for case in "19332|never.html|opening (0 pages)" "19333|none.html|no editor api yet"; do
  IFS='|' read -r port page want <<< "$case"
  echo "--- $page: must TIME OUT with the last value '$want'"
  if python3 "$HERE/cdp_eval.py" --port "$port" --expr-file "$HERE/editor_ready.js" --until '^ready pages=[1-9]' \
      --timeout 8 --interval 0.5 | tee "$W/out-$port.txt"; then
    echo "::error::cdp_eval.py reported ready for $page (a page that never opens a document)"; exit 1
  fi
  tail -1 "$W/out-$port.txt" | grep -qF "last value: $want" || { echo "::error::$page: the page never answered"; exit 1; }
done
echo "CDP SELF-TEST: PASS (ready page matched; never-ready and no-editor pages timed out)"
