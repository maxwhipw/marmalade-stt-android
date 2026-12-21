"""Whisper turbo's tokens per second of speech, per language, from FLEURS references (#108).

    python -m asrbench.token_rate --work $WORK                 # every FLEURS language turbo knows
    python -m asrbench.token_rate --work $WORK --audio ta bn   # fetch these languages' test audio first

Each FLEURS test reference is re-encoded with turbo's byte-level BPE (`turbo-tokens.txt`,
tiktoken's algorithm): the decoder steps that sentence needs. Seconds are the speech in the
clip, first to last sample above 5 % of its peak (as #54 measured), where the test audio is
on disk (`raw/fleurs/<config>/test/`, from prepare_data or `--audio`); else the whole clip
from the TSV's sample count, which holds FLEURS's silence before and after the speech, so
its rate reads low (column "span": speech or clip). Clips under 2 s are left out of the rates.

For each language: tokens a second p50 / p95 / p99 / max, the most tokens one sentence
needs, how many references pass Whisper's 224, and how long an utterance at the p95 rate
is when it reaches 224 tokens. Flag "sentences": at least 1 % of the FLEURS sentences pass 224,
so ordinary dictation does; "long": only an utterance of continuous speech longer than the
p95 rate allows, inside the app's 28.6 s decode cap, would.
"""
import argparse
import base64
import csv
import tarfile
from pathlib import Path

import numpy as np
import regex

from .prepare_data import FLEURS_REV, HF, download

WHISPER_SAMPLE_LEN = 224
MAX_DECODE_SECONDS = 28.6  # UtteranceCap.MAX_DECODE_SAMPLES
MIN_SECONDS = 2.0

# EngineLanguages.WHISPER_MULTILINGUAL (EngineRatings.kt).
WHISPER_MULTILINGUAL = set("""
    en zh de es ru ko fr ja pt tr pl ca nl ar sv it id hi fi vi he uk el ms cs ro da hu ta nb th ur hr bg lt la
    mi ml cy sk te fa lv bn sr az sl kn et mk br eu is hy ne mn bs kk sq sw gl mr pa si km sn yo so af oc ka be
    tg sd gu am yi lo uz fo ht ps tk nn mt sa lb my bo fil mg as tt haw ln ha ba jv su yue""".split())

# FLEURS's 102 configs at FLEURS_REV (data/), language part first.
FLEURS_CONFIGS = """
    af_za am_et ar_eg as_in ast_es az_az be_by bg_bg bn_in bs_ba ca_es ceb_ph ckb_iq cmn_hans_cn cs_cz cy_gb
    da_dk de_de el_gr en_us es_419 et_ee fa_ir ff_sn fi_fi fil_ph fr_fr ga_ie gl_es gu_in ha_ng he_il hi_in
    hr_hr hu_hu hy_am id_id ig_ng is_is it_it ja_jp jv_id ka_ge kam_ke kea_cv kk_kz km_kh kn_in ko_kr ky_kg
    lb_lu lg_ug ln_cd lo_la lt_lt luo_ke lv_lv mi_nz mk_mk ml_in mn_mn mr_in ms_my mt_mt my_mm nb_no ne_np
    nl_nl nso_za ny_mw oc_fr om_et or_in pa_in pl_pl ps_af pt_br ro_ro ru_ru sd_in sk_sk sl_si sn_zw so_so
    sr_rs sv_se sw_ke ta_in te_in tg_tj th_th tr_tr uk_ua umb_ao ur_pk uz_uz vi_vn wo_sn xh_za yo_ng
    yue_hant_hk zu_za""".split()


def app_code(config: str) -> str:
    code = config.split("_")[0]
    return {"cmn": "zh"}.get(code, code)


TURBO_FLEURS = {app_code(c): c for c in FLEURS_CONFIGS if app_code(c) in WHISPER_MULTILINGUAL}


