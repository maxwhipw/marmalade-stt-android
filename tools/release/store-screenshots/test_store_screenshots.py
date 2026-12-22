"""Tests for the store-screenshot tool. Run: python3 -m unittest discover -s tools/release/store-screenshots
(the last class needs a headless Chromium and is skipped without one)."""
import copy
import dataclasses
import json
import os
import tempfile
import unittest

import numpy as np
from PIL import Image

import device
import frame

SHIPPED = os.path.join(frame.REPO, "fastlane", "metadata", "android", "en-US", "images")

with open(frame.SPEC, encoding="utf-8") as f:
    SPEC = json.load(f)


class SpecTest(unittest.TestCase):
    def broken(self, mutate):
        data = copy.deepcopy(SPEC)
        mutate(data)
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "shots.json")
            with open(path, "w", encoding="utf-8") as f:
                json.dump(data, f)
            with self.assertRaises(frame.SpecError) as ctx:
                frame.load_spec(path)
        return str(ctx.exception)

    def test_files_are_the_shipped_names(self):
        shipped = sorted(f[:-4] for f in os.listdir(os.path.join(SHIPPED, "phoneScreenshots")) if f.endswith(".png"))
        self.assertEqual([s.file for s in frame.load_spec().shots], shipped)

    def test_rejects_mistakes(self):
        cases = {
            "unknown keys": lambda d: d["shots"][0].update(colour="red"),
            "missing": lambda d: d["shots"][0].pop("headline"),
            "duplicate": lambda d: d["shots"][1].update(id="01", file="01-keyboard"),
            "start with its id": lambda d: d["shots"][1].update(file="03-keyboards"),
            "theme": lambda d: d["shots"][0].update(theme="sepia"),
            "card must be": lambda d: d["shots"][0].update(card="middle"),
            "no jar render": lambda d: d["shots"][0]["jar"].update(face="nope"),
            "no shots": lambda d: d.update(shots=[]),
        }
        for needle, mutate in cases.items():
            with self.subTest(needle):
                self.assertIn(needle, self.broken(mutate))

    def test_pick(self):
        spec = frame.load_spec()
        self.assertEqual([s.id for s in spec.pick(["04-end-of-speech", "03"])], ["03", "04"])
        with self.assertRaises(frame.SpecError):
            spec.pick(["09"])


class DeviceTest(unittest.TestCase):
    def test_parse_dump(self):
        nodes = device.parse_dump(
            'noise<?xml version="1.0"?><hierarchy><node text="" content-desc="Start" resource-id="a:id/x" '
            'class="c" clickable="true" checked="false" bounds="[10,20][30,60]"/></hierarchy>trailing')
        self.assertEqual((nodes[0].label, nodes[0].center), ("Start", (20, 40)))
        self.assertEqual(device.parse_dump("ERROR: could not get idle state."), [])


def has_chrome():
    try:
        return bool(frame.find_chrome())
    except SystemExit:
        return False


@unittest.skipUnless(has_chrome(), "no headless Chromium")
class LooksLikeTheShippedSetTest(unittest.TestCase):
    """Frames the screen cut out of a shipped shot again: everything round it must come out the same."""

    def diff(self, made, shipped):
        a, b = (np.asarray(Image.open(p).convert("RGB")).astype(int) for p in (made, shipped))
        return np.abs(a - b).max(2)

    def test_shots(self):
        spec = frame.load_spec()
        # 01's jar stood lower in the shipped image, before the voice keyboard's panel changed. Drop this
        # once a new 01 has shipped.
        first = dataclasses.replace(spec.shots[0], jar=dataclasses.replace(spec.shots[0].jar, base=1110))
        spec = dataclasses.replace(spec, shots=(first, *spec.shots[1:]))
        for shot in (first, spec.shots[3]):               # a left and a right card
            with self.subTest(shot.file), tempfile.TemporaryDirectory() as tmp:
                shipped = os.path.join(SHIPPED, "phoneScreenshots", shot.file + ".png")
                card = frame.card_box(spec, shot)
                l, t, w, h = (round(v) for v in (card.left, card.top, card.width, card.height))
                raw = Image.new("RGB", (1080, 2400))
                screen = Image.open(shipped).convert("RGB").crop((l, t, l + w, t + h))
                raw.paste(screen.resize((1080, 2400 - spec.crop_top - spec.crop_bottom)), (0, spec.crop_top))
                raw.save(os.path.join(tmp, shot.capture + ".png"))
                frame.frame(spec, tmp, tmp, [shot.id])
                d = self.diff(os.path.join(tmp, shot.file + ".png"), shipped)
                d[t - frame.RING:t + h + frame.RING + 2, l - frame.RING:l + w + frame.RING] = 0
                self.assertLess(d.mean(), 0.2)
                self.assertLess((d > 24).sum(), 50)

    def test_feature_graphic(self):
        with tempfile.TemporaryDirectory() as tmp:
            d = self.diff(frame.frame_feature(tmp), os.path.join(SHIPPED, "featureGraphic.png"))
        self.assertLess(d.mean(), 0.2)


if __name__ == "__main__":
    unittest.main()
