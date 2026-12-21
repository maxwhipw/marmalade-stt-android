"""Long dictation clips (#152): LibriSpeech test-clean utterances in a seeded random order with
natural pauses (85 % 1.5-3 s, which end an utterance; 15 % 0.4-0.7 s, which don't), over a
-66 dBFS noise floor, as 16 kHz mono PCM16. The 2 and 5 min clips are prefixes of the 10 min one,
which starts with the longest of its first 80 utterances (so every length sees a ~26 s one).

    python3 make_clips.py <LibriSpeech/test-clean dir> <out dir>    # needs ffmpeg
"""
import array, glob, os, random, subprocess, sys, wave

root, out = sys.argv[1], sys.argv[2]
rng = random.Random(152)
files = sorted(glob.glob(f"{root}/*/*/*.flac"))
rng.shuffle(files)


def pcm(path):
    raw = subprocess.run(["ffmpeg", "-v", "quiet", "-i", path, "-f", "s16le", "-ac", "1", "-ar", "16000", "-"],
                         check=True, capture_output=True).stdout
    return array.array("h", raw)


def gap(seconds):
    return array.array("h", (rng.randint(-16, 16) for _ in range(int(seconds * 16000))))


longest = max(files[:80], key=os.path.getsize)
order = [longest] + [f for f in files if f != longest]
audio = gap(1.0)
rows = []
for f in order:
    if len(audio) >= 600 * 16000:
        break
    a = pcm(f)
    start = len(audio)
    audio += a
    rows.append((start / 16000, len(audio) / 16000, os.path.basename(f)[:-5]))
    audio += gap(rng.uniform(0.4, 0.7) if rng.random() < 0.15 else rng.uniform(1.5, 3.0))
os.makedirs(out, exist_ok=True)
for minutes in (2, 5, 10):
    with wave.open(f"{out}/long{minutes}.wav", "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(16000)
        w.writeframes(audio[:minutes * 60 * 16000].tobytes())
with open(f"{out}/long10.tsv", "w") as t:
    for r in rows:
        t.write("%.2f\t%.2f\t%s\n" % r)
print(len(rows), "utterances; longest %.1f s" % max(e - s for s, e, _ in rows))
