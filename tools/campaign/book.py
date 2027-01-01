"""Authoring helpers and deterministic FTB Quests 2101.1.42 output.

Each node has a permanent key, independent of its chapter index, coordinates
and translations. IDs are 16-digit positive longs. Moving or retitling a node
does not reset a save. New task/reward entries are keyed by item, not quantity.
"""
from dataclasses import dataclass,field
from hashlib import blake2b,sha256
from pathlib import Path
from collections import Counter
from math import dist
import json
import re

ROOT = Path(__file__).resolve().parents[2]
DEST = ROOT / 'pack/config/ftbquests/quests'
LOCAL = Path(__file__).resolve().parent / 'out'
LEGACY_DIGEST = '9b7fefbf25b083ab6ff07a408b98f444c1266717ed5160799f52c2f987a2212d'
# Same archived chapters with only the 17 goal labels' text_inset changed from 18 to 5.
LEGACY_GOAL_DIGEST = '3776153a9abc998834172e1df1882328aeb5690d361bc8ab1ab126c375319bd8'
# 1.1.1 edits thirteen zh_cn quest_desc entries for the updated controls and recipes only.
# 1.1.1-r2 changes only shelter, scanner, drill, direction and servo descriptions.
# 1.1.1-r3 updates the shelter and servo descriptions for the larger inventories.
# 1.2 adds research, materials storage and building guidance to 65 existing descriptions.
# 1.2.0-beta.2 clarifies machine handedness, hotkeys and the alignment preview.
# 1.2.3 explains the crafting terminal, shared stock and chunk claim limits.
# 1.2.4 rewrites the whole book in plain Chinese, drops 27 redundant optional quests and adds
# the trial bench, M0, M1 and D01-D15 as quests of their own. IDs of kept quests are unchanged.
REWRITE_DIGEST = '1b966465ba662cba8b34ff88e265cd91f1747aed784c6133a5b3179985fdf77f'
# 1.2.6 updates control, storage and upload instructions. Keep every prior quest and reward ID.
CONTROLS_126_DIGEST = 'a41d8e833c822df688ca8310e60284d2ab9b099fd81776b09d5466dec4d640e2'
TERMINAL_TEXT_DIGEST = 'dae20c359cd89791631b5f2b3fbed4fe45e45c513d8a4edeccc55f2ef731d10b'
MIRROR_TEXT_DIGEST = 'c0896a3f4c766a00a507c0faf361c26f7cb112867e196318c1b9448568b71f6b'
RESEARCH_TEXT_DIGEST = '8cb4ec2d43ba372e443010e5bb4ae096aab5b49950c59291cfb5978bb7fb939b'
CAPACITY_TEXT_DIGEST = '20d9c830af12d9ebdf6a0b7bca697a71f446bb09b6b637519ca84e938d750afb'
FREIGHT_TEXT_DIGEST = 'ebb0f7f372dc42295d97eb43137c008beca64f9e58787a1b6eee5cc49903e8df'
MAINTENANCE_DIGEST = '5ac15779fa86e60221a522513fec8625d89193bfdc29e4e8731ff1e2fd1f482c'
LEGACY_COUNTS = (253,308,332,222)
SKY_COUNTS = (269,324,348,222)
SKY_CHAPTER = 'chapters/sky.snbt'
NS = {'m':'minecraft', 'b':'framedblocks', 's':'storagedrawers', 'q':'ftbquests'}
IDENT = re.compile(r'[a-z0-9_.-]+:[a-z0-9_./-]+')
BLUE = '#185362'
COPPER = '#995122'
SLATE = '#294452'
SEA = '#186953'
# Arc over the three optional tallies. Players who routed parts directly into
# a drydock can reach launch without recreating consumed hulls for detection.
ARCS={('dock','launch_list'):[-5.0,-3.28,1.8,-3.28]}

def key(symbol):
    prefix,colon,path = symbol.partition(':')
    if not colon: prefix,path = 'frontier',symbol
    name = f'{NS.get(prefix,prefix)}:{path}'
    assert IDENT.fullmatch(name), name
    return name

def unit(symbol):
    item,_,count = symbol.partition('*')
    return key(item), int(count or 1)

