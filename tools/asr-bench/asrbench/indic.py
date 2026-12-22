"""The app's Indic script fold, ported from textproc's IndicScripts.kt (#184): report_184 describes the rule."""

import unicodedata

FIRST, END, BLOCK = 0x0900, 0x0D80, 0x80
MALAYALAM, NUKTA = 0x0D00, 0x3C
JOINERS = {"\u200c", "\u200d"}
DANDAS = {0x64, 0x65}
# IndicScripts.FOLDING: the offsets that are the same sign in every block that has them.
FOLDING = {*range(0x01, 0x04), *range(0x05, 0x3A), NUKTA, *range(0x3D, 0x4E), 0x50, *range(0x60, 0x64), *range(0x66, 0x70)}
# IndicScripts.BLOCKS: the block each Indic language is written in.
BLOCKS = {"hi": 0x0900, "mr": 0x0900, "ne": 0x0900, "sa": 0x0900, "bn": 0x0980, "as": 0x0980, "pa": 0x0A00,
          "gu": 0x0A80, "or": 0x0B00, "ta": 0x0B80, "te": 0x0C00, "kn": 0x0C80, "ml": 0x0D00}
ASSAMESE = {0x30: 0x09F0, 0x35: 0x09F1}


def _assigned(cp: int) -> bool:
    try:
        unicodedata.name(chr(cp))
        return True
    except ValueError:
        return False


def _block(cp: int) -> int | None:
    return cp - (cp - FIRST) % BLOCK if FIRST <= cp < END else None


def _counterpart(ch: str, block: int, target: int, lang: str) -> int | None:
    if ch in JOINERS:
        return ord(ch)
    offset = ord(ch) - block
    if offset in DANDAS:
        return ord(ch)
    if offset not in FOLDING or (offset == NUKTA and MALAYALAM in (block, target)):
        return None
    if lang == "as" and offset in ASSAMESE:
        return ASSAMESE[offset]
    return target + offset if _assigned(target + offset) else None


def fold(text: str, lang: str) -> str:
    """IndicScripts.toScriptOf on the pipeline's NFC text: each run of another Indic block in lang's, when every
    character in it has a counterpart."""
    target = BLOCKS.get(lang)
    if target is None:
        return text
    text = unicodedata.normalize("NFC", text)  # TextPipeline.normalize comes first (nukta letters decompose)
    out, i = [], 0
    while i < len(text):
        block = _block(ord(text[i]))
        if block is None or block == target:
            out.append(text[i])
            i += 1
            continue
        end = i
        while end < len(text) and (_block(ord(text[end])) == block or text[end] in JOINERS):
            end += 1
        moved = [_counterpart(c, block, target, lang) for c in text[i:end]]
        out.append("".join(map(chr, moved)) if None not in moved else text[i:end])
        i = end
    folded = "".join(out)
    return text if folded == text else unicodedata.normalize("NFC", folded)
