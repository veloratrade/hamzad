import numpy as np
from scipy.optimize import least_squares
from PIL import Image
src=np.array(Image.open('/workspace/work/hamzad-logo-v2.png').convert('RGB')).astype(np.float32)
H,W,_=src.shape
R,G,B=src[...,0],src[...,1],src[...,2]
fr=((R-B)>45)&(R>110); fr[1199:,:]=False; fr[:40,:]=False; fr[:,:54]=False; fr[:,1199:]=False
cx0,cy0=626.5,618.5
pts=[]
for t in np.linspace(0,2*np.pi,2048,endpoint=False):
    dx,dy=np.cos(t),np.sin(t)
    for rr in np.arange(900,300,-0.25):
        x=cx0+dx*rr; y=cy0+dy*rr
        if 0<=x<W-1 and 0<=y<H-1 and fr[int(round(y)),int(round(x))]:
            pts.append((x,y)); break
P=np.array(pts)
def sdf(p,X,Y):
    x0,y0,x1,y1,rtl,rtr,rbl,rbr=p
    cx=(x0+x1)/2; cy=(y0+y1)/2; hx=(x1-x0)/2; hy=(y1-y0)/2
    r=np.where(X<cx,np.where(Y<cy,rtl,rbl),np.where(Y<cy,rtr,rbr))
    qx=np.abs(X-cx)-hx+r; qy=np.abs(Y-cy)-hy+r
    return np.hypot(np.maximum(qx,0),np.maximum(qy,0))+np.minimum(np.maximum(qx,qy),0)-r
f=lambda p,P: sdf(p,P[:,0],P[:,1])
p0=[56,42,1196,1194,280,280,280,280]
res=least_squares(f,p0,args=(P,),loss='soft_l1',f_scale=2)
r=f(res.x,P); keep=np.abs(r)<3
res=least_squares(f,res.x,args=(P[keep],),loss='soft_l1',f_scale=0.7)
rk=f(res.x,P[keep]); print(res.x.round(2), 'kept',keep.sum(),len(P),'rms',np.sqrt(np.mean(rk**2)).round(2), 'p95',np.percentile(np.abs(rk),95).round(2))
np.save('rr.npy',res.x)
