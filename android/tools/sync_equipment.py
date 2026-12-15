"""Rebuild the offline Android assets from the shared, editable RIDGE prototypes."""
from pathlib import Path
import base64, gzip, json, re, shutil

project = Path(__file__).resolve().parents[1]
shared = project.parent / 'RIDGE-引导与装备优化'
source = shared / '装备手册/源文件'
main = project / 'app/src/main'
out = main / 'assets/gear'
out.mkdir(exist_ok=True)
def read(name):
    return (source / name).read_text()

def js(obj):
    return json.dumps(obj,ensure_ascii=False,separators=(',',':')).replace('<',r'\u003c')

data=json.loads(gzip.decompress(base64.b64decode(read('workshop-data'))))
old=read('ridge-gear-manual.html')
manual=json.JSONDecoder().raw_decode(old[old.index('[0,"后拨经销商手册"'):])[0]
catalog=json.loads(read('厂商资料.json'))
photos={}
for key,body in json.loads(read('workshop-pics')).items():
    assert re.fullmatch('[a-zA-Z0-9_-]+',key)
    photos[key]=key+'.webp'
    (out/photos[key]).write_bytes(base64.b64decode(body))
for photo in (source/'产品照片').glob('*.jpg'):
    photos[photo.stem]=photo.name
    shutil.copyfile(photo,out/photo.name)
assert all(im in photos for r in catalog for im in r['imgs'])
books=[]
for prefix,pages in (('guide-',20),('serial-',2)):
    images=sorted((source/'手册/页图').glob(prefix+'*.jpg'))
    assert len(images)==pages
    books.append([p.name for p in images])
    for p in images:shutil.copyfile(p,out/p.name)
assert all(re.fullmatch(r'[A-Za-z0-9_-]+\.(webp|jpg)',p) for p in photos.values())
assets=dict(data=data,catalog=catalog,manual=manual,imagePaths=photos)
code=read('查询.js').replace('//ASSEMBLY',read('选配.js'))
assert all(k in photos or k in ('0','1') for k in re.findall(r"object\('([^']+)'\)",code))
code=code[:code.index('const objects=new Map()')]+"""function object(k){
 return k==='0'||k==='1'?'/manual/'+k:imagePaths[k]
}
"""+code[code.index('const photo='):]
code=code.replace(' target="_blank"','').replace('当前浏览器','本机').replace('本机 PDF','离线手册')
code=code.replace('<h1>装备手册</h1>',"""<div class="flex"><a class="text exit" aria-label="返回我的" href="/exit">'+ic('back',23)+'</a><h1>装备手册</h1></div>""")
assert 'href="/exit"' in code
csp="default-src 'none'; img-src 'self' blob: data:; style-src 'unsafe-inline'; script-src 'unsafe-inline'; base-uri 'none'; form-action 'none'"
html=read('页面.html').replace('<title>',f'<meta http-equiv="Content-Security-Policy" content="{csp}"><title>')
html=html.replace('<!--CSS-->',read('样式.css')+'\n'+(project/'tools/gear.css').read_text())
html=html.replace('//DATA','\n'.join('const '+k+'='+js(v)+';' for k,v in assets.items()))
html=html.replace('//JS',code+'\n'+(project/'tools/gear.js').read_text())
(out/'index.html').write_text(html)
print('Catalog',sum(map(len,data)),len(catalog),'Images',len(photos),'Manual pages',sum(map(len,books)))

# Keep existing onboarding credits and images untouched when rebuilding the workshop.
credits=main/'assets/gear-sources.json'
sources=json.loads(credits.read_text()) if credits.exists() else {'首次引导':json.loads((shared/'首次引导/源文件/图源.json').read_text())}
sources['装备手册']=json.loads(read('图源.json'))
if not credits.exists() or sources!=json.loads(credits.read_text()):
    credits.write_text(json.dumps(sources,ensure_ascii=False,indent=2))
