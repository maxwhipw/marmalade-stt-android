# Underdog Bark 3.0 Clean: disfluency removal against the app's "Remove filler words", October 2026 (#110)

Max asked to try Bark 3.0 Clean himself ("I like the clean part of it how it removes filler"). Clean is Conway
Research's Bark 3.0 Plus post-trained to leave out fillers ("um", "uh"), filler phrases ("you know", "I mean"),
false starts and repeated words (https://huggingface.co/ConwayResearch/Underdog-Bark-3.0-Clean, commit `6d34ed86`,
CC-BY-4.0; #107's review covers the family, `docs/model-reviews/underdog-bark-3.0.md`). This is a quick host check
on the benchmark host (Ryzen AI Max+ 395) with the #107 harness (`tools/asr-bench`, the app's session pipeline, VAD and sherpa-onnx build), and
the comparison with the app's own rule-based cleanup. Max's test build is described in HANDOFF.md (#110).

## Answers

- **It removes what it says.** On DisfluencySpeech's test split it leaves out 99 % of filled pauses, 94 % of
  discourse markers and editing terms ("well", "you know", "I mean") and 81 % of false starts and first copies of
  repeats. Out of domain, on AMI meetings, it wrote no fillers at all and 2 immediate repeats where Ultra wrote 86
  and 45.
- **The app's "Remove filler words" is much narrower.** On the same clips it removes 79–83 % of filled pauses (it has
  no "oh") and nothing else: no "you know", no false starts, no repeats. It is a word list (`TextProcConfig.
  DEFAULT_FILLER_WORDS`: um, uh, er, hmm and spellings), applied after any engine.
- **It costs some real words.** Clean drops 1.2 % of the words DisfluencySpeech's cleaned transcript keeps, against
  0.5–0.6 % for Ultra, Plus and Fluid: 51 words in 250 clips that Ultra kept. Most are abandoned fragments the annotation
  counts as content ("that", "so", "just"); a few are real ("they", "is", and a meant repeat: "very very important"
  became "very important").
- **On fluent read speech it is less accurate than Ultra**, by as much as Bark 3.0 Plus, its verbatim twin:
  LibriSpeech clean +0.61, other +1.14, FLEURS-en +2.15 points, all significant; against Plus, no difference.
  (#107 found our int8 export costs the Bark family more than Ultra on FLEURS.) Fluid Speech Mini is the more
  accurate English model; Clean is the one that writes tidy text.

## Disfluency removal (DisfluencySpeech test split)

DisfluencySpeech (`amaai-lab/DisfluencySpeech` at `b7da294f`, Apache-2.0, no account; Wang & Herremans 2024): one
voice actor re-performing Switchboard telephone utterances in studio quality, with Switchboard's disfluency
annotation. The 250 test clips hold 151 filled pauses (`{F}`: uh 113, oh 20, um 17, huh 1), 206 discourse markers and 40
editing terms (`{D}`, `{E}`), 277 reparandum words (`[ … + ]`: false starts and the first copy of repeats) and 4816
other words. `python -m asrbench.disfluency score` aligns each output with the annotated words:

| Engine | WER vs verbatim (A) | WER vs cleaned (C) | Fillers dropped | Discourse/editing dropped | False starts, repeats dropped | Other words dropped |
|---|---|---|---|---|---|---|
| Parakeet Ultra | 3.99 | 17.04 | 3 % | 0 % | 3 % | 0.6 % |
| Parakeet Ultra + Remove filler words | 6.19 | 14.60 | 80 % | 0 % | 5 % | 0.7 % |
| Fluid Speech Mini (int8c) | 3.48 | 16.50 | 5 % | 0 % | 3 % | 0.6 % |
| Fluid Speech Mini + Remove filler words | 5.65 | 14.16 | 79 % | 0 % | 5 % | 0.7 % |
| Bark 3.0 Plus (verbatim) | 4.35 | 17.71 | 1 % | 0 % | 3 % | 0.5 % |
| Bark 3.0 Plus + Remove filler words | 6.65 | 15.05 | 83 % | 0 % | 5 % | 0.6 % |
| **Bark 3.0 Clean** | 14.25 | **4.87** | **99 %** | **94 %** | **81 %** | 1.2 % |
| Bark 3.0 Clean + Remove filler words | 14.32 | 4.95 | 99 % | 94 % | 81 % | 1.3 % |

WER here uses simple normalisation (lower case, punctuation dropped; number formats count), not Whisper's
normaliser, which deletes fillers itself. Where deleting a disfluency and misreading a neighbouring content word
tie, the alignment counts the disfluency as dropped and the content word as misread. Transcript C drops fillers, discourse markers and false starts but keeps
the repaired words, so it is what a cleanup model should write. Clean's card reports 4.08 % against cleaned
transcripts.

**In-domain caveat.** Bark 2.0's card called its DisfluencySpeech result "task-adapted", so Conway has trained on
this dataset's train split before; Clean may have too. The test split shares its one speaker and its style, so
Clean's numbers here are likely optimistic. The AMI check below is out of domain.

Example (clip 3): the annotation `{D Well,} what about, {F uh,} papyrus, {D you know,} made out of [ bam-, + {D you
know,} bamboo ] stuff, [ from the -- + -- from the -- ] banks of the Nile`. Fluid wrote "Well, what about, uh,
peppers, you know, made out of bam, you know, bamboo stuff from the from the banks of the Nile?"; Clean wrote "what
about, pepperice, made out of bamboo stuff from the banks of the now." (decoded on the Pixel 6a by the test build).

## Out of domain: AMI meetings

AMI's references keep fillers and repeats (`ami-ihm`: 110 fillers and 42 immediate repeats in 200 turns;
`ami-long`, turns of 8 s or more: 282 and 75). `python -m asrbench.disfluency fillers` counts what each engine
wrote, and WER with the fillers taken out of both sides (removed repeats and false starts still count as errors,
since the references keep them):

| Set | Engine | Fillers written | Repeats written | WER without fillers |
|---|---|---|---|---|
| ami-ihm | Parakeet Ultra | 86 | 45 | 10.91 |
| ami-ihm | Fluid Speech Mini (int8c) | 96 | 40 | 9.46 |
| ami-ihm | Bark 3.0 Plus | 109 | 45 | 9.61 |
| ami-ihm | **Bark 3.0 Clean** | **0** | **2** | 14.79 |
| ami-long | Parakeet Ultra | 185 | 73 | 9.02 |
| ami-long | Fluid Speech Mini (int8c) | 247 | 77 | 8.68 |
| ami-long | **Bark 3.0 Clean** | **0** | **9** | 12.48 |

Clean's cleanup carries over to other speakers and real meetings. Its extra 3.5–4 points are an upper bound on
what it costs there: removed repeats and false starts count against it, and AMI isn't annotated well enough to
separate them from wrongly dropped words.

## Fluent speech

Paired against Ultra and against Plus on the same 200 utterances each (`python -m asrbench.paired`, Whisper's
normaliser, 95 % bootstrap intervals):

| Set | Ultra | Plus | Clean | Clean − Ultra | Clean − Plus |
|---|---|---|---|---|---|
| LibriSpeech clean | 1.43 | 1.94 | 2.04 | **+0.61** (+0.20 … +1.04) | +0.10 (−0.12 … +0.37) |
| LibriSpeech other | 4.61 | 5.72 | 5.75 | **+1.14** (+0.46 … +1.85) | +0.03 (−0.54 … +0.56) |
| FLEURS-en | 6.88 | 9.33 | 9.03 | **+2.15** (+1.50 … +2.91) | −0.29 (−0.78 … +0.20) |

## Conversion

`tools/bark/convert.py --model clean` (Clean's own `bark_loader.py`, format `bark-levels-v3`, sha256 `97ee639c…`):
all 651 learned weights come from Clean; NeMo's v3 graph and tokenizer; encoder QUInt8, decoder QInt8, joiner
QInt8 per channel. In int8 sherpa-onnx it is Ultra's size: 671 MB of files (`encoder.int8.onnx` `607c3b3d…`), 887 MB
of its own memory for one utterance on the Pixel 6a test. Plus was re-converted the same way for the DisfluencySpeech
run (`encoder.int8.onnx` `3c4fec60…`).

## Reproduce

```sh
VENV=$SCRATCH/venv-nemo tools/parakeet-ultra/setup.sh
uv pip install --target $SCRATCH/pylib --no-deps -p $SCRATCH/venv-nemo/bin/python constriction==0.5.0
for m in clean plus; do $SCRATCH/venv-nemo/bin/python tools/bark/convert.py --work $SCRATCH/bark --model $m --pylib $SCRATCH/pylib; done
cd $WORK/harness   # tools/asr-bench
../venv/bin/python -m asrbench.disfluency prepare --work ..
for s in disfl ls-clean ls-other fleurs-en ami-ihm ami-long; do
  ../venv/bin/python -m asrbench.run --work .. --results R --engine bark-3-0-plus --model-dir $SCRATCH/bark/out-clean --variant clean $s
done
../venv/bin/python -m asrbench.run --work .. --results R --engine bark-3-0-plus --model-dir $SCRATCH/bark/out-plus --variant plus disfl
../venv/bin/python -m asrbench.run --work .. --results R --engine parakeet-ultra disfl     # and fluid-speech-mini --variant int8c
../venv/bin/python -m asrbench.disfluency score --work .. --results R parakeet-ultra bark-3-0-plus@plus bark-3-0-plus@clean fluid-speech-mini@int8c
../venv/bin/python -m asrbench.disfluency fillers --work .. --results R --set ami-ihm parakeet-ultra bark-3-0-plus@clean
../venv/bin/python -m asrbench.paired --work .. --results R --engine bark-3-0-plus --base "" --base-engine parakeet-ultra --variants @clean ls-clean ls-other fleurs-en
```

#110 ran these in #107's results directory (`results-107`), so Ultra's, Plus's and Fluid's other sets are #107's
runs.
