#!/usr/bin/env python3
"""Run transcribe.cpp's scripts/convert-cohere_v2.py against released Transformers.

The converter (transcribe.cpp fcdf11c) was written against Cohere's pre-release
Transformers, whose processing_cohere_asr_v2 module had five names the released
module (transformers main, e.g. 581cb557) no longer has: the released processor
reads the word timestamp head's vocabulary from alignment_tokenizer/ instead of
deriving it. This wrapper puts those names back on the released module and runs
the converter unchanged.

_normalize_ctc_piece is NFKC + casefold, dropping control/punctuation/symbol
characters except "." and the word-start marker; byte pieces stay as they are.
With it the derived CTC vocabulary reproduces every one of the 14,716 pieces of
the released alignment_tokenizer/ at the same ids (14,964 labels + blank = the
config's 14,965 classes), which the converter itself checks
(check_alignment_tokenizer). It only feeds the word-timestamp tables; the
transcript path does not use it.

usage: python -I convert_wrapper.py CONVERTER.py SNAPSHOT_DIR OUT.gguf --repo-id REPO
"""
import re
import runpy
import sys
import unicodedata

from transformers.models.cohere_asr_v2 import processing_cohere_asr_v2 as P

_BYTE = re.compile(r"^<0x[0-9A-F]{2}>$")


def _normalize_ctc_piece(piece: str) -> str:
    if _BYTE.match(piece):
        return piece
    s = unicodedata.normalize("NFKC", piece).casefold()
    s = "".join(c for c in s if c in ("▁", ".") or unicodedata.category(c)[0] not in "CPS")
    return "" if s in ("", "▁") else s


for name, value in (
    ("SPM_WORD_START", "▁"),
    ("TRANSCRIPT_MODES", ("verbatim", "clean")),
    ("CTC_UNKNOWN_PIECE", "<unk>"),
    ("_normalize_ctc_piece", _normalize_ctc_piece),
):
    if not hasattr(P, name):
        setattr(P, name, value)

converter = sys.argv[1]
sys.argv = [converter] + sys.argv[2:]
runpy.run_path(converter, run_name="__main__")
