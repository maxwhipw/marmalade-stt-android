"""Decode test sets with one engine, the way the app would, and record hypotheses and timing.

    python -m asrbench.run --work $WORK --engine parakeet-tdt-0-6b-v3 ls-clean fleurs-de ...
    python -m asrbench.run --work $WORK --engine qwen3-asr-0-6b --auto fleurs-de   # no language hint
    python -m asrbench.run --work $WORK --engine whisper-tiny-en --direct noise   # no VAD

Writes $WORK/results/<engine>/<set>[@auto|@direct].jsonl (one line per
utterance) and <same>.meta.json (the settings, the model files' hashes, the
venv's patch set, load time, peak RSS). Resumable: utterances already in the
output file are skipped; a rerun with other files or settings stops instead of
mixing two runs in one file (#304).

Every clip is levelled by session.agc first (the platform AGC's stand-in),
unless --no-agc. --preroll, --lead-silence and --no-agc tag the output file
(@preroll0.6s, @lead0s, @noagc) so variants sit next to the default run.

Language hint: engines that take one (catalog languageOptions) get the set's
language, as for a user who picked it; --auto sends "" (auto-detect, the app's
default for Whisper turbo, Nemotron 3.5 and Qwen3). Parakeet v3 always detects.
"""

import argparse
import json
import resource
import sys
import time
from math import gcd
from pathlib import Path

import miniaudio
import numpy as np
from scipy.signal import resample_poly

from . import engines as E
from . import cohere2, granite, venv_check
from .fetch_models import sha256
from .backends import (SAMPLE_RATE, WHISPER_TAIL_PADDINGS, OfflineTranscriber, StreamingRecognizer,
                       no_arena_provider, silero_vad)
from .session import (OFFLINE_PREROLL_SAMPLES, SOFT_AGC_1_2_3, STREAMING_PREROLL_SAMPLES, agc, direct_offline,
                      direct_online, max_decode_samples, offline_session, online_session)


