import sys,struct,zlib,gzip,os
def nbt(b):
    p=[0]
    def r(f):
        s=struct.calcsize(f);v=struct.unpack_from(f,b,p[0]);p[0]+=s;return v[0]
    def st():
        n=r('>H');v=b[p[0]:p[0]+n];p[0]+=n;return v.decode('utf8','replace')
    def val(t):
        if t==1:return r('>b')
        if t==2:return r('>h')
        if t==3:return r('>i')
        if t==4:return r('>q')
        if t==5:return r('>f')
        if t==6:return r('>d')
        if t==7:
            n=r('>i');v=b[p[0]:p[0]+n];p[0]+=n;return v
        if t==8:return st()
        if t==9:
            k=r('>b');n=r('>i');return [val(k) for _ in range(n)]
        if t==10:
            o={}
            while True:
                k=r('>b')
                if k==0:return o
                n=st();o[n]=val(k)
        if t in(11,12):
            n=r('>i');f='>%d%s'%(n,'i' if t==11 else 'Q');v=struct.unpack_from(f,b,p[0]);p[0]+=struct.calcsize(f);return v
    r('>b');st();return val(10)
D=os.path.join(os.path.dirname(os.path.abspath(__file__)),'lobby-run/world/dimensions/minecraft/overworld/region/')
C={}
def chunk(cx,cz):
    if (cx,cz) in C:return C[cx,cz]
    f=open(D+'r.%d.%d.mca'%(cx>>5,cz>>5),'rb');i=((cz&31)*32+(cx&31))*4
    f.seek(i);o=struct.unpack('>I',f.read(4))[0]>>8;f.seek(o*4096);n,t=struct.unpack('>IB',f.read(5));d=f.read(n-1)
    d={1:gzip.decompress,2:zlib.decompress,3:bytes}[t](d);c=nbt(d);C[cx,cz]={s['Y']:s for s in c['sections']};return C[cx,cz]
def block(x,y,z):
    s=chunk(x>>4,z>>4).get(y>>4)
    if not s or 'block_states' not in s:return 'air'
    b=s['block_states'];pal=b['palette']
    if 'data' not in b:return nm(pal[0])
    n=max(4,(len(pal)-1).bit_length());k=(y&15)<<8|(z&15)<<4|x&15;per=64//n
    return nm(pal[b['data'][k//per]>>(k%per*n)&(1<<n)-1])

def nm(e):
    if isinstance(e,str):return e.split(':')[-1]
    if 'Name' not in e:
        if '' in e:return nm(e[''])
        for k in ('name','id','block'):
            if k in e:return nm(e[k])
        raise KeyError(str(e))
    return e['Name'].split(':')[-1]
