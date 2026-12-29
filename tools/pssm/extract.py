"""PSSM XMI + spec text -> neutral JSON. Structure comes from the XMI, events and traces from clause 9.3."""
import sys,re,json
import xml.etree.ElementTree as ET
X='{http://www.omg.org/spec/XMI/20131001}'
root=ET.parse(sys.argv[1]).getroot(); txt=open(sys.argv[2]).read()
par={c:p for p in root.iter() for c in p}
byid={e.get(X+'id'):e for e in root.iter() if e.get(X+'id')}
T=lambda e:(e.get(X+'type') or '').replace('uml:','')
lits={e.get('value') for e in root.iter() if T(e)=='LiteralString' and e.get('value')}
OK={'InitialNode','ActivityFinalNode','ReadSelfAction','ForkNode','CallOperationAction','ValueSpecificationAction','ReadStructuralFeatureAction','SendSignalAction'}
def beh(e,why):
    if e is None: return []
    ks={T(n) for n in e.iter() if n.tag=='node'}
    tr=[n.find('value').get('value') for n in e.iter() if T(n)=='ValueSpecificationAction' and n.find('value') is not None and T(n.find('value'))=='LiteralString']
    if ks-OK: why.add(e.tag+' uses '+','.join(sorted(ks-OK)))
    if len(tr)>1: why.add(e.tag+' has several trace calls')
    return tr
def ev(t,why):
    x=byid.get(t.get('event') or '')
    if x is None or T(x)!='SignalEvent': why.add('trigger is not a signal'); return '?'
    s=byid[x.get('signal')]
    if s.findall('ownedAttribute'): why.add('signal carries data: '+s.get('name'))
    return s.get('name')
def region(r,path,why):
    vs=[];ts=[]
    for v in r.findall('subvertex'): vs.append(vertex(v,path,why))
    for t in r.findall('transition'):
        g=None
        if t.get('guard'):
            sp=byid[t.get('guard')].find('specification')
            if sp is not None and T(sp)=='LiteralBoolean': g=sp.get('value')=='true'
            elif sp is not None and T(sp)=='LiteralString' and sp.get('value')=='else': g='else'
            else:
                g='?'; why.add('computed guard')
        ts.append(dict(name=t.get('name') or '',src=t.get('source'),tgt=t.get('target'),kind=t.get('kind') or 'external',
            events=[ev(x,why) for x in t.findall('trigger')],effect=beh(t.find('effect'),why),guard=g))
    return dict(vertices=vs,transitions=ts)
def vertex(v,path,why):
    k={'State':'state','FinalState':'final','Pseudostate':v.get('kind') or 'initial'}[T(v)]
    if v.get('submachine'): why.add('submachine reference')
    return dict(id=v.get(X+'id'),name=v.get('name') or k,kind=k,entry=beh(v.find('entry'),why),exit=beh(v.find('exit'),why),do=beh(v.find('doActivity'),why),
        defers=[ev(x,why) for x in v.findall('deferrableTrigger')],points=[vertex(c,path,why) for c in v.findall('connectionPoint')],
        regions=[region(r,path,why) for r in v.findall('region')])
# spec text, one block per test
start=txt.index('\n9.3.2 Behavior');
start=[m.start() for m in re.finditer(r'\n9\.3\.2 Behavior',txt)][-1]
body=re.sub(r'\n@@P \d+\n','\n',txt[start:txt.rindex('\n9.4 Test Coverage')])
heads=list(re.finditer(r'(?m)^9\.3\.\d+\.\d+ (.*?)\s*$',body)); spec={}
norm=lambda s:re.sub(r'[^a-z0-9]','',s.lower())
for i,h in enumerate(heads):
    b=body[h.end():heads[i+1].start() if i+1<len(heads) else len(body)]
    q=re.search(r'Received event occurrence\(?s?\)?(.*?)(?:Generated trace|Note\.)',b,re.S)
    evs=re.findall(r'(?m)^\s*(?:•|\d+\.)\s*(\w+)',q.group(1)) if q else []
    flat=re.sub(r'\s+','',b);
    tr=sorted({l for l in lits if '(' in l and ('::' in l) and re.search(r'(?<![:\)\w.])'+re.escape(re.sub(r'\s+','',l))+r'(?!::|\w)',re.sub(r'\s*\n\s*','\n',b).replace('\n',''))})
    spec[norm(h.group(1))]=dict(title=h.group(1),events=evs,raw=b)
