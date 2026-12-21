"""#153: the command list must match Commands.kt; phrase finding and positions."""

import re
import unittest
from pathlib import Path

from asrbench.commands import _NEAR, EDITING, PHRASES, PUNCTUATION, phrases_in, where

COMMANDS_KT = (Path(__file__).resolve().parents[3]
               / "textproc/src/main/kotlin/app/marmalade/stt/textproc/Commands.kt")
TOKENS = {"NewLine": "NL", "NewParagraph": "NP", "Scratch": "SCR"}


def kotlin_table(src: str) -> dict[str, str]:
    table = {}
    for phrases, token in re.findall(r"listOf\(([^)]*)\)\.forEach \{ put\(it, Token\.(\w+)\) \}", src):
        table.update({p: TOKENS[token] for p in re.findall(r'"([^"]+)"', phrases)})
    for phrase, token in re.findall(r'put\("([^"]+)", Token\.(\w+)\)', src):
        table[phrase] = TOKENS[token]
    for phrase, mark in re.findall(r'put\("([^"]+)", Token\.Punct\("(.)"\)\)', src):
        table[phrase] = "P" + mark
    return table


@unittest.skipUnless(COMMANDS_KT.exists(), "needs the repo checkout around tools/asr-bench")
class MatchesCommandsKt(unittest.TestCase):
    def test_same_table(self):
        self.assertEqual(kotlin_table(COMMANDS_KT.read_text()), PHRASES)

    def test_families(self):
        src = COMMANDS_KT.read_text()
        editing, punctuation = src.split("if (punctuation)")
        self.assertTrue(all(f'"{p}"' in editing for p in EDITING))
        self.assertTrue(all(f'"{p}"' in punctuation for p in PUNCTUATION))


class PhrasesIn(unittest.TestCase):
    def test_finds_whole_phrases_in_any_case(self):
        self.assertEqual(phrases_in("Dear Sam, New  Line. Thanks"), ["new line"])
        self.assertEqual(phrases_in("the trial period was a new line of products"), ["period", "new line"])
        self.assertEqual(phrases_in("question mark, full stop"), ["question mark", "full stop"])

    def test_word_edges(self):
        self.assertEqual(phrases_in("scratch that's fine"), [])  # README: an apostrophe after is speech
        self.assertEqual(phrases_in("the new line's colour"), [])
        self.assertEqual(phrases_in("periods and commas, semicolons"), [])
        self.assertEqual(phrases_in("unscratch that"), [])
        self.assertEqual(phrases_in("new-line, full-stop"), [])
        # A hyphen is no word character: the app turns "semi-colon" into "semi-:" (#153).
        self.assertEqual(phrases_in("semi-colon"), ["colon"])

    def test_longest_first(self):
        self.assertEqual(phrases_in("exclamation point"), ["exclamation point"])


class Where(unittest.TestCase):
    def test_positions(self):
        self.assertEqual(where(["NL"], 0), "whole")
        self.assertEqual(where(["P.", "NL"], 1), "whole")
        self.assertEqual(where(["T", "NL"], 1), "edge")
        self.assertEqual(where(["SCR", "T"], 0), "edge")
        self.assertEqual(where(["T", "P.", "T"], 1), "mid")


class NearMisses(unittest.TestCase):
    def test_commands_are_not_near_misses(self):
        for p in PHRASES:
            self.assertFalse(any(rx.search(p) for rx in _NEAR.values()), p)

    def test_examples(self):
        hits = {k for k, rx in _NEAR.items() if rx.search("we scratched that plan; new lines of code; semi-colon")}
        self.assertEqual(hits, {"scratched/scratching that", "new lines / next lines", "semi-colon / semi colon"})


if __name__ == "__main__":
    unittest.main()
