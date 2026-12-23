"""Original Kladde writing companions. Authoring tool only: Python, NumPy and Pillow."""
from pathlib import Path
import argparse
import numpy as np
from PIL import Image, ImageDraw, ImageFilter

S = 448
Y, X = np.mgrid[0:S, 0:S].astype(float)
X = (X + .5 - S / 2) / (S * .49)
Y = (S / 2 - Y - .5) / (S * .49)
U = S * .49
D = .002

def ell(x,y,z, center,r):
    a,b,c=(x-center[0])/r[0],(y-center[1])/r[1],(z-center[2])/r[2]
    return (np.sqrt(a*a+b*b+c*c)-1)*min(r)

def union(a,b,k):
    h=np.maximum(k-np.abs(a-b),0.)
    return np.minimum(a,b)-h*h/(4*k)

def body(kind,x,y,z):
    if kind=='pip':
        # A soft, uneven five-lobed rosette with one upturned petal.
        blobs=[((-.035,.015,.10),(.435,.405,.39)),
               ((-.49,.075,-.06),(.34,.35,.30)),((-.30,-.31,-.06),(.325,.29,.26)),
               ((.18,-.32,-.04),(.31,.30,.285)),((.48,.025,-.075),(.31,.335,.285)),
               ((.225,.365,-.075),(.26,.36,.245)),((-.19,.39,-.065),(.295,.26,.25))]
        t=ell(x,y,z,*blobs[0])
        for v in blobs[1:]: t=union(t,ell(x,y,z,*v),.065)
        return t
    if kind=='mallow':
        # Two puffy irregular tangerine cushions, one tucked into the other.
        t=x*.96+y*.28; q=-x*.28+y*.96
        a=ell(t,q,z,(-.05,-.23,-.10),(.78,.345,.37))
        b=ell(t,q,z,(.01,.18,.045),(.665,.37,.41))
        c=ell(t,q,z,(-.22,.36,-.05),(.32,.22,.24))
        return union(union(a,b,.115),c,.16)
    # A bent, oval fleece grommet. Tipping the hoop exposes its near and far sides.
    t=x*.969+y*.246; q=-x*.246+y*.969
    q,z=q*.94-z*.34, q*.34+z*.94
    radial=np.sqrt((t/1.08)**2+(q/.93)**2)
    return (np.sqrt((radial-.435)**2+(z*1.07)**2) - (.237+.043*np.clip(-q,-1,1)))*.89

def surface(kind):
    z=np.full(X.shape,1.32)
    for _ in range(72):
        d=body(kind,X,Y,z)
        z-=np.clip(d,.0,.15)
    mask=(body(kind,X,Y,z)<.0039)&(z>-.85)
    valid=np.where(mask)
    a,b,c=X[valid],Y[valid],z[valid]
    normal=np.stack([(body(kind,a+D,b,c)-body(kind,a-D,b,c)),
                     (body(kind,a,b+D,c)-body(kind,a,b-D,c)),
                     (body(kind,a,b,c+D)-body(kind,a,b,c-D))],axis=1)
    normal/=np.maximum(np.linalg.norm(normal,axis=1)[:,None],.00001)
    return z,mask,valid,normal

PALS={'pip':((13,44,127),(22,133,234),(128,218,254)),
      'mallow':((154,52,14),(255,143,38),(255,230,151)),
      'loop':((76,57,151),(155,111,244),(236,215,255))}
EYES={'pip':[(-.173,.052,.104,.113),(.105,.103,.11,.125)],
      'mallow':[(-.132,.229,.069,.093),(.115,.285,.071,.095)],
      'loop':[(-.273,.405,.079,.094),(-.073,.454,.082,.103)]}