def code(symbol):
    return f'{int.from_bytes(blake2b(("frontier/"+symbol).encode(),digest_size=8).digest(),"big") & ((1<<63)-1):016X}'

def qid(name):
    return code('quest/' + name)

def cid(name):
    return code('chapter/' + name)

def icon(item):
    return {'id':key(item)}

def text(s):
    return json.dumps(s,ensure_ascii=False)

def snbt(v,level=0):
    """Preserve FTB-specific floating point types and multiline list syntax."""
    pad, child = '\t'*level, '\t'*(level+1)
    if isinstance(v,dict):
        if not v: return '{}'
        if list(v) == ['id']: return '{ id: ' + text(v['id']) + ' }'
        body = []
        for k,z in v.items():
            label = k if re.fullmatch(r'[a-zA-Z0-9_.+-]+',k) else text(k)
            body.append(child + label + ': ' + snbt(z,level+1))
        return '{\n'+'\n'.join(body)+'\n'+pad+'}'
    if isinstance(v,list):
        if not v: return '[]'
        if all(isinstance(s,str) for s in v) and sum(map(len,v)) < 95:
            return '['+', '.join(map(text,v))+']'
        return '[\n'+'\n'.join(child+snbt(z,level+1) for z in v)+'\n'+pad+']'
    if isinstance(v,float): return f'{round(v,3)}d'
    return text(v)

def save(dest,data):
    payload=(snbt(data)+'\n').encode('utf8')
    if not dest.is_file() or dest.read_bytes()!=payload:
        dest.parent.mkdir(parents=True,exist_ok=True)
        dest.write_bytes(payload)

def book_counts(tree):
    rows=[q for name,p in tree.items() if name.startswith('chapters/') for q in p['quests']]
    rewards=[r for q in rows for r in q['rewards']]
    return (len(rows),sum(len(q['tasks']) for q in rows),len(rewards),
            sum(1 if r['team_reward'] else 2 for r in rewards if r['type']=='item'))

def signature(tree):
    """Same ordering and byte encoding as verify.quest_digest, without writing a file."""
    h=sha256()
    for name,page in sorted(tree.items()):
        h.update(('config/ftbquests/quests/'+name+'\0').encode('utf8'))
        h.update(sha256((snbt(page)+'\n').encode('utf8')).digest())
    return h.hexdigest()

def check_book(tree):
    # A saved world's old task IDs, coordinates, text, links, reward flags and
    # dependencies must all survive. Verify the exact old tree, not just counts.
    prior=dict(tree)
    if SKY_CHAPTER in prior:
        extra=prior.pop(SKY_CHAPTER)
        lang='lang/zh_cn.snbt'
        names=list(prior[lang])
        boundary=names.index('chapter.'+extra['id']+'.title')
        prior[lang]={k:prior[lang][k] for k in names[:boundary]}
        assert extra['order_index']==17 and len(extra['quests'])==16
        milestones={qid(k) for k in ('sky_spire','sky_orbit','sky_crown','sky_medal')}
        assert milestones<={n['id'] for n in extra['quests']}
        for task in extra['quests']:
            prefix='quest.'+task['id']+'.'
            label='终局里程碑' if task['id'] in milestones else '终局'
            assert tree[lang][prefix+'quest_subtitle']==label+'  ·  天穹枢纽'
        assert book_counts(tree)==SKY_COUNTS
    assert sum(name.startswith('chapters/') for name in prior)==17 and book_counts(prior)==LEGACY_COUNTS
    assert signature(prior) in (LEGACY_DIGEST, LEGACY_GOAL_DIGEST, MAINTENANCE_DIGEST, FREIGHT_TEXT_DIGEST, CAPACITY_TEXT_DIGEST, RESEARCH_TEXT_DIGEST, MIRROR_TEXT_DIGEST, TERMINAL_TEXT_DIGEST, REWRITE_DIGEST, CONTROLS_126_DIGEST),'A pre-existing chapter or translation changed'
    return book_counts(tree)

@dataclass
class Node:
    name:str
    x:float
    y:float
    title:str
    target:str
    dependencies:list[str]
    reward:str
    desc:list[str]
    icon:str
    kind:str
    optional:bool

@dataclass
class Page:
    name:str
    title:str
    goal:str
    icon:str
    anchor:str
    quests:list[Node]=field(default_factory=list)

