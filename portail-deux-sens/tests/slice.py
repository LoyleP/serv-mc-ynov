import sys,os;sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
from mca import block
S={'air':'.','cave_air':'.','void_air':'.','nether_portal':'P','obsidian':'O','crying_obsidian':'O','light':'.'}
names={}
def c(b):
    if b in S:return S[b]
    names[b]=names.get(b,0)+1
    if 'leaves' in b:return 'l'
    if any(k in b for k in('stairs','slab','wall','fence','trapdoor','button','pane','lantern','torch','grass','flower','fern','vine','carpet','sign','rod','chain')) and b not in('grass_block',):return '~'
    return '#'
print('top view y=163, W portal: x 244..270 (rows) z 118..150');
for x in range(244,271):print(x,''.join(c(block(x,163,z)) for z in range(118,151)))
print('side view z=134: y 176..154, x 240..270')
for y in range(178,154,-1):print(y,''.join(c(block(x,y,134)) for x in range(240,271)))
print('front, plane x=255 (one behind)')
for y in range(178,156,-1):print(y,''.join(c(block(255,y,z)) for z in range(118,151)))
print('front, plane x=256')
for y in range(178,156,-1):print(y,''.join(c(block(256,y,z)) for z in range(118,151)))
print(sorted(names.items(),key=lambda t:-t[1])[:14])
print('N portal top view y=163 z 86..110 x 276..308')
for z in range(86,111):print(z,''.join(c(block(x,163,z)) for x in range(276,309)))