class WhisperBpe:
    """Whisper's multilingual byte-level BPE from sherpa's tokens file (base64 bytes, id = rank)."""
    _PAT = regex.compile(r"""'s|'t|'re|'ve|'m|'ll|'d| ?\p{L}+| ?\p{N}+| ?[^\s\p{L}\p{N}]+|\s+(?!\S)|\s+""")

    def __init__(self, tokens: Path):
        self.ranks: dict[bytes, int] = {}
        for line in tokens.read_text().splitlines():
            b64, i = line.split()
            self.ranks[base64.b64decode(b64)] = int(i)

    def _pieces(self, piece: bytes) -> list[bytes]:
        if piece in self.ranks:
            return [piece]
        parts = [piece[i:i + 1] for i in range(len(piece))]
        while len(parts) > 1:
            pairs = [(self.ranks.get(parts[i] + parts[i + 1]), i) for i in range(len(parts) - 1)]
            ranked = [p for p in pairs if p[0] is not None]
            if not ranked:
                break
            _, i = min(ranked)
            parts[i:i + 2] = [parts[i] + parts[i + 1]]
        return parts

    def encode(self, text: str) -> list[int]:
        """[text]'s token ids (#177: the loop guard compares ids)."""
        return [self.ranks[p] for m in self._PAT.findall(text) for p in self._pieces(m.encode())]

    def count(self, text: str) -> int:
        """Decoder steps for [text]: its tokens, without the prompt or end of text."""
        return sum(len(self._pieces(m.encode())) for m in self._PAT.findall(text))


def speech_seconds(path: Path) -> float:
    from .run import load_audio
    a = np.abs(load_audio(str(path)))
    idx = np.nonzero(a > 0.05 * a.max())[0]
    return (idx[-1] - idx[0]) / 16000


def fetch_audio(work: Path, config: str) -> None:
    raw = work / "raw" / "fleurs" / config
    tgz = download(f"{HF}/google/fleurs/resolve/{FLEURS_REV}/data/{config}/audio/test.tar.gz", raw / "test.tar.gz")
    if not (raw / "test").exists():
        with tarfile.open(tgz) as t:
            t.extractall(raw, filter="data")


def language_rates(work: Path, config: str, bpe: WhisperBpe) -> dict:
    raw = work / "raw" / "fleurs" / config
    tsv = download(f"{HF}/google/fleurs/resolve/{FLEURS_REV}/data/{config}/test.tsv", raw / "test.tsv")
    audio = raw / "test"
    speech = audio.is_dir()
    rates, tokens = [], []
    with tsv.open(newline="") as f:
        for row in csv.reader(f, delimiter="\t", quoting=csv.QUOTE_NONE):
            # id, file name, raw transcription, normalised, characters, num_samples, gender
            n = bpe.count(row[2])
            sec = speech_seconds(audio / row[1]) if speech else int(row[5]) / 16000
            tokens.append(n)
            if sec >= MIN_SECONDS:
                rates.append(n / sec)
    r = np.array(rates)
    p50, p95, p99 = np.percentile(r, [50, 95, 99])
    return {"lang": app_code(config), "config": config, "span": "speech" if speech else "clip",
            "clips": len(tokens), "p50": p50, "p95": p95, "p99": p99, "max": r.max(),
            "most_tokens": max(tokens), "over_224": sum(n > WHISPER_SAMPLE_LEN for n in tokens),
            "s_to_224_at_p95": WHISPER_SAMPLE_LEN / p95}


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--audio", nargs="*", default=[], help="app language codes whose FLEURS test audio to fetch")
    ap.add_argument("langs", nargs="*", help=f"app language codes (default: all {len(TURBO_FLEURS)})")
    args = ap.parse_args()
    bpe = WhisperBpe(args.work / "models" / "whisper-turbo" / "turbo-tokens.txt")
    for lang in args.audio:
        fetch_audio(args.work, TURBO_FLEURS[lang])
    rows = [language_rates(args.work, TURBO_FLEURS[lang], bpe) for lang in (args.langs or sorted(TURBO_FLEURS))]
    print("| Language | FLEURS | span | clips | tokens/s p50 | p95 | p99 | max | most tokens | refs > 224 "
          "| 224 tokens at p95 | flag |")
    print("|---|---|---|---|---|---|---|---|---|---|---|---|")
    for r in sorted(rows, key=lambda r: -r["p95"]):
        flag = ("**sentences**" if r["over_224"] >= 0.01 * r["clips"] else
                "long" if r["s_to_224_at_p95"] < MAX_DECODE_SECONDS else "")
        print(f"| {r['lang']} | {r['config']} | {r['span']} | {r['clips']} | {r['p50']:.1f} | {r['p95']:.1f} "
              f"| {r['p99']:.1f} | {r['max']:.1f} | {r['most_tokens']} | {r['over_224']} "
              f"| {r['s_to_224_at_p95']:.1f} s | {flag} |")


if __name__ == "__main__":
    main()
