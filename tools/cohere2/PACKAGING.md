# Cohere Transcribe 2.0 and 2.0 Nano in the app: packaging (#199, #202)

How the ONNX files from this directory (`export_onnx.py`, `quantize.py`) run in the Android app, and what
publishing them takes. The Nano's `v24` is published on the engines repo; the 2B tags (`v20`, `v21`) are picked, not created.

## Status

- **Runtime:** sherpa-onnx with `third_party/patches/sherpa-onnx/0013-cohere-transcribe-v2.patch` (the patch
  list in `README.md`, all seven items), `EngineFamily.COHERE_TRANSCRIBE` in the app.
- **Nano (`v24`): in the release catalog (#202)**, `SttEngineCatalog`'s `cohere-transcribe-2-nano`, the one
  recommended engine for its 14 languages on phones it fits (`EngineRecommender`, rules 8; 4 GB phones since
  rules 11). Its encoder is #230's mixed 4/8-bit build (`docs/benchmarks/2026-12-nano-quant.md`), with the 8-bit
  decoder and tokens (#240, Max's ruling 16); the all-8-bit set picked for `v19` was never published and isn't
  used. NOTICE.md, the licences screen, the ethics review (`docs/model-reviews/cohere-transcribe-2.md`) and
  `tools/release/engine-urls.txt` carry it. Its three files are published under `v24` (#241), and
  `tools/release/check-engine-urls.sh` checks them.
- **2B (`v20`): ready, off.** `SttEngineCatalog.cohere2` with a RAM gate (`minTotalMemBytes`, 7 GiB: an 8 GB
  phone passes, a 6 GB one doesn't), listed only when `SttEngineCatalog.OFFER_COHERE_2` is true (its KDoc has
  the flip checklist), never recommended. Debug builds keep it as a `DebugEngines` candidate while the switch is
  off, as they do the 4-bit 2B (`v21`, no gate).

## Candidate file sets

Install layout `models/<id>/<file>`; engines-repo asset names `<id>-<file>` (D5); one release per engine. All
three are our own conversions of CohereLabs' Apache-2.0 checkpoints (2B at
`48365bd792a8542f8a833ee468c261106a9dc80d`, Nano at `5c711e69110b7a9759876fe2e1ad4d831ab7bdc8`), so they
would be made on the engines repo rather than re-hosted from elsewhere. `tokens.txt` is the same file for
both sizes.

| engine id | tag | file | bytes | sha256 |
|---|---|---|---:|---|
| `cohere-transcribe-2-nano` | `v24` | `encoder.onnx` | 267,999,222 | `03ab166485e64e0a492bd69439e30df1064cbc71a87f298dee5a367dbc9d9893` |
| | | `decoder.onnx` | 152,201,422 | `037de299bc7f69d36ccefa0c01eb034f086478b4f6361d528113df91fdb5a7f6` |
| | | `tokens.txt` | 207,432 | `21ab6cd6f8e45f78021764f2e904e66434ff3a82508463a7f0a218eada320899` |
| `cohere-transcribe-2` | `v20` | `encoder.onnx` | 1,274,396 | `76074ccd0e7757d39f47d6bd894114fcde554b15d7fe00e2a5227b6ab11c2f4d` |
| | | `encoder.onnx.data` | 1,899,880,448 | `dbc97ae7f587fe5405f8359ccecdfaf4f425925677ed91cbcf584cd424fcd10c` |
| | | `encoder.onnx.data1` | 348,438,528 | `658d54d83708199e5bb26808dcc88dc3ac4b3934fc17d9e5994a3445b0e8e160` |
| | | `decoder.onnx` | 218,406,018 | `f891237e171f52e616073bbcd10081f02efac373b362abff06842349ba57b26d` |
| | | `tokens.txt` | 207,432 | `21ab6cd6f8e45f78021764f2e904e66434ff3a82508463a7f0a218eada320899` |
| `cohere-transcribe-2-q4` | `v21` | `encoder.onnx` | 1,252,962,991 | `8e76010358fad0b14c2b00d94ad1bb159ac07969b3afcc568deac61caa10c008` |
| | | `decoder.onnx` | 159,685,714 | `889a3294ce2500a82aeba27303f34576dc8ec3fd39669cc1cbec2cc69fa50508` |
| | | `tokens.txt` | 207,432 | `21ab6cd6f8e45f78021764f2e904e66434ff3a82508463a7f0a218eada320899` |

Totals: Nano 420,408,076 bytes (420 MB; the 8-bit encoder's set was 567,884,427); 2B int8 2,468,206,822 (2.47 GB); 2B 4-bit 1,412,856,137 (1.41 GB).
URLs: `https://github.com/maxwhipw/marmalade-stt-engines/releases/download/<tag>/<id>-<file>`.

The Nano's decoder is weight-only 8-bit MatMulNBits in blocks of 32 (LM head 8-bit), and its encoder 4-bit
blocks of 32 with calibrated scales and 58 of its 298 layers 8-bit (`tools/quant4/quant4.py --imatrix --eight`;
the recipe is in `docs/benchmarks/2026-12-nano-quant.md`, "Reproduce", and the file sits in the bench directory's
`models/cohere-transcribe-2-0-nano-q4c/` with the decoder and tokens). The 2B int8 is `quantize.py`'s 8-bit
recipe on both graphs; the 2B 4-bit is 4-bit blocks of 32 with the LM head 8-bit (`README.md` §4), a fallback
for phones where the int8 files don't fit.

### Why the 2B encoder is three files

GitHub release assets must be under 2 GiB, and `quantize.py` writes the 2B int8 encoder's weights as one
2,246,518,784-byte `encoder.onnx.data`. `shard_external.py` rewrites the graph's external-data entries so the
same tensors, unchanged and in order, sit in `encoder.onnx.data` (1.9 GB) and `encoder.onnx.data1`
(page-aligned offsets); ONNX Runtime opens both by the names the graph records, next to it. The split files
give the same text as the single-file export on all 28 test clips (host, patched sherpa-onnx). The app knows
them as `FileRole.EXTERNAL_DATA`: installed and checked like any file, looked up by nobody.

```sh
python tools/cohere2/shard_external.py --src $WORK/models/cohere-transcribe-2-0-int8/encoder.onnx \
  --out app-int8/encoder.onnx          # then copy decoder.onnx and tokens.txt next to it
```

## Licence entries

The Nano's NOTICE.md section and `LicenseCatalog` component (`cohere-transcribe-2-nano`) are in place. The 2B's
component (`cohere-transcribe-2`, release `v20`) is written in `LicenseCatalog` and listed only while
`OFFER_COHERE_2` is on; flipping the switch also needs its NOTICE.md section (the Nano's, with the `v20` file
table and the 2B's source commit).

## Host parity (sherpa-onnx with patch 0013 against the harness)

The 28 test clips of the model repos (`tests/audio`, two FLEURS clips per language), decoded by a small C++
program on the patched sherpa-onnx (all 13 patches, ONNX Runtime 1.28) and by
`tools/asr-bench/asrbench/cohere2.py` (Python, ONNX Runtime 1.28.0), 4 threads each, language set and auto:

| files | language set: same text | auto: same text |
|---|---|---|
| Nano int8 | 28/28 | 28/28 |
| Nano 4-bit | 27/28 | 24/28 |
| 2B int8 | 27/28 | 27/28 |
| 2B 4-bit | 27/28 | 28/28 |

All 8 differences are the front-end's float rounding, not the decoder: the patch's features (float log, double
sums) differ from the harness's numpy ones by at most 1.0e-3 (mean about 5e-6 per value), and the harness's
decoder fed the patch's features gives sherpa-onnx's text on all 224 decodes. The flips are near ties on clips
known to be fragile: punctuation in ar_eg-1795 (as with auto in `README.md` §1), en_us-1852 (the clip whose text
changes with the dither), and a spelling or comma in 4-bit decodes (ja_jp-1744, cmn_hans_cn-1759, es_419-1664,
nl_nl-1689). Auto mode decodes the same as the harness's `<|unklang|>` prompt. The patch's gtests (front-end
frame count and normalisation, token budget, special tokens) pass on the host.

## On a Pixel 6a

The same check on the phone, with a decoder program linked against the APK build's own sherpa-onnx libraries
and ONNX Runtime (`docs/benchmarks/2026-12-cohere-transcribe-2-6a/`): the host's text in 110 of 112 decodes
(Nano int8 and 2B int8, language set and auto; the two are Arm/x86 near ties in 2B auto). Speed and memory in the
app, and transcribe.cpp's GGUFs on the same phone, are in that directory's README: the Nano int8 decodes at about
Parakeet Ultra's speed with 1.2 GB of memory, the 2B int8 at about 4× Ultra's time with 3.3 GB (it ran without
being killed on the 6a's 5.7 GB).
