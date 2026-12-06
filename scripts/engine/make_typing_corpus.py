#!/usr/bin/env python3
"""make_typing_corpus.py [--verify] - writes app/src/androidTest/assets/engine/typing-gboard.json, the keyboard calls
the M1 engine spike replays into the editor (EngineSpikeTest typing-safety, plan section 7.3 "composition replay").

Each sequence is the exact list of InputConnection calls a keyboard makes, recorded as data, replayed verbatim by the
test keyboard (androidTest ScriptIme) through the real Android input path (InputMethodManager -> the WebView's
InputConnection -> the editor's hidden text field). Model "gboard-latinime": AOSP LatinIME InputLogic, Gboard's
open-source ancestor - per key one batch edit with setComposingText(<word so far>, 1); a separator commits the word with
commitText(word, 1) and then the separator with commitText(" " | "." | "\n", 1) in ONE batch edit (Enter is
commitText("\n") in a multi-line field); the last word of a part stays composing until finishComposingText (what the
system sends when the field loses the keyboard). Same model for Arabic (Gboard composes Arabic words letter by letter).
It is a model, not a recording: the real-device recording (plan M1, owner phone) replaces it when it exists.

--verify: fail when the committed file differs from what this script writes (CI)."""
import json, os, sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
OUT = os.path.join(ROOT, "app", "src", "androidTest", "assets", "engine", "typing-gboard.json")

ASCII = "The quick brown fox jumps over the lazy dog."
ARABIC = "مرحبا بالعالم"
SEPARATORS = " .,\n"


def key(steps, *call):
    steps += [["beginBatchEdit"], list(call), ["endBatchEdit"]]


def type_text(text, finish=True):
    """the calls for typing `text` key by key; `finish`: end with finishComposingText when a word is still open"""
    steps, word = [], ""
    for ch in text:
        if ch in SEPARATORS:
            if word:
                steps += [["beginBatchEdit"], ["commitText", word, 1], ["commitText", ch, 1], ["endBatchEdit"]]
                word = ""
            else:
                key(steps, "commitText", ch, 1)
        else:
            word += ch
            key(steps, "setComposingText", word, 1)
    if word and finish:
        steps.append(["finishComposingText"])
    return steps


def part(text, enters_after=0, finish=True):
    return {"text": text, "enters": enters_after, "steps": type_text(text + "\n" * enters_after, finish)}


def corpus():
    return {
        "model": "gboard-latinime",
        "about": __doc__.split("\n\n")[1].replace("\n", " "),
        "keyDelayMs": 60,
        # typing-safety (CLAUDE.md / plan M1): sentence 1, Enter, sentence 2, 5x Enter, [Bold on through the bridge],
        # one word, [Select All through the bridge]
        "sequences": {
            "en": {"blank": "en", "expect": [ASCII, ARABIC, "", "", "", "", "Bold"], "boldWord": "Bold",
                   "parts": [part(ASCII, 1), part(ARABIC, 5), part("Bold")]},
            "ar": {"blank": "ar", "expect": [ARABIC, ASCII, "", "", "", "", "عريض"], "boldWord": "عريض",
                   "parts": [part(ARABIC, 1), part(ASCII, 5), part("عريض")]},
            # renderer-loss test: a saved word, then an unsaved one
            "saved": {"parts": [part("Saved text")]},
            "unsaved": {"parts": [part(" plus unsaved")]},
        },
    }


def main():
    text = json.dumps(corpus(), ensure_ascii=False, indent=1) + "\n"
    if "--verify" in sys.argv:
        have = open(OUT, encoding="utf-8").read() if os.path.exists(OUT) else ""
        if have != text:
            print("typing-gboard.json differs from make_typing_corpus.py's output: run it and commit"); sys.exit(1)
        print("typing-gboard.json matches its generator: PASS"); return
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    open(OUT, "w", encoding="utf-8", newline="\n").write(text)
    print("wrote", OUT)


if __name__ == "__main__":
    main()
