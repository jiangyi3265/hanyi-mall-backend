#!/usr/bin/env python3
"""Prepare an offline, reviewable alpha animation batch; never writes to a server.

Usage: python scripts/prepare-live-gift-alpha.py runtime/xc-full-audit-20261115
Inputs: public-gifts.json, gift-source/<id>.mp4, gift-alpha-metadata.json (dimensions).
Black-matted luminous artwork uses a minimum-alpha unmatte, preserving its
appearance on black while letting the live picture show through dark regions.
The checkerboard export is separately keyed by neutral chroma. Review every
output before publishing; photographic scenes are not semantically segmented.
"""
import concurrent.futures,hashlib,json,pathlib,subprocess,sys
import imageio_ffmpeg,numpy as np
from PIL import Image,ImageDraw

ROOT=pathlib.Path(sys.argv[1]).resolve()
OUT=ROOT/'gift-ready';OUT.mkdir(exist_ok=True)
gifts=json.loads((ROOT/'public-gifts.json').read_text('utf-8'))
sizes={x['id']:x['size'] for x in json.loads((ROOT/'gift-alpha-metadata.json').read_text('utf-8'))}

def unmatte(rgb,checker=False):
    color=np.asarray(rgb,dtype=np.float32)
    peak=color.max(axis=2)
    if checker:
        chroma=peak-color.min(axis=2)
        height,width=peak.shape;yy,xx=np.mgrid[:height,:width]
        interior=(xx>width*.30)&(xx<width*.70)&(yy>height*.35)&(yy<height*.74)
        alpha=np.where(interior|(peak>=190),1,np.clip((chroma-12)/28,0,1))
        # Source-specific central gift matte protects its pale lid. Neutral
        # checker pixels inside the surrounding colored halo are also removed.
        rgba=np.dstack([color,alpha*255])
    else:
        # Quantize only alpha to 32 levels; this substantially reduces animated
        # WebP downloads. Unpremultiplication uses that same alpha so black
        # compositing retains source color within the quantization rounding.
        alpha=np.where(peak<=15,0,np.minimum(255,np.round(peak/8)*8))
        clean=np.minimum(255,color*255/np.maximum(alpha[:,:,None],1))
        rgba=np.dstack([clean,alpha])
    return Image.fromarray(np.clip(rgba,0,255).astype(np.uint8),'RGBA')

def convert(g):
    gid=g['id'];w,h=sizes[gid];ratio=min(1,320/max(w,h));w=round(w*ratio);h=round(h*ratio);frames=[]
    args=[imageio_ffmpeg.get_ffmpeg_exe(),'-hide_banner','-loglevel','error','-nostdin','-threads','1','-i',str(ROOT/'gift-source'/(str(gid)+'.mp4')),'-an','-sn','-dn','-t','15','-vf',f'scale={w}:{h},fps=15','-pix_fmt','rgb24','-f','rawvideo','pipe:1']
    proc=subprocess.Popen(args,stdout=subprocess.PIPE,stderr=subprocess.PIPE)
    while True:
        data=proc.stdout.read(w*h*3)
        if not data:break
        assert len(data)==w*h*3
        frames.append(unmatte(np.frombuffer(data,dtype=np.uint8).reshape((h,w,3)),gid==36))
    assert proc.wait()==0 and len(frames)>1
    output=OUT/(str(gid)+'.webp')
    durations=[round((i+1)*1000/15)-round(i*1000/15) for i in range(len(frames))]
    frames[0].save(output,save_all=True,append_images=frames[1:],duration=durations,loop=0,lossless=False,quality=78,method=4)
    im=Image.open(output);im.load()
    assert im.n_frames>1 and im.info.get('loop')==0
    samples=[];duration=0;best=frames[0];best_count=0
    for i in range(im.n_frames):
        im.seek(i);im.load();duration+=im.info['duration'];alpha=np.asarray(im.convert('RGBA'))[:,:,3]
        visible=int(np.count_nonzero(alpha>120))
        if visible>best_count:best=im.convert('RGBA').copy();best_count=visible
        if i in (0,im.n_frames//4,im.n_frames//2,im.n_frames*3//4,im.n_frames-1):
            samples.append({'frame':i,'clear':round(float(np.mean(alpha<10)),4),'partial':round(float(np.mean((alpha>=10)&(alpha<245))),4),'opaque':round(float(np.mean(alpha>=245)),4)})
    assert output.stat().st_size<20*1024*1024
    poster=OUT/(str(gid)+'-poster.webp');best.save(poster,lossless=True)
    frames[min(30,len(frames)-1)].save(OUT/(str(gid)+'-preview.png'))
    result={'id':gid,'frames':im.n_frames,'durationMs':duration,'width':w,'height':h,'bytes':output.stat().st_size,'sha256':hashlib.sha256(output.read_bytes()).hexdigest(),'posterSha256':hashlib.sha256(poster.read_bytes()).hexdigest(),'samples':samples}
    print(json.dumps({k:result[k] for k in ['id','frames','bytes']}),flush=True)
    return result

if '--preview' in sys.argv:
    for g in gifts:
        unmatte(Image.open(ROOT/'gift-source'/(str(g['id'])+'.png')),g['id']==36).save(OUT/(str(g['id'])+'-preview.png'))
else:
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        result=list(pool.map(convert,gifts))
    (ROOT/'gift-ready-metadata.json').write_text(json.dumps(result,indent=2),'utf-8')
sheet=Image.new('RGB',(720,240*((len(gifts)+3)//4)),'#7992aa');draw=ImageDraw.Draw(sheet)
for i,g in enumerate(gifts):
    im=Image.open(OUT/(str(g['id'])+'-preview.png'));im.thumbnail((180,190))
    x=i%4*180;y=i//4*240
    sheet.paste(im,(x,y+25),im);draw.text((x+4,y+5),str(g['id'])+' '+g['name_en'][:22],fill='white')
sheet.save(ROOT/'gift-ready-contact.png')