pages:list[Page] = []
index:dict[str,Node] = {}
parents:dict[str,Page] = {}

def chapter(name,title,goal,item,anchor):
    assert name not in (p.name for p in pages)
    pages.append(Page(name,title,goal,item,anchor))

def q(name,x,y,title,target,deps,reward,desc,*,image='',opt=False,gate=False):
    """m: vanilla, s: storage, b: frames, q: FTB, bare: Frontier.
    '?': acknowledge, '@': interact with a placed block, '^': look at a block,
    '%': enter a dimension, '!': submit and consume, otherwise retain an item.
    """
    assert name not in index, name
    assert 0 <= x <= 6 and -1.5 <= y <= 1.5, (name,x,y)
    assert target and desc.strip() and len(title) <= 17, name
    kind = 'gate' if gate else 'extra' if opt else 'route'
    if target.startswith('!'): kind = 'ship'
    if target.startswith('?') and not gate: kind = 'note'
    first = target.split()[0].lstrip('!^@#').split('*')[0]
    image = image or first
    key(image)
    node = Node(name,x,y,title,target,deps.split(),reward,desc.split('|'),image,kind,opt)
    pages[-1].quests.append(node)
    index[name] = node
    parents[name] = pages[-1]

def task(node,symbol,translations):
    obj = {'id':code(f'task/{node.name}/'+symbol.partition('*')[0]), 'disable_toast':True}
    if symbol == '?':
        obj.update(type='checkmark')
        translations[f"task.{obj['id']}.title"]='读完后点此确认'
    elif symbol.startswith('@'):
        obj.update(type='interaction',interaction_type='block',to_interact=key(symbol[1:]))
        translations[f"task.{obj['id']}.title"]='右击已放置的方块'
    elif symbol.startswith('^'):
        obj.update(type='observation',observation_type='block',to_observe=key(symbol[1:]),timer=10)
        translations[f"task.{obj['id']}.title"]='靠近方块，用准星对准半秒'
    elif symbol.startswith('#'):
        # Hidden vanilla advancement, granted by StudyAwards once the team's study is finished.
        obj.update(type='advancement',advancement='frontier:study/'+symbol[1:].lower(),criterion='')
        translations[f"task.{obj['id']}.title"]='在试验台完成研究 '+symbol[1:]
    elif symbol.startswith('%'):
        obj.update(type='dimension',dimension=key(symbol[1:]))
    elif symbol.startswith('!FE*'):
        obj.update(type='forge_energy',value=int(symbol.split('*')[1]),max_input=32768)
    elif symbol.startswith('!L/'):
        fluid,amount=unit(symbol[3:])
        # FTB supports the string form; keeps amounts in mB on NeoForge.
        obj.update(type='fluid',fluid=fluid,amount=amount)
    else:
        name,n = unit(symbol.lstrip('!'))
        assert 1 <= n <= 1000000 and (n <= 64 or symbol.startswith('!')), symbol
        obj.update(type='item',item={'id':name},count=n,consume_items=symbol.startswith('!'))
    return obj

def reward(node,symbol):
    obj={'id':code(f'reward/{node.name}/'+('xp' if symbol.startswith('+') else symbol.partition('*')[0]))}
    if symbol.startswith('+'):
        obj.update(type='xp',xp=int(symbol[1:]),team_reward=False,auto='no_toast')
    elif symbol=='medal':
        desc = text({'text':'拓境号 · 首航纪念章','color':'gold','italic':False})
        lore = text({'text':'献给在群山之间搭起星港的建设者','color':'aqua','italic':False})
        obj.update(type='item',team_reward=False,item={'id':'minecraft:heart_of_the_sea',
            'components':{'minecraft:custom_name':desc,'minecraft:lore':[lore],
                          'minecraft:enchantment_glint_override':True}})
    else:
        name,n=unit(symbol.lstrip('~'))
        assert 1 <= n <= 64, symbol
        obj.update(type='item',item={'id':name},count=n,team_reward=not symbol.startswith('~'))
    return obj

