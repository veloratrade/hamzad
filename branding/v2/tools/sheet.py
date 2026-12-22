import numpy as np
from PIL import Image, ImageDraw, ImageFont
from export import tile, on_canvas
F='/workspace/work/v2/repo/app/src/main/res/font/vazirmatn_regular.ttf'
def mask(kind,n):
    S=8; yy,xx=np.mgrid[0:n*S,0:n*S]; u=(xx+0.5)/S/n*2-1; v=(yy+0.5)/S/n*2-1
    if kind=='circle': m=u*u+v*v<=1
    elif kind=='squircle': m=np.abs(u)**4+np.abs(v)**4<=1
    else:
        r=0.35; qx=np.abs(u)-1+r; qy=np.abs(v)-1+r; m=(np.hypot(np.maximum(qx,0),np.maximum(qy,0))+np.minimum(np.maximum(qx,qy),0)-r)<=0
    return Image.fromarray((m.reshape(n,S,n,S).mean((1,3))*255).astype(np.uint8))
def adaptive(n,kind):
    full=int(round(n*108/72))
    fg=on_canvas(full,53/108)
    bg=Image.new('RGBA',(full,full),(0,0,0,255)); bg.alpha_composite(fg)
    o=(full-n)//2; ic=bg.crop((o,o,o+n,o+n))
    ic.putalpha(mask(kind,n)); return ic
W,H=1500,980
for wall,name in [((236,232,226),'light'),((24,30,46),'dark')]:
    sh=Image.new('RGB',(W,H),wall); d=ImageDraw.Draw(sh); f=ImageFont.truetype(F,22)
    tc=(30,30,30) if name=='light' else (230,230,230)
    d.text((20,12),f'Hamzad v2 launcher icon — adaptive (fg tile 53/108 dp on #000) under masks, {name} wallpaper',fill=tc,font=f)
    y=60
    for kind in ['circle','squircle','rounded']:
        x=20; d.text((x,y+80),kind,fill=tc,font=f); x=160
        for n in (48,72,96,192):
            im=adaptive(n,kind); sh.paste(im,(x,y+(192-n)//2),im); d.text((x,y+196),f'{n}px',fill=tc,font=ImageFont.truetype(F,16)); x+=n+50
        # legacy + round at 48/96
        for fn,lab in [('ic_launcher','legacy'),('ic_launcher_round','round')]:
            for dd,n in [('mdpi',48),('xhdpi',96)]:
                im=Image.open(f'out/mipmap-{dd}/{fn}.png'); sh.paste(im,(x,y+(192-n)//2),im); d.text((x,y+196),f'{lab} {n}',fill=tc,font=ImageFont.truetype(F,16)); x+=n+40
        y+=240
    x=160
    d.text((20,y+40),'logo tile',fill=tc,font=f)
    for n in (16,24,32,48,72,96,128,192):
        im=Image.open(f'out/hamzad-v2-logo-{n}.png'); sh.paste(im,(x,y+(192-n)//2),im); x+=n+30
    sh.save(f'launcher-sheet-{name}.png')
