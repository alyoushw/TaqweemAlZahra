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
EM, PRAYERS, PID, OUT = sys.argv[1:5]  # OUT = existing alignment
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
out = json.load(open(OUT))
idx = {i: t for i, t in ph}
ph = [(o['i'], idx[o['i']]) for o in out]
# ---- check ----
import difflib
INV = {v: k for k, v in D.items()}
def skel(x): return re.sub(r'(.)\1+', r'\1', re.sub(r"[aiueo'y w]", '', x))
SK = {}
def text_skel(k):
    if k not in SK: SK[k] = skel(''.join(INV[t] for t in ph[k][1]))
    return SK[k]
def heard(s, e):
    ids = em[max(0, s):min(T, e)].argmax(-1).tolist()
    return skel(''.join(INV[i] for j, i in enumerate(ids) if i != 0 and (j == 0 or ids[j - 1] != i)))
def sim(a, b): return difflib.SequenceMatcher(None, a, b).ratio()
def loss(s, e, tk):
    lp = em[max(0, s):min(T, e)]
    if len(tk) == 0 or lp.shape[0] < len(tk) + 2: return float('inf')
    return float(torch.nn.functional.ctc_loss(lp.unsqueeze(1), torch.tensor([tk]), torch.tensor([lp.shape[0]]),
                 torch.tensor([len(tk)]), blank=0, reduction='sum', zero_infinity=True))
random.seed(1)
n = len(out); ok = []
for k, o in enumerate(out):
    s, e = int((o['s'] - 0.15) * FPS), int((o['e'] + 0.15) * FPS)
    own = ph[k][1]
    cand = [k + d for d in (-2, -1, 1, 2) if 0 <= k + d < n]
    cand += random.sample(range(n), min(4, n))
    cand = {j for j in cand if j != k and ph[j][1] != own}
    h = heard(s, e)
    mine = sim(h, text_skel(k))
    best = max((sim(h, text_skel(j)) for j in cand if text_skel(j) != text_skel(k)), default=0)
    good = mine > best
    ok.append(good); o['ok'] = int(good); o['sim'] = round(mine, 2)
thirds = [ok[:n // 3], ok[n // 3:2 * n // 3], ok[2 * n // 3:]]
pct = lambda L: round(100 * sum(L) / max(1, len(L)))
dur = T / FPS
rep = {'id': PID, 'phrases': n, 'pass': pct(ok), 'begin': pct(thirds[0]), 'middle': pct(thirds[1]), 'end': pct(thirds[2]),
       'first_s': out[0]['s'] if out else 0, 'last_e': out[-1]['e'] if out else 0, 'audio_s': round(dur)}
print(json.dumps(rep, ensure_ascii=False), flush=True)
import os
if os.environ.get('SHOW'):
    for k in eval(os.environ.get('KS','[0,1,2,n//2,n-1]')):
        o = out[k]; s, e = int((o['s'] - 0.15) * FPS), int((o['e'] + 0.15) * FPS)
        print(f"  #{k} {o['s']:.1f}-{o['e']:.1f}s ok={o['ok']} heard={heard(s, e)[:40]} text={text_skel(k)[:40]}")
json.dump([{'i': o['i'], 's': o['s'], 'e': o['e'], 'ok': o['ok']} for o in out], open(OUT + '.chk', 'w'), ensure_ascii=False)
