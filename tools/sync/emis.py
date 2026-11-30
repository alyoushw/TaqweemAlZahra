"""Compute (and cache) MMS_FA log-probabilities for a recording. usage: emis.py AUDIO OUT_NPY"""
import sys, subprocess, numpy as np, torch, torchaudio, time
AUDIO, OUT = sys.argv[1:3]
torch.set_num_threads(int(sys.argv[3]) if len(sys.argv) > 3 else 4)
b = torchaudio.pipelines.MMS_FA
model = b.get_model(with_star=True).eval()
SR = b.sample_rate
raw = subprocess.run(['ffmpeg', '-v', 'error', '-i', AUDIO, '-ac', '1', '-ar', str(SR), '-f', 'f32le', '-'], check=True, capture_output=True).stdout
wav = torch.from_numpy(np.frombuffer(raw, dtype=np.float32).copy()).unsqueeze(0)
n = wav.shape[1]; t = time.time()
chunk, ctx = 30 * SR, 1 * SR
outs = []
with torch.inference_mode():
    for st in range(0, n, chunk):
        a, e = max(0, st - ctx), min(n, st + chunk + ctx)
        em, _ = model(wav[:, a:e]); em = em[0]
        fps = em.shape[0] / ((e - a) / SR)
        lo = int(round((st - a) / SR * fps)); hi = lo + int(round(min(chunk, n - st) / SR * fps))
        outs.append(torch.log_softmax(em[lo:hi], -1))
em = torch.cat(outs).numpy().astype(np.float16)
np.save(OUT, em); open(OUT + '.dur', 'w').write(str(n / SR))
print(f'{AUDIO}: {n/SR:.0f}s audio, {em.shape[0]} frames, {time.time()-t:.0f}s compute', flush=True)
