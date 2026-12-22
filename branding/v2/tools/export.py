import numpy as np, os, sys
from PIL import Image, ImageFilter
M=Image.open('hamzad-logo-v2-framed-2048.png')   # tile side 2016 centred on 2048
RF=0.2433038; FRAME_FRAC=24.7/2016
def sdf_rr(X,Y,x0,y0,x1,y1,r):
    cx=(x0+x1)/2; cy=(y0+y1)/2; hx=(x1-x0)/2; hy=(y1-y0)/2
    qx=np.abs(X-cx)-hx+r; qy=np.abs(Y-cy)-hy+r
    return np.hypot(np.maximum(qx,0),np.maximum(qy,0))+np.minimum(np.maximum(qx,qy),0)-r
def tile(side):
    """The framed tile at `side` px (tight, transparent corners), small-size cut below 160 px."""
    side=int(round(side))
    crop=M.crop((16,16,2032,2032))
    im=crop
    while im.size[0]>side*2: im=im.resize((im.size[0]//2,)*2,Image.LANCZOS)
    im=im.resize((side,side),Image.LANCZOS)
    a=np.array(im).astype(np.float32)
    # exact anti-aliased mask at this size (no soft halo from resampling)
    S=8; yy,xx=np.mgrid[0:side*S,0:side*S].astype(np.float32); xx=(xx+0.5)/S; yy=(yy+0.5)/S
    D=sdf_rr(xx,yy,0,0,side,side,RF*side)
    mask=(D<=0).astype(np.float32).reshape(side,S,side,S).mean((1,3))
    if side<160:
        w=max(FRAME_FRAC*side,1.35)
        ring=((D<=0)&(D>-w)).astype(np.float32).reshape(side,S,side,S).mean((1,3))
        u=(np.arange(side)+0.5)/side; g=(u[None,:]+u[:,None])/2
        c0=np.array([246,214,128.]); c1=np.array([196,142,58.])
        col=c0[None,None,:]*(1-g[...,None])+c1[None,None,:]*g[...,None]
        a[...,:3]=a[...,:3]*(1-ring[...,None])+col*ring[...,None]
    a[...,3]=mask*255
    out=Image.fromarray(a.clip(0,255).astype(np.uint8),'RGBA')
    if side<=192:
        rgb=out.convert('RGB').filter(ImageFilter.UnsharpMask(radius=0.8 if side<100 else 1.0,percent=60,threshold=2))
        rgb.putalpha(out.split()[3]); out=rgb
    return out
def on_canvas(size, tile_frac, bg=None, circle=False):
    c=Image.new('RGBA',(size,size),(0,0,0,0))
    if bg is not None:
        if circle:
            S=8; yy,xx=np.mgrid[0:size*S,0:size*S]; r=size/2
            m=((((xx+0.5)/S-r)**2+((yy+0.5)/S-r)**2)<=r*r).astype(np.float32).reshape(size,S,size,S).mean((1,3))
            bgim=Image.new('RGBA',(size,size),bg); bgim.putalpha(Image.fromarray((m*255).astype(np.uint8)))
            c=bgim
        else: c=Image.new('RGBA',(size,size),bg)
    t=tile(size*tile_frac); off=(size-t.size[0])//2
    layer=Image.new('RGBA',(size,size),(0,0,0,0)); layer.paste(t,(off,off)); c.alpha_composite(layer)
    return c
if __name__=='__main__':
    out=sys.argv[1]; os.makedirs(out,exist_ok=True)
    dens={'mdpi':1,'hdpi':1.5,'xhdpi':2,'xxhdpi':3,'xxxhdpi':4}
    # adaptive foreground: 108 dp, tile 53 dp so its corners stay inside the 66 dp safe circle
    FG=53/108
    for d,k in dens.items():
        os.makedirs(f'{out}/mipmap-{d}',exist_ok=True)
        on_canvas(int(108*k),FG).save(f'{out}/mipmap-{d}/ic_launcher_foreground.png')
        on_canvas(int(48*k),44/48).save(f'{out}/mipmap-{d}/ic_launcher.png')          # legacy: tile, transparent corners
        on_canvas(int(48*k),35/48,bg=(0,0,0,255),circle=True).save(f'{out}/mipmap-{d}/ic_launcher_round.png')
    os.makedirs(f'{out}/drawable-nodpi',exist_ok=True)
    tile(640).save(f'{out}/drawable-nodpi/hz_logo.png')
    on_canvas(512,430/512,bg=(0,0,0,255)).convert('RGB').save(f'{out}/hamzad-v2-playstore-512.png')
    tile(1024).save(f'{out}/hamzad-v2-logo-framed-1024.png')
    for s in (16,24,32,48,72,96,128,192,256,512): tile(s).save(f'{out}/hamzad-v2-logo-{s}.png')
    print('done')