def render(kind,output):
    seed={'pip':761,'mallow':942,'loop':423}[kind]; rng=np.random.default_rng(seed)
    z,mask,(iy,ix),n=surface(kind)
    x,y,zz=X[iy,ix],Y[iy,ix],z[iy,ix]
    lit=np.clip(n@np.array([-.46,.67,.58]),0,1)
    side=np.clip(n@np.array([.63,.32,-.31]),0,1)
    # Soft self-occlusion gives the short valleys between stuffed lobes weight.
    oc=np.zeros_like(lit)
    for t,weight in [(.07,.30),(.16,.24),(.27,.13)]:
        d=body(kind,x+n[:,0]*t,y+n[:,1]*t,zz+n[:,2]*t)
        oc+=weight*np.clip((t-d)/t,0,1)
    direction=np.array([-.55,.61,.57])
    cavity=np.zeros_like(lit)
    for step in [.055,.11,.21]:
        tangent=body(kind,x+direction[0]*step,y+direction[1]*step,zz+direction[2]*step)
        cavity=np.maximum(cavity,np.clip((.37*step-tangent)/step,0,1))
    shade=np.clip(.22+.67*lit+.14*n[:,2]+.06*side-oc*.37-.22*cavity,0,1)
    lo,mid,hi=map(np.array,PALS[kind])
    base=lo+(mid-lo)*np.clip(shade/.69,0,1)[:,None]
    base+=(hi-mid)*np.clip((shade-.69)/.36,0,1)[:,None]**1.15
    furLength={'pip':.066,'mallow':.049,'loop':.071}[kind]
    for ex,ey,rx,ry in EYES[kind]:
        # Contact shadow of the eye on the cloth, under the fur, not a black outline.
        g=np.exp(-(((x-ex-.012)/(rx*1.20))**2+((y-ey+.020)/(ry*1.16))**2)*1.25)
        base*=1-.57*g[:,None]
    arr=np.zeros((S,S,4),np.uint8)
    arr[iy,ix,:3]=np.clip(base,0,255);arr[iy,ix,3]=255
    img=Image.fromarray(arr);draw=ImageDraw.Draw(img)
    count=int(len(ix)*2.2)
    take=rng.choice(len(ix),size=count,replace=True,p=(1.35-.42*n[:,2])/np.sum(1.35-.42*n[:,2]))
    take=take[np.argsort(zz[take],kind='stable')]
    nx,ny,nz=n[take].T
    xx,yy=x[take],y[take]
    clump=np.sin(xx*23+np.sin(yy*16)*1.8)*.50+np.sin(yy*31-xx*9)*.23
    vx=nx*.94+(-.15+.32*np.sin(yy*5+1.6*xx)+.22*clump)*nz+rng.normal(0,.18,count)
    vy=ny*.88+(-.62+.32*np.sin(xx*5+.2)+.16*clump)*nz+rng.normal(0,.18,count)
    curl=rng.normal(0,.13,count)
    leng=U*furLength*rng.uniform(.38,1.25,count)
    hx=vx*leng; hy=-vy*leng
    root=np.stack([ix[take]+rng.random(count)-.5,iy[take]+rng.random(count)-.5],axis=1)
    tips=root+np.stack([hx,hy],axis=1)
    bends=(root+tips)/2+np.stack([-hy,hx],axis=1)*curl[:,None]
    tone=rng.normal(0,10,count)+clump*8+np.sin(xx*73+np.sin(yy*19)*2.4)*3
    rgb=np.clip(base[take]+tone[:,None],0,255).astype(np.uint8)
    bright=np.clip(rgb.astype(float)+rng.uniform(2,15,count)[:,None],0,255).astype(np.uint8)
    w=rng.random(count)<.44
    for i in range(count):
        a=tuple(root[i]);b=tuple(bends[i]);c=tuple(tips[i])
        draw.line((a,b),fill=tuple(rgb[i])+(255,),width=2 if w[i] else 1)
        draw.line((b,c),fill=tuple(bright[i])+(255,),width=1)
    def eye(ex,ey,rx,ry,open_):
        # Diffuse ivory felt bead with a glazed ink pupil, or a full dark bead on Mallow.
        px=(X-ex)/rx;py=(Y-ey)/ry;rr=px**2+py**2
        region=rr<=1
        ez=np.sqrt(np.maximum(1-rr,0))
        light=np.clip(-.43*px+.62*py+.65*ez,0,1)
        white=kind=='loop'
        s=.76+.24*light
        colors=np.stack([250*s,247*s,239*s],axis=-1)
        dx=-.17-(.17 if open_ else 0); dy=.025 if open_ else .13
        pupil=((px-dx)/.64)**2+((py-dy)/.72)**2 < 1
        if not white:pupil=np.ones_like(region)
        glaze=np.clip((-.55*px+.65*py+.56*ez),0,1)**7 * (.5 if kind=='pip' else 1)
        dark=np.stack([19+24*glaze,24+30*glaze,42+42*glaze],axis=-1)
        colors=np.where(pupil[:,:,None],dark,colors)
        glint=np.exp(-(((px-dx+.18)/.13)**2+((py-dy-.28)/.13)**2)*1.9)*.77
        colors=np.where(pupil[:,:,None],colors*(1-glint[:,:,None])+np.array([237,245,255])*glint[:,:,None],colors)
        eyePix=np.zeros((S,S,4),np.uint8);eyePix[:,:,:3]=np.clip(colors,0,255);eyePix[:,:,3]=np.where(region,255,0)
        return Image.fromarray(eyePix)
    for open_ in [False,True]:
        out=img.copy()
        for ex,ey,rx,ry in EYES[kind]:
            bow = .009 if open_ and kind != 'loop' else 0.
            out.alpha_composite(eye(ex-bow,ey+(.002 if bow else 0.),rx,ry-bow*.45,open_))
        if kind=='pip':
            # An off-centre embroidered half-smile, sunk just below the bead eyes.
            draw=ImageDraw.Draw(out); cx=S/2-.013*U; cy=S/2+.107*U
            pts=[(cx+(t-.5)*.087*U,cy+(.022*(1-(2*t-1)**2)-.009*t)*U) for t in np.linspace(0,1,16)]
            draw.line(pts,fill=(28,61,102,255),width=3,joint='curve')
        # A few hairs overlap the base of the bead so it sits in the pile.
        d=ImageDraw.Draw(out)
        for ex,ey,rx,ry in EYES[kind]:
            cc=np.array(PALS[kind][1]); local=np.random.default_rng(seed)
            for angle in local.uniform(np.pi*1.18,np.pi*1.79,21):
                u=ex+np.cos(angle)*(rx+.003);v=ey+np.sin(angle)*(ry+.003)
                a=(S/2+u*U,S/2-v*U)
                d.line((a,(a[0]+local.uniform(-1,1),a[1]-local.uniform(.6,2.7))), fill=tuple(np.uint8(np.clip(cc*.83,0,255)))+(255,),width=1)
        out.resize((224,224),Image.Resampling.LANCZOS).save(output/f'companion_{kind}{"_look" if open_ else ""}.webp',lossless=True,method=5)
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('destination',type=Path);p.add_argument('names',nargs='*',default=['pip','mallow','loop'])
    args=p.parse_args();args.destination.mkdir(parents=True,exist_ok=True)
    for name in args.names: render(name,args.destination)