def load_audio(path: str) -> np.ndarray:
    """Mono float32 at 16 kHz. miniaudio decodes FLAC/WAV/MP3; scipy resamples if needed."""
    info = miniaudio.get_file_info(path)
    d = miniaudio.decode_file(path, output_format=miniaudio.SampleFormat.FLOAT32, nchannels=1,
                              sample_rate=info.sample_rate)
    x = np.asarray(d.samples, dtype=np.float32)
    if d.sample_rate != SAMPLE_RATE:
        g = gcd(SAMPLE_RATE, d.sample_rate)
        x = resample_poly(x, SAMPLE_RATE // g, d.sample_rate // g).astype(np.float32)
    return x


def read_jsonl(path: Path) -> list[dict]:
    if not path.exists():
        return []
    return [json.loads(line) for line in path.read_text().splitlines() if line.strip()]


def model_files(engine, model_dir: Path) -> dict[str, str]:
    """name -> sha256 of the engine's files; of everything in the directory for the bench engines that list none."""
    names = [f.name for f in engine.files] or [p.name for p in model_dir.iterdir() if p.is_file()]
    return {n: sha256(model_dir / n) for n in sorted(names) if (model_dir / n).is_file()}


# Of the meta: what a rerun may change (the paths' contents are in "files" and "arena").
PER_RUN = {"load_s", "peak_rss_mb", "model_dir", "provider"}


def resume_problem(old: dict, new: dict) -> str | None:
    """Why `new`'s run can't add to a file whose meta is `old`, or None when they are the same run."""
    if "files" not in old:
        return "its meta.json doesn't say which model files wrote it"
    new = json.loads(json.dumps(new))
    changed = [k for k in new if k not in PER_RUN and old.get(k) != new[k]]
    return ", ".join(f"{k} was {old.get(k)}, now {new[k]}" for k in changed) or None


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--engine", required=True, choices=[*E.BY_ID, *granite.ENGINES, *cohere2.ENGINES])
    ap.add_argument("--auto", action="store_true", help="no language hint (auto-detect)")
    ap.add_argument("--spoken", action="store_true",
                    help="Whisper with --auto: the set's language as the spoken language, whose token budget "
                         "and decode cap apply on auto-detect (SpeechPrefs.budgetLanguageFor, #127); "
                         "tags the output @spoken")
    ap.add_argument("--hint", help="this language hint instead of the set's (#57: phantoms per language on the "
                                   "noise sets); tags the output @hint-<lang>")
    ap.add_argument("--among", metavar="PL,EN",
                    help="detect the language among these only, as the app does for someone who speaks them (one: told) "
                         "(#247, sherpa patches 0018 and 0019): Whisper, Qwen3-ASR, Cohere Transcribe 2, Canary 1B v2; tags @among-pl-en")
    ap.add_argument("--native", action="store_true",
                    help="Cohere Transcribe 2 through the venv's sherpa-onnx (patches 0013 and 0018, what the app "
                         "runs) instead of cohere2.py; tags @native")
    ap.add_argument("--direct", action="store_true", help="no VAD: whole clip to the model")
    ap.add_argument("--vad", type=Path, help="silero_vad.onnx (default: $WORK/silero_vad.onnx)")
    ap.add_argument("--preroll", type=float,
                    help="seconds kept before the VAD onset (default: the app's, 0.6 offline / 1.0 streaming); "
                         "tags the output @prerollNs")
    ap.add_argument("--lead-silence", type=float, default=0.5,
                    help="seconds of mic noise before the clip; another value tags the output @leadNs")
    ap.add_argument("--no-agc", action="store_true",
                    help="skip the AGC stand-in (the clip at its recorded level); tags the output @noagc")
    ap.add_argument("--soft-agc", action="store_true",
                    help="run session.SoftAgc on the hops (the app without a platform AGC); tags @softagc")
    ap.add_argument("--soft-agc-1-2-3", action="store_true",
                    help="--soft-agc with SoftAgc as released up to 1.2.3 (+30 dB, 3 dB/s; #204); tags @softagc123")
    ap.add_argument("--results", default="results", help="results directory under $WORK")
    ap.add_argument("--tail-silence", type=float, default=1.0)
    ap.add_argument("--threads", type=int, default=E.NUM_THREADS)
    ap.add_argument("--limit", type=int,
                    help="only the first N utterances of each set (for engines too slow for the full set)")
    ap.add_argument("--tail-padding", type=float,
                    help="seconds of zeros after each offline decode (default: the app's, 0.3 s for NeMo, else 0), "
                         "or, for a streaming engine, fed before each utterance's input_finished (default: the "
                         "app's, its chunk + 0.2 s); "
                         "tags the output @tailNs")
    ap.add_argument("--whisper-tail-paddings", type=int,
                    help="Whisper only: feature frames of zeros after the speech in the encoder input (the "
                         f"app's {WHISPER_TAIL_PADDINGS} otherwise; #46); tags the output @wtailN")
    ap.add_argument("--no-whisper-budget", action="store_true",
                    help="Whisper only: no per-language token budget (#54; needs sherpa patch 0005 to matter); "
                         "tags the output @nobudget")
    ap.add_argument("--max-decode", type=float,
                    help="offline only: cut utterances at this many seconds, pre-roll included (the app's "
                         "UtteranceCap otherwise: 28.6 s, Whisper in Hindi 21 s; #54); tags the output @capNs")
    ap.add_argument("--whisper-option", action="append", default=[], metavar="KEY=VALUE",
                    help="Whisper only: a sherpa stream option for every decode, e.g. loop_guard=0 to run without "
                         "the loop guard (#104, patch 0007); repeatable; tags the output @KEYVALUE each")
    ap.add_argument("--whisper-budget", metavar="K,C",
                    help="Whisper only: the token budget ceil(K * s) + C for the run's language instead of "
                         "the app's (#104); tags the output @budgetK-C")
    ap.add_argument("--hotwords", type=Path,
                    help="Qwen3-ASR only: these terms (one per line) as context in the prompt, sherpa's "
                         "\"hotwords\" stream option (#149: a reference pass on a user's own list); tags the "
                         "output @hotwords")
    ap.add_argument("--model-dir", type=Path,
                    help="the engine's files (same names) from this directory instead, e.g. a re-quantised "
                         "variant (#55); needs --variant")
    ap.add_argument("--variant", help="tags the output @<variant> (with --model-dir)")
    ap.add_argument("--no-restart-trim", action="store_true",
                    help="Whisper's text as the model wrote it, without Phantoms.cutRestart (#77)")
    ap.add_argument("--decode-all-rests", action="store_true",
                    help="also decode the cut rests only the level drop rules out (#77), into \"rests\", not the "
                         "hyp; their decodes count in decode_s; tags @allrests")
    ap.add_argument("--transcript-mode", choices=cohere2.TRANSCRIPT_MODES,
                    help="Cohere Transcribe 2 only: verbatim (the default: fillers and repeats kept) or clean "
                         "(#199); clean tags the output @clean")
    ap.add_argument("--no-arena", action="store_true",
                    help="offline only: ORT's CPU memory arena off, as OrtTuning -noarena (#47); tags @noarena")
    ap.add_argument("--trim-tail", type=float,
                    help="offline sherpa engines: decode each input without its trailing quiet (20 ms frames 30 dB "
                         "under its loudest) beyond this many seconds, -1 for none (GigaAM before #208); default "
                         "the app's (0.2 s for GigaAM, #208, else none); tags @trimNs")
    ap.add_argument("--input-gain", type=float,
                    help="multiply every offline decode's samples by this (#245; default: the engine's own, "
                         "kulak-tdt-hf 8, else 1: the app's kulak-tdt has none, #259); tags @gainG")
    ap.add_argument("--beam", type=int, default=0,
                    help="modified_beam_search with this many paths for a streaming transducer (#245; the app "
                         "is greedy); tags @beamN")
    ap.add_argument("--allow-stale-venv", action="store_true",
                    help="run on a venv whose sherpa-onnx wasn't built from the repo's third_party/patches "
                         "(#250: by default run.py refuses one, since its results don't show the app)")
    ap.add_argument("sets", nargs="+")
    args = ap.parse_args()
    if why := venv_check.problem():
        if not args.allow_stale_venv:
            raise SystemExit(f"STALE VENV: {why} (--allow-stale-venv runs anyway)")

    engine = E.BY_ID.get(args.engine) or granite.ENGINES.get(args.engine) or cohere2.ENGINES[args.engine]
    if (args.model_dir is None) != (args.variant is None):
        raise SystemExit("--model-dir and --variant go together")
    model_dir = args.model_dir or args.work / "models" / (getattr(engine, "model_subdir", "") or engine.id)
    vad = silero_vad(args.vad or args.work / "silero_vad.onnx")
    if args.hint and args.auto:
        raise SystemExit("--hint and --auto exclude each other")
    if args.among and (args.hint or args.auto):
        raise SystemExit("--among is neither --hint nor --auto")
    if args.among and engine.family not in (E.WHISPER, E.QWEN3_ASR, cohere2.COHERE2) and engine.id != "canary-1b-v2":
        raise SystemExit(f"{engine.id} can't detect among a set")
    if args.native and engine.family != cohere2.COHERE2:
        raise SystemExit("--native is for Cohere Transcribe 2 engines")
    suffix = ("@direct" if args.direct else "") + ("@auto" if args.auto else "")
    if args.spoken:
        if not args.auto or engine.family != E.WHISPER or args.no_whisper_budget:
            raise SystemExit("--spoken is for Whisper with --auto and its budget")
        suffix += "@spoken"
    if args.hint:
        if not engine.takes_language_hint:
            raise SystemExit(f"{engine.id} takes no language hint")
        suffix += f"@hint-{args.hint}"
    if args.among:
        suffix += "@among-" + args.among.replace(",", "-")
    if args.native:
        suffix += "@native"
    if args.preroll is not None:
        suffix += f"@preroll{args.preroll:g}s"
    if args.lead_silence != 0.5:
        suffix += f"@lead{args.lead_silence:g}s"
    if args.no_agc:
        suffix += "@noagc"
    if args.soft_agc_1_2_3:
        if args.soft_agc:
            raise SystemExit("--soft-agc and --soft-agc-1-2-3 exclude each other")
        suffix += "@softagc123"
        args.soft_agc = SOFT_AGC_1_2_3
    elif args.soft_agc:
        suffix += "@softagc"
    if args.tail_padding is not None:
        suffix += f"@tail{args.tail_padding:g}s"
    if args.trim_tail is not None:
        suffix += f"@trim{args.trim_tail:g}s"
    if args.whisper_tail_paddings is not None:
        if engine.family != E.WHISPER:
            raise SystemExit("--whisper-tail-paddings is for Whisper engines")
        suffix += f"@wtail{args.whisper_tail_paddings}"
    if args.no_whisper_budget:
        if engine.family != E.WHISPER:
            raise SystemExit("--no-whisper-budget is for Whisper engines")
        suffix += "@nobudget"
    whisper_options = dict(o.split("=", 1) for o in args.whisper_option)
    if (whisper_options or args.whisper_budget) and engine.family != E.WHISPER:
        raise SystemExit("--whisper-option and --whisper-budget are for Whisper engines")
    if args.whisper_budget and args.no_whisper_budget:
        raise SystemExit("--whisper-budget and --no-whisper-budget exclude each other")
    suffix += "".join(f"@{k}{v}" for k, v in whisper_options.items())
    stream_options = dict(whisper_options)
    if args.hotwords:
        if engine.family != E.QWEN3_ASR:
            raise SystemExit("--hotwords is for Qwen3-ASR engines")
        # The terms stay out of the file name: they can be a user's own list.
        stream_options["hotwords"] = ",".join(
            t.strip() for t in args.hotwords.read_text(encoding="utf-8").splitlines() if t.strip())
        suffix += "@hotwords"
    if args.whisper_budget:
        suffix += "@budget" + args.whisper_budget.replace(",", "-")
    if args.no_restart_trim:
        if engine.family != E.WHISPER:
            raise SystemExit("--no-restart-trim is for Whisper engines")
        suffix += "@norestart"
    if args.max_decode is not None:
        if engine.streaming:
            raise SystemExit("--max-decode is for offline engines")
        suffix += f"@cap{args.max_decode:g}s"
    if args.decode_all_rests:
        suffix += "@allrests"
    if args.transcript_mode:
        if engine.family != cohere2.COHERE2:
            raise SystemExit("--transcript-mode is for Cohere Transcribe 2 engines")
        if args.transcript_mode == "clean":
            suffix += "@clean"
    if args.variant:
        suffix += f"@{args.variant}"
    if args.no_arena:
        if engine.streaming or engine.family in (granite.GRANITE_CTC, cohere2.COHERE2):
            raise SystemExit("--no-arena is for sherpa-onnx offline engines")
        suffix += "@noarena"
    if args.input_gain is not None:
        if engine.streaming or engine.family in (granite.GRANITE_CTC, cohere2.COHERE2):
            raise SystemExit("--input-gain is for sherpa-onnx offline engines")
        suffix += f"@gain{args.input_gain:g}"
    if args.beam:
        if engine.family != E.STREAMING_TRANSDUCER:
            raise SystemExit("--beam is for streaming transducers")
        suffix += f"@beam{args.beam}"
    if args.preroll is not None:
        preroll = int(args.preroll * SAMPLE_RATE)
    else:
        preroll = STREAMING_PREROLL_SAMPLES if engine.streaming else OFFLINE_PREROLL_SAMPLES
    files: dict[str, str] | None = None  # hashed once, when the first set needs decoding
    loaded: dict[tuple[str, str], object] = {}  # (language hint, spoken language) -> recognizer

    for set_name in args.sets:
        manifest = read_jsonl(args.work / "data" / set_name / "manifest.jsonl")[:args.limit]
        if not manifest:
            raise SystemExit(f"no manifest for {set_name}; run prepare_data / make_synthetic")
        lang = manifest[0]["lang"]  # what the clips are in, which scoring goes by, whatever the hint
        if not args.hint and lang not in engine.languages and not (
                (args.auto or args.among) and engine.family == E.WHISPER and engine.takes_language_hint):
            auto = " (--auto or --among: the app's Auto)" if engine.family == E.WHISPER and engine.takes_language_hint else ""
            print(f"skip {engine.id} {set_name}: {lang} not supported{auto}", flush=True)
            continue
        hint = "" if args.auto or args.among else args.hint or lang
        spoken = lang if args.spoken else ""
        max_decode = (int(args.max_decode * SAMPLE_RATE) if args.max_decode is not None
                      else max_decode_samples(engine.family, hint, preroll, spoken))
        out = args.work / args.results / engine.id / f"{set_name}{suffix}.jsonl"
        out.parent.mkdir(parents=True, exist_ok=True)
        done = {r["id"] for r in read_jsonl(out)}
        todo = [utt for utt in manifest if utt["id"] not in done]
        if not todo:
            print(f"done {engine.id} {set_name}{suffix} already", flush=True)
            continue

        load_seconds = 0.0
        if (hint, spoken) not in loaded:
            t0 = time.perf_counter()
            cls = (granite.GraniteTranscriber if engine.family == granite.GRANITE_CTC
                   else cohere2.transcriber if engine.family == cohere2.COHERE2
                   else StreamingRecognizer if engine.streaming else OfflineTranscriber)
            loaded.clear()  # one model in memory at a time
            extra = {} if args.tail_padding is None else {"tail_padding": int(args.tail_padding * SAMPLE_RATE)}
            if args.trim_tail is not None:
                extra["trim_tail"] = int(args.trim_tail * SAMPLE_RATE)
            if args.whisper_tail_paddings is not None:
                extra["whisper_tail_paddings"] = args.whisper_tail_paddings
            if args.no_whisper_budget:
                extra["whisper_token_budget"] = False
            if stream_options:
                extra["stream_options"] = stream_options
            if args.whisper_budget:
                extra["whisper_budget"] = tuple(int(x) for x in args.whisper_budget.split(","))
            if args.no_arena:
                extra["provider"] = no_arena_provider(args.work)
            if args.no_restart_trim:
                extra["restart_trim"] = False
            if spoken:
                extra["budget_language"] = spoken
            if args.transcript_mode:
                extra["transcript_mode"] = args.transcript_mode
            if args.among:
                extra["among"] = args.among.split(",")
            if args.native:
                extra["native"] = True
            if args.input_gain is not None:
                extra["input_gain"] = args.input_gain
            if args.beam:
                extra["beam"] = args.beam
            loaded[hint, spoken] = cls(engine, model_dir, hint, num_threads=args.threads, **extra)
            load_seconds = time.perf_counter() - t0
        rec = loaded[hint, spoken]

        meta = out.with_suffix(".meta.json")
        old = json.loads(meta.read_text()) if meta.exists() else {}
        if files is None:
            files = model_files(engine, model_dir)
        settings = {
            "engine": engine.id, "set": set_name, "hint": hint, "spoken": spoken, "direct": args.direct,
            "threads": args.threads, "lead_silence": args.lead_silence, "tail_silence": args.tail_silence,
            "preroll_s": None if args.direct else preroll / SAMPLE_RATE,
            "max_decode_s": None if args.direct or engine.streaming else max_decode / SAMPLE_RATE,
            "agc": not args.no_agc, "soft_agc": args.soft_agc,
            "tail_padding_s": len(rec.tail) / SAMPLE_RATE if hasattr(rec, "tail") else None,
            "whisper_tail_paddings": (args.whisper_tail_paddings or WHISPER_TAIL_PADDINGS) if engine.family == E.WHISPER else None,
            "model_dir": str(model_dir), "arena": not args.no_arena,
            "stream_options": getattr(rec, "stream_options", None), "provider": getattr(rec, "provider", None),
            "whisper_budget": args.whisper_budget, "decode_all_rests": args.decode_all_rests,
            "transcript_mode": getattr(rec, "transcript_mode", None),
            **({"among": args.among} if args.among else {}), **({"native": True} if args.native else {}),
            "input_gain": getattr(rec, "input_gain", None), "beam": args.beam or None,
            "files": files, "patch_set": venv_check.recorded_patch_set(Path(sys.prefix)),
            "native_sources": venv_check.recorded_pins(Path(sys.prefix)),
            "load_s": round(load_seconds, 2) or old.get("load_s"),
        }
        if done and (why := resume_problem(old, settings)):
            raise SystemExit(f"{out} holds {len(done)} clips of another run: {why}. Move it or use --results.")
        meta.write_text(json.dumps(settings, indent=1))
        with out.open("a") as f:
            for utt in todo:
                if hasattr(rec, "decodes"):
                    rec.decodes.clear()
                if hasattr(rec, "loops_stopped"):
                    rec.loops_stopped = 0
                audio = load_audio(utt["audio"])
                if not args.no_agc:
                    audio = agc(audio)
                if args.direct:
                    res = direct_online(audio, rec) if engine.streaming else direct_offline(audio, rec)
                elif engine.streaming:
                    res = online_session(audio, rec, vad, args.tail_silence, args.lead_silence, preroll,
                                         args.soft_agc)
                else:
                    res = offline_session(audio, rec, vad, args.tail_silence, args.lead_silence, preroll,
                                          args.soft_agc, max_decode=max_decode,
                                          decode_all_rests=args.decode_all_rests)
                f.write(json.dumps({
                    "id": utt["id"], "lang": lang, "ref": utt["text"], "hyp": res.text,
                    **({"hint": args.hint} if args.hint else {}),
                    "audio_s": round(len(audio) / SAMPLE_RATE, 3), "decode_s": round(res.decode_seconds, 4),
                    "segments": res.segments, "flushed_tail": res.flushed_tail, "near_silent": res.near_silent,
                    "finals": res.finals, "rms_db": res.rms_db,
                    **({"decodes": rec.decodes} if getattr(rec, "decodes", None) else {}),
                    **({"rests": res.rests} if getattr(res, "rests", None) else {}),
                    **({"loops_stopped": rec.loops_stopped} if getattr(rec, "loops_stopped", 0) else {}),
                }, ensure_ascii=False) + "\n")
                f.flush()
        meta.write_text(json.dumps(
            {**settings, "peak_rss_mb": round(resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 1024)}, indent=1))
        print(f"done {engine.id} {set_name}{suffix}", flush=True)


if __name__ == "__main__":
    main()
