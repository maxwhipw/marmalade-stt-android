"""Phantoms.cutRestart (#77), ported: Whisper starting its transcript over at the end of a decode.

When a decode's text ends in an unfinished piece after a sentence end, and that piece is the
beginning of the text's first sentence (or that beginning again and again), the piece goes:
「…使用しています。昆虫学者は」 keeps its first sentence. `backends.OfflineTranscriber` applies it to
every Whisper decode the loop guard stopped (sherpa patch 0012's "loop" event), as the app's
`whisperText` does (`restart_trim=False` for the raw text).
"""
import regex

# Java's \s is ASCII whitespace only.
_SPLIT = regex.compile(r"(?<=[.!?।])[ \t\n\x0b\f\r]+|(?<=[。！？])")
# Phantoms.kt UNFINISHED_END: a letter, mark, digit or clause mark (the guard's copy keeps its comma).
_UNFINISHED_END = regex.compile(r"[\p{L}\p{M}\p{N},;:，；：、]$")
_NOT_WORDY = regex.compile(r"[^\p{L}\p{M}\p{N}' ]")
_DIGITS = regex.compile(r"\p{N}+")
_NO_SPACES = regex.compile(r"[\p{Han}\p{Hiragana}\p{Katakana}\p{Thai}\p{Lao}\p{Khmer}\p{Myanmar}]")


def phrase_key(sentence: str) -> str:
    """Phantoms.phraseKey: lower case, punctuation as spaces, digit runs as "0", Turkish i folded."""
    t = sentence.lower().replace("i̇", "i").replace("ı", "i").replace("’", "'")
    return " ".join(_DIGITS.sub("0", _NOT_WORDY.sub(" ", t)).split())


def _period(items) -> int:
    """The shortest p for which `items` are whole copies of their first p."""
    n = len(items)
    return next(p for p in range(1, n + 1) if n % p == 0 and all(items[i] == items[i - p] for i in range(p, n)))


def cut_restart(text: str) -> str:
    trimmed = text.rstrip()
    if not _UNFINISHED_END.search(trimmed):
        return text
    pieces = _SPLIT.split(trimmed)
    if len(pieces) < 2:
        return text
    first, last = phrase_key(pieces[0]), phrase_key(pieces[-1])
    if not last:
        return text
    if _NO_SPACES.search(last):
        chars, first_chars = last.replace(" ", ""), first.replace(" ", "")
        block = chars[:_period(chars)]
        restart = len(block) >= 2 and len(first_chars) > len(block) and first_chars.startswith(block)
    else:
        words = last.split(" ")
        restart = first.startswith(" ".join(words[:_period(words)]) + " ")
    return trimmed[:len(trimmed) - len(pieces[-1])].rstrip() if restart else text