def graph():
    depth = {}
    for p in pages:
        assert p.anchor in [n.name for n in p.quests], p.anchor
        for n in p.quests:
            assert len(n.dependencies)==len(set(n.dependencies)),n.name
            assert all(d in depth for d in n.dependencies), (n.name,n.dependencies)
            depth[n.name]=1+max([depth[d] for d in n.dependencies] or [0])
            assert all(x.startswith('!') == (n.kind=='ship') for x in n.target.split()), n.name
            assert len(n.target.split())==len(set(n.target.split())),n.name
            assert all(z.strip() for z in n.desc) and n.desc,n.name
            for a in p.quests:
                if n==a: continue
                assert dist((n.x*1.6,n.y*1.52),(a.x*1.6,a.y*1.52))>=1.17, (n.name,a.name)
            for dep in n.dependencies:
                if parents[dep]!=p: continue
                d=index[dep]
                if (dep,n.name) in ARCS:
                    x1,y1,x2,y2=ARCS[dep,n.name]
                    for step in range(1,100):
                        t=step/100
                        u=1-t
                        x=u**3*(d.x-3)*1.6+3*u*u*t*x1+3*u*t*t*x2+t**3*(n.x-3)*1.6
                        y=u**3*d.y*1.52+3*u*u*t*y1+3*u*t*t*y2+t**3*n.y*1.52
                        for a in p.quests:
                            if a.name not in (n.name,dep):
                                assert dist((x,y),((a.x-3)*1.6,a.y*1.52))>.55,('arc',a.name)
                    continue
                dx,dy=n.x-d.x,n.y-d.y
                for a in p.quests:
                    if a.name in (n.name,dep): continue
                    ax,ay=a.x-d.x,a.y-d.y
                    k=(dx*ax+dy*ay)/(dx*dx+dy*dy)
                    if 0 < k < 1:
                        assert dist((dx*k,dy*k),(ax,ay)) >= .44, ('line overlaps',dep,n.name,a.name)
    return depth

def draw(p,i,tr):
    color = BLUE if i < 4 else SEA if i < 8 else COPPER if i < 11 else BLUE
    out=[]
    def label(k,text,x,y,w,h,bg,to):
        ident=code('sign/'+p.name+'/'+k)
        tr[f'image.{ident}.title']=text
        out.append(dict(id=ident,x=float(x),y=float(y),width=float(w),height=float(h),
                        position_locked=True,image=bg,text_on_image=True,text_shadow=False,
                        text_inset=5 if k=='goal' else 18,click_action='open_quest:'+to))
    top=min(-1.0,min(n.y for n in p.quests))*1.52-1.36-(.29 if p.name=='dock' else 0)
    bottom=max(1.0,max(n.y for n in p.quests))*1.52+1.2
    if p.name=='dispatch':
        # Leave the outer arcs to the summary visible behind the two rows.
        top-=.56
        bottom+=.56
    label('prev','‹ 上一章' if i else '联机指南',-4.43,top,2.15,.68,SLATE,
          cid(pages[i-1].name if i else ('crew' if any(x.name=='crew' for x in pages) else p.name)))
    label('title',f'{i+1:02d}   {p.title}',0,top,6.4,.68,color,qid(p.quests[0].name))
    # The original chapter-17 link has always returned to the home page.
    following=i+1 if i+1<len(pages) and p.name!='dispatch' else 0
    label('next','下一章 ›' if following else '回到首页',4.43,top,2.15,.68,SLATE,
          cid(pages[following].name))
    label('home','开工指南',-4.43,bottom,2.15,.56,SLATE,cid(pages[0].name))
    label('goal',p.goal,0,bottom,6.4,.56,SLATE,qid(p.anchor))
    label('focus','本章目标',4.43,bottom,2.15,.56,color,qid(p.anchor))
    return out

