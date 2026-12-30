"""Read the actual game contracts, shared by the quest writer and offline checks."""
from dataclasses import dataclass
from collections import Counter
import json
import re

from book import ROOT


@dataclass(frozen=True)
class Charter:
    name:str
    title:str
    rounds:int
    a:str
    qa:int
    b:str
    qb:int
    fluid:str
    mb:int
    fe:int

    @property
    def seal(self):
        return 'frontier:seal_'+self.name

    def amounts(self,n=1):
        goods=Counter({self.a:self.qa*n,self.b:self.qb*n})
        if self.fluid:
            goods[self.fluid]=self.mb*n
        return goods

    def display(self,n=1):
        lines=[]
        for key,count in self.amounts(n).items():
            unit=' mB' if key==self.fluid else ''
            lines.append(f'{NAMES[key]} {count:,}{unit}')
        if self.fe:
            lines.append(f'{self.fe*n:,} FE')
        return '、'.join(lines)

    def rate(self):
        assert 1200%PERIOD==0 and self.fe%PERIOD==0
        speed=self.display(1200//PERIOD).split('、')
        if self.fe: speed[-1]=f'另供 {self.fe//PERIOD:,} FE/t'
        return '、'.join(speed)


NAMES={'minecraft:water':'水','minecraft:rail':'铁轨'}
for p in sorted((ROOT/'src').glob('*/resources/assets/frontier/lang/zh_cn.json')):
    for key,value in json.loads(p.read_text(encoding='utf8')).items():
        if key.startswith(('item.frontier.','fluid.frontier.','block.frontier.')):
            NAMES['frontier:'+key.split('.',2)[2]]=value

SOURCE=(ROOT/'src/main/java/dev/frontier/dispatch/Charter.java').read_text(encoding='utf8')
PERIOD=int(re.search(r'int\s+PERIOD\s*=\s*(\d+)',SOURCE)[1])
ALL=[]
for raw in re.findall(r'new Charter\(([^\n]*)\)',SOURCE):
    ident,title,_,*params=json.loads('['+raw+']')
    entry=Charter(ident,title,*params)
    assert entry.qa>0 and entry.qb>0 and entry.a!=entry.b
    assert bool(entry.fluid)==(entry.mb>0) and entry.rounds>0 and entry.fe>=0
    assert set(entry.amounts())<=set(NAMES)
    ALL.append(entry)
assert len(ALL)==len({c.name for c in ALL})==8
assert PERIOD==600
