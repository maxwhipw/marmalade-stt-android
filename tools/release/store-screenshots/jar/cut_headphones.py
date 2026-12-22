#!/usr/bin/env python3
"""Cut the headphones jar (headphones, notepad, pencil) out of the approved feature graphic.

  python3 jar/cut_headphones.py <featureGraphic.png> jar/headphones.png

The jar's props were modelled in 3D once and that source is gone, so this cut-out IS
the asset: one size (the feature graphic's), transparent background, floor shadow as
black with alpha. The background is known exactly (frame.py's FEATURE_* gradients), so:
a pixel that is only a darker background is shadow, everything else is the jar.
"""
import os
import sys
from collections import deque

import numpy as np
from PIL import Image

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from frame import FEATURE_JAR, feature_background  # noqa: E402

IN_HEADBAND = (38, 200)   # y, x of a point in the gap between headband and lid
FADE = 14   # px over which the shadow fades out at the box's edges (the old render cut it off there)


def background(subject: np.ndarray) -> np.ndarray:
    """What the box's border and the gap under the headband reach without crossing the subject."""
    h, w = subject.shape
    seen = np.zeros_like(subject)
    todo = deque([IN_HEADBAND] + [(y, x) for y in range(h) for x in range(w)
                                  if y in (0, h - 1) or x in (0, w - 1)])
    while todo:
        y, x = todo.popleft()
        if 0 <= y < h and 0 <= x < w and not subject[y, x] and not seen[y, x]:
            seen[y, x] = True
            todo.extend(((y - 1, x), (y + 1, x), (y, x - 1), (y, x + 1)))
    return seen


def cut(feature: Image.Image) -> Image.Image:
    l, t, r, b = FEATURE_JAR
    got = np.asarray(feature.convert("RGB")).astype(float)[t:b, l:r]
    back = feature_background()[t:b, l:r]
    ratio = got / back
    shade = ratio.mean(2)
    # Shadow keeps the background's hue (one ratio for all channels) and never brightens it.
    subject = (np.ptp(ratio, axis=2) > 0.035) | (shade > 1.012) | (shade < 0.45)
    free = background(subject)
    out = np.zeros((*free.shape, 4))
    out[..., :3] = got
    out[..., 3] = 255
    alpha = np.clip(1 - shade, 0, 1)
    h, w = free.shape
    x, y = np.arange(w), np.arange(h)
    edge = np.minimum(np.minimum(x, w - 1 - x)[None, :], np.minimum(y, h - 1 - y)[:, None])
    alpha *= np.clip(edge / FADE, 0, 1)
    alpha[alpha < 0.008] = 0
    out[free, :3] = 0
    out[free, 3] = (alpha[free] * 255).round()
    return Image.fromarray(out.round().astype(np.uint8), "RGBA")


if __name__ == "__main__":
    cut(Image.open(sys.argv[1])).save(sys.argv[2], optimize=True)