def write():
    assert pages
    depth=graph()
    tr={'file.0000000000000001.title':'拓境工业 · 远航手册'}
    files={}
    ids=set()
    def unique(obj):
        assert obj['id'] not in ids, obj
        assert 1 < int(obj['id'],16) < 2**63, obj
        ids.add(obj['id'])
        return obj
    for i,p in enumerate(pages):
        cid0=cid(p.name)
        prefix=f'chapter.{cid0}.'
        tr[prefix+'title']=f'{i+1:02d}  {p.title}'
        tr[prefix+'chapter_subtitle']=[p.goal]
        chapter=unique(dict(id=cid0,group='',filename=p.name,order_index=i,
                         default_quest_shape='circle',default_hide_dependency_lines=False,
                         icon=icon(p.icon),images=[unique(z) for z in draw(p,i,tr)],quests=[]))
        files['chapters/'+p.name+'.snbt']=chapter
        for n in p.quests:
            desc=[]
            station=n.target.startswith(('!FE*','!L/'))
            if n.kind=='ship':
                desc.append('&6这一单要用任务屏幕收货，送进去多少算多少。' if station else '&6提交会收走物品，可以分几次交。')
            if p.name=='sky':
                desc.append('&3首航之后的大工程：任务书只记录完成情况。')
            elif n.optional:
                desc.append('&3选做任务：主线可以跳过。')
            for j,para in enumerate(n.desc):
                if j: desc.append('')
                desc.extend(para.split('\n'))
            if n.kind=='ship' and not station:
                desc.extend(['','&7把物品放进背包，点左侧物品图标，再点提交。记得给自己留够用的。'])
            deps=[qid(d) for d in n.dependencies]
            shape={'gate':'gear','ship':'diamond','note':'rsquare','extra':'hexagon','route':'circle'}[n.kind]
            size={'gate':1.24,'ship':1.16,'note':.91,'extra':.9,'route':1.}[n.kind]
            fields={'route':'主线','ship':'交货','gate':'里程碑','note':'说明','extra':'选做'}
            subtitle=fields[n.kind] + '  ·  ' + p.title
            node=unique(dict(id=qid(n.name),x=(n.x-3)*1.6,y=n.y*1.52,size=size,shape=shape,
                     icon=icon(n.icon),dependencies=deps,
                     progression_mode='linear' if n.kind in ('ship','note') or n.target=='?' else 'flexible',
                     tasks=[unique(task(n,x,tr)) for x in n.target.split()],
                     rewards=[unique(reward(n,x)) for x in n.reward.split()]))
            if n.optional: node['optional']=True
            arcs={qid(dep):ARCS[dep,n.name] for dep in n.dependencies if (dep,n.name) in ARCS}
            if arcs: node['dep_control_pts']=arcs
            if n.kind=='ship' and n.optional: subtitle='选做交货  ·  '+p.title
            if p.name=='sky':subtitle=('终局里程碑' if n.kind=='gate' else '终局')+'  ·  '+p.title
            prefix=f'quest.{node["id"]}.'
            tr[prefix+'title']=n.title
            tr[prefix+'quest_subtitle']=subtitle
            tr[prefix+'quest_desc']=desc
            chapter['quests'].append(node)
    files['lang/zh_cn.snbt']=tr
    files['data.snbt']=dict(version=13,default_reward_team=True,default_consume_items=False,
            default_autoclaim_rewards='disabled', default_quest_shape='circle',default_quest_disable_jei=False,
            emergency_items_cooldown=300,emergency_items=[icon('q:book')],drop_loot_crates=False,
            disable_gui=False,grid_scale=.5,pause_game=False,lock_message='',progression_mode='linear',
            detection_delay=6,show_lock_icons=True,drop_book_on_death=False,
            hide_excluded_quests=False,fallback_locale='zh_cn',verify_on_load=True)
    files['chapter_groups.snbt']={'chapter_groups':[]}
    check_book(files)
    for filename,obj in files.items():
        save(DEST/filename,obj)
    stale=[x for x in (DEST/'chapters').glob('*.snbt') if str(x.relative_to(DEST).as_posix()) not in files]
    assert not stale, ('extra chapters',stale)
    LOCAL.mkdir(parents=True,exist_ok=True)
    (LOCAL/'book.json').write_text(json.dumps(files,ensure_ascii=False,indent=2),encoding='utf8')
    (LOCAL/'index.json').write_text(json.dumps({k:qid(k) for k in index},indent=2),encoding='utf8')
    summary=Counter(n.kind for n in index.values())
    print(f'{len(pages)} chapters, {len(index)} quests, {len(ids)} unique IDs, max dependency depth {max(depth.values())}')
    print(' '.join(f'{k}={v}' for k,v in summary.items()))
    return files
