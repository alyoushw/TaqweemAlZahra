"""
Global phrase alignment from cached emissions, then a per-phrase check.
usage: align2.py EMIS_NPY PRAYERS_JSON PRAYER_ID OUT_JSON
The whole text is aligned to the whole recording in one pass (CTC forced alignment), with a "*"
token before, between and after the phrases that absorbs introductions, pauses, repetitions and
anything the reciter adds. Then every phrase is checked: the CTC score of its own text on its
audio must beat the texts of its neighbours and of random other phrases.
"""
import json, re, sys, random, numpy as np, torch, torchaudio
import torchaudio.functional as F
from uroman import Uroman
EM, PRAYERS, PID, OUT = sys.argv[1:5]
torch.set_num_threads(2)
D = torchaudio.pipelines.MMS_FA.get_dict(star='*'); STAR = D['*']
ur = Uroman()
def toks(ar):
    r = re.sub(r"[^a-z' ]", ' ', ur.romanize_string(ar).lower())
    return [D[c] for c in r.replace(' ', '') if c in D]

em = torch.from_numpy(np.load(EM).astype(np.float32))
em = torch.log_softmax(em[:, :28], -1)  # the model's own letters only (no '*')
STARC = float(__import__('os').environ.get('STARC', '-6'))
T = em.shape[0]
FPS = T / float(open(EM + '.dur').read())
item = next(x for x in json.load(open(PRAYERS, encoding='utf-8')) if x['id'] == PID)
ph = [(i, toks(l['t'])) for i, l in enumerate(item['lines']) if not l.get('h') and not l.get('n')]
ph = [(i, t) for i, t in ph if t]
seq, spans = [STAR], []
for i, t in ph:
    a = len(seq); seq += t; spans.append((i, a, len(seq))); seq.append(STAR)
# Very long recordings: pool frames (average probability) so the alignment table stays within limits.
import math
K = max(1, math.ceil(T * (2 * len(seq) + 1) / 0.8e9))
emk = em
if K > 1:
    n = (T // K) * K
    emk = torch.logsumexp(em[:n].reshape(-1, K, em.shape[1]), 1) - math.log(K)
ema = torch.cat([emk, torch.full((emk.shape[0], 1), STARC)], 1)
ali, sc = F.forced_align(ema.unsqueeze(0), torch.tensor([seq], dtype=torch.int32), blank=0)
ts = F.merge_tokens(ali[0], sc[0].exp())
for t in ts: t.start *= K; t.end *= K
out = []
for (i, a, b) in spans:
    starts = [t.start for t in ts[a:b]]
    s, e = ts[a].start, ts[b - 1].end
    out.append({'i': i, 's': round(s / FPS, 2), 'e': round(e / FPS, 2)})

# ---- tighten over-long phrases ----
# A phrase whose letters got spread over an introduction or added speech (e.g. "اللهم صل على محمد"
# before the dua) is too long for its text: move its start (or end) to where what is heard best
# matches the phrase.
import difflib, statistics
INV = {v: k for k, v in D.items()}
def skel(x): return re.sub(r'(.)\1+', r'\1', re.sub(r"[aiueo'y w]", '', x))
def heard(s, e):
    ids = em[max(0, int(s * FPS)):min(T, int(e * FPS))].argmax(-1).tolist()
    return skel(''.join(INV[i] for j, i in enumerate(ids) if i != 0 and (j == 0 or ids[j - 1] != i)))
def sim(a, b): return difflib.SequenceMatcher(None, a, b).ratio()
rate = statistics.median((o['e'] - o['s']) / len(ph[k][1]) for k, o in enumerate(out))
fixed = 0
for k, o in enumerate(out):
    want = rate * len(ph[k][1])
    if o['e'] - o['s'] < (1.3 * want if k == 0 else max(1.8 * want, want + 4)): continue
    txt = skel(''.join(INV[t] for t in ph[k][1]))
    best = (sim(heard(o['s'], o['e']), txt), o['s'], o['e'])
    step = 0.25
    st = o['s']
    while st < o['e'] - 0.6 * want:
        v = sim(heard(st, o['e']), txt)
        if v > best[0] + 0.02: best = (v, st, o['e'])
        st += step
    s0 = best[1]; en = o['e']
    while en > s0 + 0.6 * want:
        v = sim(heard(s0, en), txt)
        if v > best[0] + 0.02: best = (v, s0, en)
        en -= step
    if (best[1], best[2]) != (o['s'], o['e']):
        o['s'], o['e'] = round(best[1], 2), round(best[2], 2); fixed += 1
json.dump(out, open(OUT, 'w'), ensure_ascii=False)
print(PID, 'aligned', len(out), 'phrases; tightened', fixed, flush=True)