def traces(b):
    out=[]; ls=b.split('\n'); i=0
    while i<len(ls):
        m=re.match(r'^\s*(?:•|\d+\.)\s*((?:[ST][\w.]*|\w+)\((?:entry|exit|effect|doActivity\w*)\).*|T\d.*::.*)$',ls[i])
        if m:
            s=m.group(1).strip();
            while i+1<len(ls) and (s.endswith('::') or re.match(r'^\s*(::|\(|[\w.]*\)?::)',ls[i+1])): i+=1; s+=ls[i].strip()
            s=re.sub(r'\s+','',s).rstrip('.'); out.append(s)
        i+=1
    return list(dict.fromkeys(out))

# expected traces: literals that follow each SemanticTest creation in the suite activities
def top(e):
    n=None
    while e is not None:
        m=re.match(r'(\d+):',e.get('name') or '')
        if m: n=int(m.group(1))
        if e.get('name')=='Body': return n,par[e].get('name')
        e=par.get(e)
    return None,None
import collections
stm=collections.defaultdict(list)
for e in root.iter():
    if T(e)=='LiteralString' or T(e)=='CreateObjectAction':
        n,a=top(e)
        if a and a.endswith('Tests') and n:
            v=e.get('value') if T(e)=='LiteralString' else '@'+(byid[e.get('classifier')].get('name') or '')
            if v: stm[a].append((n,v))
exp=collections.defaultdict(list)
key=lambda n:norm(re.sub(r'(Semantic)?Test(er)?','',n.replace('$behavior$1','')))
for a,l in stm.items():
    cur=None
    for n,v in sorted(set(l),key=lambda x:(x[0],not x[1].startswith('@'))):
        if v.startswith('@'): cur=key(v[1:])
        else: exp[cur].append(v)
spec={norm(v['title'].replace('Test','')):v for v in spec.values()}
out=open(sys.argv[3],'w'); stats=collections.Counter(); rows=[]
for sm in root.iter():
    if T(sm)!='StateMachine': continue
    nm=par[sm].get('name') or ''; k=key(nm); why=set()
    if k not in spec or k not in exp: rows.append((nm,'no spec section or trace')); continue
    sp=spec[k]; rs=[region(r,'',why) for r in sm.findall('region')]
    if sm.findall('connectionPoint'): why.add('machine connection point')
    if 'redefinition' in k: why.add('redefinition')
    if not sp['events'] : why.add('events not parsed')
    if why: rows.append((sp['title'],'; '.join(sorted(why)))); continue
    ids={}; used=collections.Counter(); W=lambda *a: out.write('\t'.join('' if x is None else str(x) for x in a)+'\n')
    lines=[]
    def nid(v):
        used[v['name']]+=1; ids[v['id']]=v['name']+('' if used[v['name']]==1 else '~%d'%used[v['name']])
    def walk(rs,parent):
        for i,r in enumerate(rs):
            for v in r['vertices']:
                nid(v); lines.append(('V',ids[v['id']],parent,i,v['kind'],','.join(v['defers']),'|'.join(v['entry']),'|'.join(v['exit']),'|'.join(v['do'])))
                for c in v['points']: nid(c); lines.append(('V',ids[c['id']],ids[v['id']],0,c['kind'],'','','',''))
                walk(v['regions'],ids[v['id']])
    walk(rs,'')
    def tr(rs):
        for r in rs:
            for t in r['transitions']: lines.append(('T',ids[t['src']],ids[t['tgt']],t['kind'],','.join(t['events']),'|'.join(t['effect']),t['guard']))
            for v in r['vertices']: tr(v['regions'])
    tr(rs)
    W('TEST',sp['title']); W('EVENTS',','.join(sp['events'])); [W('EXPECT',e) for e in exp[k]]; [W(*l) for l in lines]; stats['ok']+=1
out.close(); print(dict(stats)); [print('SKIP',*r,sep=' | ') for r in rows]
