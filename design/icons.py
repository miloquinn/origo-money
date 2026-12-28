"""记元图标唯一来源。运行 python3 design/icons.py 后同时更新 iOS、安卓和网页。

iOS 用 Icon Composer 的 .icon，深色、透明、着色外观由系统生成。COIN 是默认图标，HANZI 是可选皮肤。
"""
import json,math,pathlib,shutil,subprocess
ROOT=pathlib.Path(__file__).resolve().parents[1]
ICTOOL="/Applications/Xcode.app/Contents/Applications/Icon Composer.app/Contents/Executables/ictool"
TOP,BOTTOM,FLAT="#E27450","#D15D39","#D96A47"
CREAM="#faf9f5"
def bez(p,t):
    while len(p)>1: p=[((1-t)*a[0]+t*b[0],(1-t)*a[1]+t*b[1]) for a,b in zip(p,p[1:])]
    return p[0]
def stroke(segs,ws,skew=(0,0)):
    """segs: 相连贝塞尔段；ws: 沿程等距宽度；skew: 首尾斜切量"""
    pts=[]
    for i,s in enumerate(segs):
        n=1 if len(s)==2 else 28
        pts+=[bez(s,k/n) for k in range(1 if i else 0,n+1)]
    ds=[0]
    for a,b in zip(pts,pts[1:]): ds.append(ds[-1]+math.dist(a,b))
    L,R=[],[]
    for i,p in enumerate(pts):
        a,b=pts[max(i-1,0)],pts[min(i+1,len(pts)-1)]
        l=math.dist(a,b);tx,ty=(b[0]-a[0])/l,(b[1]-a[1])/l
        u=ds[i]/ds[-1]*(len(ws)-1);j=min(int(u),len(ws)-2);w=(ws[j]+(ws[j+1]-ws[j])*(u-j))/2
        k=skew[0] if i==0 else skew[1] if i==len(pts)-1 else 0
        L.append((p[0]-ty*w+tx*k,p[1]+tx*w+ty*k));R.append((p[0]+ty*w-tx*k,p[1]-tx*w-ty*k))
    return "M"+"L".join(f"{x:.1f} {y:.1f}" for x,y in L+R[::-1])+"Z"
def poly(pts): return "M"+"L".join(f"{x:.1f} {y:.1f}" for x,y in pts)+"Z"
def disc(cx,cy,r,wob,rot=0):
    n=len(wob);return [(cx+r*w*math.cos(rot+2*math.pi*i/n),cy+r*w*math.sin(rot+2*math.pi*i/n)) for i,w in enumerate(wob)]
def blob(cx,cy,r,ph=0):
    """低频起伏的手工圆"""
    f=lambda t:r*(1+.007*math.cos(2*t+.7+ph)+.006*math.cos(3*t+2+ph)+.003*math.cos(5*t+ph))
    return poly([(cx+f(t)*math.cos(t),cy+f(t)*math.sin(t)) for t in (2*math.pi*i/180 for i in range(180))])
def sup(cx,cy,a,b,rot,n):
    """超椭圆：圆角方孔与刻痕"""
    q=lambda v:math.copysign(abs(v)**(2/n),v);o=[]
    for i in range(120):
        t=2*math.pi*i/120;x,y=a*q(math.cos(t)),b*q(math.sin(t))
        o.append((cx+x*math.cos(rot)-y*math.sin(rot),cy+x*math.sin(rot)+y*math.cos(rot)))
    return poly(o)
def hole(cx,cy,h): return sup(cx,cy,h,h*.97,-.07,4.2)
def grad(a,b): return {"linear-gradient":[f"srgb:{a},1.00000",f"srgb:{b},1.00000"],"orientation":{"start":{"x":.5,"y":0},"stop":{"x":.5,"y":1}}}

COIN=[blob(512,512,330)+hole(512,512,132)]
HANZI=[stroke([[(338,296),(692,252)]],[54,96],(9,-12)),
 stroke([[(188,494),(838,440)]],[58,102],(-10,13)),
 stroke([[(440,476),(434,640),(370,738),(222,812)]],[74,98,72],(0,12)),
 stroke([[(604,462),(596,560),(592,610),(596,668)],[(596,668),(602,796),(800,812),(822,632)]],[78,92,98,56],(0,-9))]

