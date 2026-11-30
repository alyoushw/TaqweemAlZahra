"""Publish one verified recording: pub1.py PID RECITER [--name N --url U --mirror M]; reads sync2/RECITER_PID.json + results.tsv"""
import json, sys, os, subprocess, argparse
S = os.environ.get('SYNC_WORK', os.path.dirname(os.path.dirname(os.path.abspath(__file__)))); R = '/home/user/TaqweemAlZahra'
ap = argparse.ArgumentParser(); ap.add_argument('pid'); ap.add_argument('reciter'); ap.add_argument('--name'); ap.add_argument('--url'); ap.add_argument('--mirror'); ap.add_argument('--force', action='store_true'); ap.add_argument('--dropruns', type=int, default=0)
a = ap.parse_args(); key = f'{a.reciter}_{a.pid}'
rep = next(json.loads(l.split('\t')[2]) for l in open(S + '/sync2/results.tsv', encoding='utf-8') if l.startswith(key + '\t') and '\tDONE\t' in l)
assert a.force or (rep['pass'] >= 90 and min(rep['begin'], rep['middle'], rep['end']) >= 80), rep
subprocess.run(['git', 'pull', '-q', '--no-rebase', 'origin', 'claude/zahra-calendar-errors-91f4b1'], cwd=R)
p = R + '/release/recitations.json'; d = json.load(open(p, encoding='utf-8'))
al = json.load(open(f'{S}/sync2/{key}.json'))
if a.dropruns:  # leave out phrases inside long runs that failed the check (better no highlight than a wrong one)
    chk = json.load(open(f'{S}/sync2/{key}.json.chk')); bad = set(); k = 0
    while k < len(chk):
        j = k
        while j < len(chk) and not chk[j]['ok']: j += 1
        if j - k >= a.dropruns: bad |= set(range(k, j))
        k = max(j, k + 1)
    al = [o for k, o in enumerate(al) if k not in bad]; print('dropped', sorted(bad))
sync = [[o['i'], o['s'], o['e']] for o in al]
L = d.setdefault(a.pid, []); e = next((x for x in L if x['reciter'] == a.reciter), None)
if e is None:
    e = {'reciter': a.reciter, 'name': a.name, 'url': a.url}; L.append(e)
if a.mirror: e['mirror'] = a.mirror
e['sync'] = sync; e['v'] = round(rep['pass'] / 100, 2)
L.sort(key=lambda x: (0 if x['sync'] else 1, 0 if x['reciter'].startswith('quraish') else 1))
json.dump(d, open(p, 'w', encoding='utf-8'), ensure_ascii=False, separators=(',', ':'))
subprocess.run(['git', 'add', 'release/recitations.json'] + (['audio'] if a.mirror else []), cwd=R, check=True)
subprocess.run(['git', 'commit', '-qm', f'Quraish {a.pid}: synced with the text ({rep["pass"]}%)\n\nCo-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>\nClaude-Session: https://claude.ai/code/session_018ysiZp69tjgbeQwrs3Sv8T'], cwd=R, check=True)
for i in range(4):
    if subprocess.run(['git', 'push', '-q', 'origin', 'claude/zahra-calendar-errors-91f4b1'], cwd=R).returncode == 0: break
    __import__('time').sleep(4 * (i + 1))
print('published', key, rep['pass'], len(sync), subprocess.run(['git', 'rev-parse', '--short', 'HEAD'], cwd=R, capture_output=True, text=True).stdout.strip())
