# Checks that OrbitEar.kt's streaming steps (mirrored here line for line) give the same scores as
# openWakeWord's own reference streaming code, and that a held-out "Orbit" wakes it in a stream.
# usage: stream_test.py <orbit.onnx>
import os, sys
import numpy as np
import onnxruntime as ort

HERE = os.path.dirname(os.path.abspath(__file__))
MODEL = sys.argv[1]
CHUNK, MEL_CONTEXT, MEL_BANDS, MEL_WINDOW, EMB, EMB_SIZE = 1280, 480, 32, 76, 16, 96


class Ear:  # mirrors OrbitEar.kt
    def __init__(self):
        o = ort.SessionOptions(); o.intra_op_num_threads = 1
        self.mel_m = ort.InferenceSession(HERE + "/oww/melspectrogram.onnx", o)
        self.emb_m = ort.InferenceSession(HERE + "/oww/embedding_model.onnx", o)
        self.wake_m = ort.InferenceSession(MODEL, o)
        self.reset()

    def reset(self):
        self.sound = np.zeros(CHUNK + MEL_CONTEXT, np.int16); self.filled = MEL_CONTEXT
        self.mel, self.emb = [], []

    def run(self, s, x, shape):
        return s.run(None, {s.get_inputs()[0].name: x.reshape(shape).astype(np.float32)})[0].ravel()

    def accept(self, pcm):
        score, i = None, 0
        while i < len(pcm):
            n = min(len(pcm) - i, len(self.sound) - self.filled)
            self.sound[self.filled:self.filled + n] = pcm[i:i + n]; self.filled += n; i += n
            if self.filled == len(self.sound):
                s = self.step()
                score = s if s is not None else score
                self.sound[:MEL_CONTEXT] = self.sound[CHUNK:]; self.filled = MEL_CONTEXT
        return score

    def step(self):
        frames = self.run(self.mel_m, self.sound.astype(np.float32), (1, -1))
        for f in range(len(frames) // MEL_BANDS):
            self.mel.append(frames[f * MEL_BANDS:(f + 1) * MEL_BANDS] / 10 + 2)
        self.mel = self.mel[-MEL_WINDOW:]
        if len(self.mel) < MEL_WINDOW: return None
        self.emb.append(self.run(self.emb_m, np.concatenate(self.mel), (1, MEL_WINDOW, MEL_BANDS, 1)))
        self.emb = self.emb[-EMB:]
        if len(self.emb) < EMB: return None
        return float(self.run(self.wake_m, np.concatenate(self.emb), (1, EMB, EMB_SIZE))[0])


# A stream: 3 s of background, then held-out "Orbit"s separated by background and other speech
rng = np.random.default_rng(7)
noise = np.load(HERE + "/data/noise16k.npy", mmap_mode="r")
pos = np.load(HERE + "/clips/posTest.npz", allow_pickle=True)["clips"]
neg = np.load(HERE + "/clips/negTest.npz", allow_pickle=True)["clips"]
parts, marks = [], []
def bg(sec):
    i = rng.integers(0, len(noise) - int(sec * 16000)); return np.array(noise[i:i + int(sec * 16000)]) * 0.05
