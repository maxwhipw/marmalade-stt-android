"""asrbench.loops (#104): the loop counter, the cutLoops port and the light Hebrew normalisation;
backends.exact_int8, ONNX Runtime's exact int8 kernels on x86 without VNNI."""

import platform
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from asrbench.backends import exact_int8
from asrbench.loops import cut_loops, find_loop, light, shown


class LoopsTest(unittest.TestCase):
    def test_find_loop(self):
        # #98's Hebrew runaway: a one-word loop to the token cap, the last copy cut short.
        self.assertEqual(find_loop("גיליורון דאנלאפ שעדן ידוע שעדה " + "עדה " * 30 + "ע"), (True, True))
        # A two-word loop with punctuation, compared without it.
        self.assertEqual(find_loop("כאשר נעשה שימוש " + "בכל המשאצבים, " * 6), (True, True))
        # Recovered: words after the loop.
        self.assertEqual(find_loop("no " + "the " * 6 + "scrolling bar works"), (True, False))
        # One letter run inside a word (Phantoms' LETTER_RUN), at the end.
        self.assertEqual(find_loop("בש" + "ק" * 40), (True, True))
        # Three repeats are speech, not a loop.
        self.assertEqual(find_loop("no no no I said"), (False, False))
        self.assertEqual(find_loop("סולטן מרוקו בנה את העיר מחדש"), (False, False))

    def test_cut_loops_port(self):
        # Phantoms.cutLoops: a loop to the end goes from its first word; an in-word letter run goes.
        self.assertEqual(cut_loops("A B " + "E " * 8 + "E"), "A B")
        self.assertEqual(cut_loops("港神" + "อ" * 20 + "出道"), "港神出道")
        self.assertEqual(cut_loops("It's an " + ".".join(["xlsx"] * 8)), "It's an xlsx")
        self.assertEqual(cut_loops("Nooooooooooooo"), "No")

    def test_shown_cuts_each_final(self):
        row = {"hyp": "x", "finals": ["שלום עולם", "טוב " + "עדה " * 10 + "ע"]}
        self.assertEqual(shown(row), "שלום עולם טוב")

    def test_light_hebrew(self):
        # Points dropped, gershayim and an in-word ASCII quote dropped, maqaf and punctuation to spaces.
        self.assertEqual(light("שָׁלוֹם, צה\"ל ו-ג'ירפה־זו.", "he"), "שלום צהל ו גירפה זו")
        self.assertEqual(light("ד״ר מלאר", "he"), "דר מלאר")


class ExactInt8Test(unittest.TestCase):
    def setUp(self):
        # exact_int8 writes its config file into the temp directory: a private one here.
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.dir = Path(tmp.name)
        patcher = mock.patch.object(tempfile, "gettempdir", return_value=tmp.name)
        patcher.start()
        self.addCleanup(patcher.stop)

    def cpuinfo(self, flags: str) -> Path:
        f = self.dir / "cpuinfo"
        f.write_text(f"processor\t: 0\nflags\t\t: fpu sse4_1 {flags}\n")
        return f

    @mock.patch.object(platform, "machine", return_value="x86_64")
    def test_avx2_without_vnni_gets_the_option(self, _):
        provider = exact_int8("cpu", self.cpuinfo("avx2"))
        name, _, cfg = provider.partition(":")
        self.assertEqual(name, "cpu")
        self.assertEqual(Path(cfg).read_text(), "SessionConfig.session.x64quantprecision=1\n")

    @mock.patch.object(platform, "machine", return_value="x86_64")
    def test_keeps_the_providers_own_lines(self, _):
        own = self.dir / "noarena.cfg"
        own.write_text("EnableCpuMemArena=0\n")
        cfg = exact_int8(f"cpu:{own}", self.cpuinfo("avx2")).partition(":")[2]
        self.assertEqual(Path(cfg).read_text(), "EnableCpuMemArena=0\nSessionConfig.session.x64quantprecision=1\n")

    @mock.patch.object(platform, "machine", return_value="x86_64")
    def test_vnni_is_exact_already(self, _):
        self.assertEqual(exact_int8("cpu", self.cpuinfo("avx2 avx512f avx512_vnni")), "cpu")
        self.assertEqual(exact_int8("cpu", self.cpuinfo("avx2 avx_vnni")), "cpu")

    @mock.patch.object(platform, "machine", return_value="aarch64")
    def test_arm_is_exact_already(self, _):
        self.assertEqual(exact_int8("cpu", self.cpuinfo("")), "cpu")


if __name__ == "__main__":
    unittest.main()
