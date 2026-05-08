# Trains Orbit's wake word model on openWakeWord features and exports it to ONNX.
# usage: train.py <out_dir> [steps] [max_neg_weight]
import os, sys, time
import numpy as np
import torch
from torch import nn

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = sys.argv[1]; os.makedirs(OUT, exist_ok=True)
STEPS = int(sys.argv[2]) if len(sys.argv) > 2 else 20000
MAXW = float(sys.argv[3]) if len(sys.argv) > 3 else 10.0
NNEG = int(sys.argv[4]) if len(sys.argv) > 4 else 4096    # general-audio negatives per step
LR = float(sys.argv[5]) if len(sys.argv) > 5 else 5e-4
FA_MAX = 0.5  # false wakes per hour allowed for the saved model (two-in-a-row, as in the app)
torch.manual_seed(0); rng = np.random.default_rng(0)
torch.set_num_threads(4)
F = HERE + "/feats/"


def load(*names):
    return np.concatenate([np.load(F + n).astype(np.float32) for n in names])


pos = load("posA.npy", "posB.npy")
adv = load("negA.npy", "negB.npy")
noise = load("noise.npy")
pos_test = load("posTest.npy")
adv_test = load("negTest.npy")
# Held-out names as the phone hears them: 6 consecutive 80 ms steps each
pos_steps = load("posSteps.npy")
acav = np.array(np.memmap(HERE + "/data/acav_part.npy", dtype=np.float16, mode="r", offset=128).reshape(-1, 16, 96))
val = np.load(HERE + "/data/validation_set_features.npy")  # 10.7 hours, one embedding per 80 ms
all_windows = np.lib.stride_tricks.sliding_window_view(val, (16, 96))[:, 0]
# openWakeWord's validation recordings (real conversations, music, noise): the first half becomes
# extra "not Orbit" training data, the second half is kept apart to measure false wakes honestly
half = len(all_windows) // 2
real_neg = all_windows[:half - 16]
val_windows = all_windows[half:]
print("pos", pos.shape, "adv", adv.shape, "noise", noise.shape, "acav", acav.shape, "val", val_windows.shape, flush=True)


class Net(nn.Module):
    def __init__(self):
        super().__init__()
        self.layers = nn.Sequential(
            nn.Flatten(), nn.Dropout(0.1), nn.Linear(16 * 96, 128), nn.LayerNorm(128), nn.ReLU(),
            nn.Dropout(0.3), nn.Linear(128, 128), nn.LayerNorm(128), nn.ReLU(), nn.Dropout(0.3),
            nn.Linear(128, 1), nn.Sigmoid())

    def forward(self, x):
        return self.layers(x)


net = Net()
opt = torch.optim.AdamW(net.parameters(), lr=1e-3, weight_decay=1e-3)
sched = torch.optim.lr_scheduler.OneCycleLR(opt, max_lr=LR, total_steps=STEPS, pct_start=0.1)


def scores(x, bs=8192):
    net.eval(); out = []
    with torch.no_grad():
        for i in range(0, len(x), bs):
            out.append(net(torch.from_numpy(np.ascontiguousarray(x[i:i + bs], dtype=np.float32)))[:, 0].numpy())
    net.train()
    return np.concatenate(out)


def false_wakes_per_hour(s, thr):
    # Like the app: it wakes when two 80 ms steps in a row score over the threshold, then ignores
    # itself for 1.5 s (about 19 steps)
