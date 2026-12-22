import numpy as np, cv2, colorsys
from PIL import Image
src=np.array(Image.open('/workspace/work/hamzad-logo-v2.png').convert('RGB')).astype(np.float32)
H,W,_=src.shape
x0,y0,x1,y1,*rs=np.load('rr.npy')
def sdf_rr(X,Y,x0,y0,x1,y1,r):
    cx=(x0+x1)/2; cy=(y0+y1)/2; hx=(x1-x0)/2; hy=(y1-y0)/2
    qx=np.abs(X-cx)-hx+r; qy=np.abs(Y-cy)-hy+r
    return np.hypot(np.maximum(qx,0),np.maximum(qy,0))+np.minimum(np.maximum(qx,qy),0)-r
r=float(np.mean(rs))
Y,X=np.mgrid[0:H,0:W].astype(np.float32)
D=sdf_rr(X,Y,x0,y0,x1,y1,r)
gy,gx=np.gradient(D); gn=np.hypot(gx,gy)+1e-6; nx,ny=gx/gn,gy/gn
# 1) fringe repair: outer 4 px of the tile take the brightest frame colour found up to 9 px inward
lum=src.max(2)
best=src.copy(); bl=lum.copy()
zone=(D>-4.5)&(D<1.5)
for k in np.arange(0.5,9.5,0.5):
    xs=np.clip(X-nx*k,0,W-1); ys=np.clip(Y-ny*k,0,H-1)
    s=cv2.remap(src,xs.astype(np.float32),ys.astype(np.float32),cv2.INTER_LINEAR); sl=s.max(2)
    upd=zone&(sl>bl); best[upd]=s[upd]; bl[upd]=sl[upd]
rep=zone&(lum<bl*0.75)
src2=src.copy(); src2[rep]=best[rep]
# 2) consistent gold on the frame band (0..14 px inside): one hue, original brightness/saturation kept
band=(D>-15)&(D<1.5)
hsv=cv2.cvtColor((src2/255).astype(np.float32),cv2.COLOR_RGB2HSV)
goldish=band&(hsv[...,1]>0.25)&(hsv[...,2]>0.35)
H0=np.median(hsv[...,0][goldish]); print('frame hue',H0,'repaired px',rep.sum())
hsv2=hsv.copy(); hsv2[...,0]=np.where(goldish,H0*0.6+hsv[...,0]*0.4,hsv[...,0])
src3=cv2.cvtColor(hsv2,cv2.COLOR_HSV2RGB)*255
# 2b) de-speckle the frame band (median 3x3 only on the outer 16 px)
med=cv2.medianBlur(np.clip(src3,0,255).astype(np.uint8),3).astype(np.float32)
bb=(D>-16)&(D<2)
src3[bb]=med[bb]
# 3) normalise to a square canvas: tile side SIDE centred on OUT
OUT=2048; SIDE=2016; m=(OUT-SIDE)/2
sx=(x1-x0)/SIDE; sy=(y1-y0)/SIDE
M=np.float32([[sx,0,x0-m*sx],[0,sy,y0-m*sy]])   # dst->src
img=cv2.warpAffine(src3.astype(np.float32),M,(OUT,OUT),flags=cv2.INTER_LANCZOS4|cv2.WARP_INVERSE_MAP,borderMode=cv2.BORDER_REPLICATE)
rr=r/((x1-x0+y1-y0)/2)*SIDE
S=4
yy,xx=np.mgrid[0:OUT*S,0:OUT*S].astype(np.float32); xx=(xx+0.5)/S; yy=(yy+0.5)/S
a=(sdf_rr(xx,yy,m,m,m+SIDE,m+SIDE,rr)<=0).astype(np.float32).reshape(OUT,S,OUT,S).mean((1,3))
out=np.dstack([np.clip(img,0,255),a*255]).astype(np.uint8)
Image.fromarray(out,'RGBA').save('hamzad-logo-v2-framed-2048.png')
print('radius frac',rr/SIDE)
