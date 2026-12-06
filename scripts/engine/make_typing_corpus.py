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


# ---- keyboard rounds in the SHIPPED editor (EngineSpikeTest#l). The keyboard corpus (app/src/androidTest/assets/ime/
# corpus.json, KeyboardPlayer's models) runs in a test page (EditorHarness); these are the sequences that FAIL there
# without the Android input layer, as the calls the Samsung model made in the run with the layer on (run 47588521021,
# API 36), replayed here into the real editor (EditorActivity + the app's own bridge and focus guard). One step is
# computed on the device: "recompose" - after a backspace, the keyboard reads the field and puts the composition back
# on the word the cursor now touches (KeyboardPlayer.recompose = LatinIME restartSuggestionsOnWordTouchedByCursor),
# from what THIS editor's field reports, not from a position copied from the harness.

def batch(*calls):
    return [["beginBatchEdit"], *[list(c) for c in calls], ["endBatchEdit"]]


def compose_word(word):
    """Samsung with prediction: one batch edit per key, setComposingText(<word so far>, 1)"""
    return sum((batch(("setComposingText", word[:i], 1)) for i in range(1, len(word) + 1)), [])


def commit_keys(text):
    """Samsung without prediction: every key is commitText(<key>, 1)"""
    return sum((batch(("commitText", ch, 1)) for ch in text), [])


def separator(ch):
    """Samsung with prediction ends a word with finishComposingText + the separator, in one batch edit"""
    return batch(("finishComposingText",), ("commitText", ch, 1))


# a backspace on committed text: Samsung reads two characters before the cursor, then deletes one
BACKSPACE = [("getTextBeforeCursor", 2, 0), ("deleteSurroundingText", 1, 0)]


def keyboard_rounds():
    rounds = [
        ("samsung-backspace-after-space", "en-backspace-after-space / samsung", "en", "goods",
         compose_word("good") + separator(" ") + batch(*BACKSPACE, ("recompose",))
         + batch(("setComposingText", "goods", 1))),
        ("samsung-nopredict-backspace-after-space", "en-backspace-after-space / samsung-nopredict", "en", "goods",
         commit_keys("good ") + batch(*BACKSPACE) + commit_keys("s")),
        ("samsung-backspace-run", "en-backspace-run / samsung", "en", "x",
         compose_word("ab") + separator(" ") + compose_word("cd") + separator(" ")
         + batch(*BACKSPACE, ("recompose",)) + batch(("setComposingText", "c", 1)) + batch(("commitText", "", 1))
         + batch(*BACKSPACE, ("recompose",)) + batch(("setComposingText", "a", 1)) + batch(("commitText", "", 1))
         + batch(("setComposingText", "x", 1))),
        ("samsung-nopredict-backspace-run", "en-backspace-run / samsung-nopredict", "en", "x",
         commit_keys("ab cd ") + sum((batch(*BACKSPACE) for _ in range(6)), []) + commit_keys("x")),
        # Enter, then a backspace joins the paragraphs again; "!" ends a composition the recompose may have opened
        ("samsung-paragraph-join", "en-paragraph-join / samsung", "en", "one!",
         compose_word("one") + separator("\n") + batch(*BACKSPACE, ("recompose",))
         + batch(("finishComposingText",), ("commitText", "!", 1))),
        ("samsung-double-space-period", "en-double-space-period / samsung", "en", "Hi. ok",
         compose_word("Hi") + separator(" ")
         + batch(("getTextBeforeCursor", 3, 0), ("deleteSurroundingText", 1, 0), ("commitText", ". ", 1))
         + compose_word("ok")),
        ("samsung-ar-backspace-after-space", "ar-backspace-after-space / samsung", "ar", "قلم",
         compose_word("قلم") + separator(" ") + batch(*BACKSPACE, ("recompose",))
         + batch(("setComposingText", "قل", 1)) + batch(("setComposingText", "قلم", 1))),
        ("samsung-nopredict-ar-backspace-after-space", "ar-backspace-after-space / samsung-nopredict", "ar", "قلم",
         commit_keys("قلم ") + batch(*BACKSPACE) + batch(*BACKSPACE) + commit_keys("م")),
        ("raw-delete-run", "raw-delete-run", "en", "aZ",
         batch(("commitText", "abc", 1)) + batch(("deleteSurroundingText", 1, 0)) + batch(("deleteSurroundingText", 1, 0))
         + batch(("commitText", "Z", 1))),
        ("raw-empty-delete", "raw-empty-delete", "en", "a!",
         batch(("commitText", "ab ", 1)) + batch(("deleteSurroundingText", 1, 0)) + batch(("deleteSurroundingText", 1, 0))
         + batch(("commitText", "!", 1))),
    ]
    return [{"id": i, "corpus": c, "blank": b, "expect": [e], "steps": s + [["finishComposingText"]]}
            for i, c, b, e, s in rounds]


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
        # EngineSpikeTest#l: the keyboard corpus's failing-at-baseline sequences, in the shipped editor
        "keyboardRounds": keyboard_rounds(),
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
