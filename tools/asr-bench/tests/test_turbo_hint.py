"""#173: turbo's language hint in #172's cells: the job plan and the flip count (needs the venv)."""

import io
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from types import SimpleNamespace

from asrbench import turbo_hint as T


class TurboHintTest(unittest.TestCase):
    def test_jobs(self):
        buf = io.StringIO()
        with redirect_stdout(buf):
            T.jobs(SimpleNamespace(work=Path("/w"), speech=200))
        lines = buf.getvalue().splitlines()
        # The rebuild check first, then Indonesian hinted (background speech first), Urdu on Auto, English.
        self.assertIn("--hint auto --limit 20 --cells '^id-svq-speech$'", lines[0])
        self.assertTrue(lines[1].endswith("--cells '^id-svq-speech$'") and "--hint" not in lines[1])
        id_lines = [x for x in lines[1:] if "'^id-" in x]
        self.assertEqual(len(id_lines), len(T.ID_CELLS))
        ur = [x for x in lines if "'^ur-" in x]
        self.assertEqual(len(ur), len(T.UR_CELLS))
        self.assertTrue(all("--hint auto" in x and "softagc,df3-al6" in x for x in ur))
        en = [x for x in lines if "'^en-clean$'" in x]
        self.assertEqual([x.split("--hint ")[1].split()[0] for x in en], list(T.EN_HINTS))
        self.assertTrue(all("--cands softagc " in x for x in en))
        # One job per (cell, hint): run_166.sh must never give two jobs the same results file.
        keys = [(x.split("--cells ")[1], "--hint" in x and x.split("--hint ")[1].split()[0]) for x in lines[1:]]
        self.assertEqual(len(keys), len(set(keys)))

    def test_jobs_for_the_extended_cell(self):
        buf = io.StringIO()
        with redirect_stdout(buf):
            T.jobs(SimpleNamespace(work=Path("/w"), speech=400))
        lines = buf.getvalue().splitlines()
        self.assertEqual([x.split("--cands ")[1].split()[0] for x in lines], ["softagc", "df3-al6"])
        self.assertTrue(all(x.endswith("--cells '^id-svq-speech$'") and "--hint" not in x for x in lines))

    def test_flips(self):
        rows = [{"hyp": "a", "langs": ["id"]}, {"hyp": "b", "langs": ["id", "is"]}, {"hyp": "c", "langs": ["ms"]}]
        self.assertEqual(T.flips(rows, "id"), "2 (is 1, ms 1)")
        # #172's rows have no langs: Icelandic letters stand in.
        self.assertEqual(T.flips([{"hyp": "það er"}, {"hyp": "apa kabar"}], "id"), "1 ðþæ")


if __name__ == "__main__":
    unittest.main()
