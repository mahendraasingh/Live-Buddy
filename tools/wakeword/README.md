# Orbit's wake word model

How `app/src/main/assets/wake/orbit.onnx` (the "fast ear" for *Orbit*, *Orby* and *Or-bee*) was
made. It uses the [openWakeWord](https://github.com/dscripka/openWakeWord) method: a frozen,
general-purpose speech embedding model, plus a tiny classifier trained only on synthetic speech.

```mermaid
flowchart LR
    A[Piper TTS<br/>800 voices] -->|"Orbit", "Hey Orby"…| P[positive clips]
    A -->|"orange", "Robbie", "a bit"…| N[sound-alike clips]
    P & N --> X[room echo + background noise]
    X --> F[openWakeWord features<br/>16 × 96 per 1.28 s]
    H[openWakeWord's public<br/>negative features] --> T
    F --> T[train a small network]
    T --> O[orbit.onnx]
```

On the phone (`OrbitEar.kt`), every 80 ms:
sound → `melspectrogram.onnx` → `embedding_model.onnx` → `orbit.onnx` → a score from 0 to 1.
Above 0.5 it wakes; above 0.15 the music drops and the eyes perk up.

## Steps

Needs Python 3, about 25 GB of disk and a few hours of CPU (no GPU needed).

```sh
python -m venv venv
venv/bin/pip install --index-url https://download.pytorch.org/whl/cpu torch
venv/bin/pip install --no-deps openwakeword==0.6.0 piper-tts==1.3.0
venv/bin/pip install onnxruntime onnx scipy soundfile tqdm requests pyarrow
```

Downloads (into `data/`, `voices/`, `oww/`):

| What | From |
|---|---|
| Piper voice `en_US-libritts_r-medium.onnx` + `.json` | huggingface.co/rhasspy/piper-voices |
| `melspectrogram.onnx`, `embedding_model.onnx` | openWakeWord GitHub release v0.5.1 |
| `validation_set_features.npy` and the start of `openwakeword_features_ACAV100M_2000_hrs_16bit.npy` (first ~1M windows) | huggingface.co/datasets/davidscripka/openwakeword_features |
| Room impulse responses (`data/rir/*.wav`) | huggingface.co/datasets/davidscripka/MIT_environmental_impulse_responses |
| Background audio: one AudioSet shard, decoded to `data/noise16k.npy` | huggingface.co/datasets/agkphysics/AudioSet |

Then:

```sh
# Clips: training voices 0-799, test voices 800-903 (never heard in training)
venv/bin/python gen.py pos.txt clips/posA.npz 5000 1 0 800
venv/bin/python gen.py pos.txt clips/posB.npz 5000 2 0 800
venv/bin/python gen.py neg.txt clips/negA.npz 6000 4 0 904
venv/bin/python gen.py neg.txt clips/negB.npz 6000 5 0 904
venv/bin/python gen.py pos.txt clips/posTest.npz 1200 3 800 904
venv/bin/python gen.py neg.txt clips/negTest.npz 1200 6 800 904
# Features (3 noisy copies of each name, 2 of each sound-alike)
venv/bin/python feat.py clips/posA.npz feats/posA.npy 3 end 11
venv/bin/python feat.py clips/posB.npz feats/posB.npy 3 end 12
venv/bin/python feat.py clips/negA.npz feats/negA.npy 2 end 13