def svg(ps,bg=False):
    return ('<svg xmlns="http://www.w3.org/2000/svg" width="1024" height="1024" viewBox="0 0 1024 1024">'
     +(f'<path fill="{FLAT}" d="M0 0H1024V1024H0Z"/>' if bg else '')
     +f'<g fill="{CREAM}" stroke="{CREAM}" stroke-width="14" stroke-linejoin="round" fill-rule="evenodd">'
     +"".join(f'<path d="{p}"/>' for p in ps)+'</g></svg>\n')

def rgb(c): return ",".join(f"{int(c[i:i+2],16)/255:.5f}" for i in (1,3,5))

def ios(name,ps,preview):
    icon=ROOT/f"ios-native/{name}.icon";shutil.rmtree(icon,ignore_errors=True);(icon/"Assets").mkdir(parents=True)
    (icon/"Assets/mark.svg").write_text(svg(ps))
    (icon/"icon.json").write_text(json.dumps({"fill":grad(rgb(TOP),rgb(BOTTOM)),
      "fill-specializations":[{"appearance":"dark","value":grad(rgb("#30302E"),rgb("#1F1E1D"))}],
      "groups":[{"name":"mark","layers":[{"name":"mark","image-name":"mark.svg","glass":False,
        "fill-specializations":[{"appearance":"dark","value":{"solid":f"srgb:{rgb('#D97757')},1.00000"}}]}],
        "shadow":{"kind":"none","opacity":0},"translucency":{"enabled":False,"value":0}}],
      "supported-platforms":{"circles":["watchOS"],"squares":"shared"}},indent=2)+"\n")
    # 设置页里的缩略图
    thumb=ROOT/f"ios-native/Assets.xcassets/{preview}.imageset";thumb.mkdir(exist_ok=True)
    images=[]
    for look,file in (("Default","light.png"),("Dark","dark.png")):
        subprocess.run([ICTOOL,str(icon),"--export-image","--output-file",str(thumb/file),"--platform","iOS","--rendition",look,
          "--width","64","--height","64","--scale","3","--design-generation","27"],check=True,capture_output=True)
        images.append({"idiom":"universal","scale":"3x","filename":file}|({"appearances":[{"appearance":"luminosity","value":"dark"}]} if look=="Dark" else {}))
    (thumb/"Contents.json").write_text(json.dumps({"images":images,"info":{"author":"xcode","version":1}},indent=2)+"\n")

def android(name,mark,ps):
    res=ROOT/"android-native/app/src/main/res"
    # 108dp 画布里中间 72dp 可见，对应 iOS 的整块图标。
    (res/f"drawable/{mark}.xml").write_text(f'''<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp" android:height="108dp" android:viewportWidth="1536" android:viewportHeight="1536">
    <group android:translateX="256" android:translateY="256">
'''+"".join(f'''        <path android:fillColor="{CREAM}" android:fillType="evenOdd" android:strokeColor="{CREAM}" android:strokeWidth="14" android:strokeLineJoin="round"
            android:pathData="{p}" />
''' for p in ps)+"    </group>\n</vector>\n")
    (res/f"mipmap-anydpi-v26/{name}.xml").write_text(f'''<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/ic_clay" />
    <foreground android:drawable="@drawable/{mark}" />
    <monochrome android:drawable="@drawable/{mark}" />
</adaptive-icon>
''')

def clay():
    (ROOT/"android-native/app/src/main/res/drawable/ic_clay.xml").write_text(f'''<vector xmlns:android="http://schemas.android.com/apk/res/android" xmlns:aapt="http://schemas.android.com/aapt"
    android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">
    <path android:pathData="M0,0H108V108H0Z">
        <aapt:attr name="android:fillColor">
            <gradient android:startX="54" android:startY="18" android:endX="54" android:endY="90" android:startColor="{TOP}" android:endColor="{BOTTOM}" />
        </aapt:attr>
    </path>
</vector>
''')

def web():
    source=ROOT/"web/icon.svg";source.write_text(svg(COIN,True))
    # 主屏图标要不透明的整块方形，圆角由系统裁切。
    subprocess.run(["magick","-background","none",str(source),"-resize","180x180","-alpha","off","-depth","8","-strip",str(ROOT/"web/apple-touch-icon.png")],check=True)

if __name__=="__main__":
    ios("AppIcon",COIN,"icon_coin");ios("AppIconHanzi",HANZI,"icon_hanzi")
    clay();android("ic_launcher","ic_coin",COIN);android("ic_launcher_hanzi","ic_hanzi",HANZI)
    web()
