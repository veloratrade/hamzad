import numpy as np
from shapely.geometry import Polygon, Point, LineString
from shapely import affinity
from shapely.ops import unary_union
def rrect(box, grow, rad):
    b=np.array(box,float); c=b.mean(0)
    e1=b[1]-b[0]; e2=b[2]-b[1]
    ang=np.degrees(np.arctan2(e2[1],e2[0]))
    w=np.linalg.norm(e2); h=np.linalg.norm(e1)
    core=Polygon([(-w/2+rad,-h/2+rad),(w/2-rad,-h/2+rad),(w/2-rad,h/2-rad),(-w/2+rad,h/2-rad)])
    g=core.buffer(rad+grow,resolution=24)
    return affinity.translate(affinity.rotate(g,ang,origin=(0,0)),c[0],c[1])
A_face=[[415,794],[267,341],[731,190],[879,643]]
B_face=[[628,935],[500,500],[955,405],[1062,822]]
A_out=rrect(A_face,30,72); A_in=rrect(A_face,-22,46)
B_out=rrect(B_face,8,66); B_in=rrect(B_face,-44,34)
GAP=20
A_ring=A_out.difference(A_in).difference(B_out.buffer(GAP))
B_ring=B_out.difference(B_in)
# orbit: ellipse centre line, width 30, front half (lower) on top with a knockout gap
cx,cy=655.4,583.3; ax,by=564.7,129.9; th=np.radians(65.75+90)
t=np.linspace(0,2*np.pi,721)
px=cx+ax*np.cos(t)*np.cos(th)-by*np.sin(t)*np.sin(th)
py=cy+ax*np.cos(t)*np.sin(th)+by*np.sin(t)*np.cos(th)
# front = points below the major axis line (larger y relative to axis)
nx,ny=-np.sin(th),np.cos(th)
side=(px-cx)*nx+(py-cy)*ny
W=46
front_pts=[(x,y) for x,y,s in zip(px,py,side) if s>0]
back_pts=[(x,y) for x,y,s in zip(px,py,side) if s<=0]
def arc(pts):
    # pts may wrap; order them along t
    return LineString(pts)
ft=[i for i in range(len(t)) if side[i]>0]; bt=[i for i in range(len(t)) if side[i]<=0]
def runs(idx):
    # contiguous runs around the circle
    idx=sorted(idx); groups=[[idx[0]]]
    for i in idx[1:]:
        if i==groups[-1][-1]+1: groups[-1].append(i)
        else: groups.append([i])
    if len(groups)>1 and groups[0][0]==0 and groups[-1][-1]==len(t)-1: groups[0]=groups[-1]+groups[0]; groups.pop()
    return groups
front=unary_union([LineString([(px[i],py[i]) for i in g]).buffer(W/2,cap_style=1) for g in runs(ft)])
back=unary_union([LineString([(px[i],py[i]) for i in g]).buffer(W/2,cap_style=1) for g in runs(bt)])
squares=unary_union([A_out,B_out])
back=back.difference(squares.buffer(GAP))
shape=unary_union([A_ring,B_ring]).difference(front.buffer(GAP))
shape=unary_union([shape,front,back]).buffer(0)
# fit into 108 viewport: every point within radius R of centre (54,54)
c=np.array(shape.centroid.coords[0]); 
bx=shape.bounds; c=np.array([(bx[0]+bx[2])/2,(bx[1]+bx[3])/2])
pts=np.vstack([np.array(g.exterior.coords) for g in (shape.geoms if hasattr(shape,'geoms') else [shape])])
rmax=np.max(np.hypot(*(pts-c).T))
k=31.0/rmax
def tf(x,y): return (54+(x-c[0])*k, 54+(y-c[1])*k)
def ring_path(coords):
    s=[f"{'M' if i==0 else 'L'}{x:.2f},{y:.2f}" for i,(x,y) in enumerate(tf(*p) for p in coords)]
    return ''.join(s)+'Z'
geoms=shape.geoms if hasattr(shape,'geoms') else [shape]
d=''
for g in geoms:
    g=g.simplify(1.2)
    d+=ring_path(list(g.exterior.coords)[:-1])
    for h in g.interiors: d+=ring_path(list(h.coords)[:-1])
open('mono_path.txt','w').write(d)
svg=f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108" width="108" height="108"><path fill="#000000" fill-rule="evenodd" d="{d}"/></svg>'
open('hamzad-v2-silhouette.svg','w').write(svg)
# also a 256 symbol master for the logo skill (same drawing, viewBox 0 0 256 256, centred)
k2=118.0/rmax
def tf2(x,y): return (128+(x-c[0])*k2, 128+(y-c[1])*k2)
d2=''
for g in geoms:
    g=g.simplify(1.2)
    for ring in [g.exterior,*g.interiors]:
        cs=list(ring.coords)[:-1]
        d2+=''.join(f"{'M' if i==0 else 'L'}{x:.2f},{y:.2f}" for i,(x,y) in enumerate(tf2(*p) for p in cs))+'Z'
open('hamzad-v2-symbol-mono.svg','w').write(f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 256 256"><title>Hamzad symbol (one-colour)</title><path fill="#000000" fill-rule="evenodd" d="{d2}"/></svg>')
print(len(d),'chars, k',k)
