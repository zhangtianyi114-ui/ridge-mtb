#!/usr/bin/env python3
"""Build a self-contained, image-free RIDGE store gear page. No network or SDK."""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import re
import tempfile

HERE = Path(__file__).resolve().parent
PROJECT = HERE.parents[1]
SOURCE = PROJECT / "app/src/main/assets/gear/index.html"
STAMP = b"\n<!-- RIDGE store gear v1 sha256="
BRANDS = {
    "www.srsuntour.com", "www.sram.com", "si.shimano.com", "tech.ridefox.com",
    "www.santacruzbicycles.com", "trailhead.rockshox.com", "www.specialized.com",
}


class BuildError(ValueError):
    """The source or destination no longer satisfies the store build contract."""


class Page:
    """Fail closed if a preview edit changes an anchor or moves a block."""
    def __init__(self, content: str):
        self.html = content

    def change(self, before: str, after: str, count: int = 1):
        if self.html.count(before) != count:
            raise BuildError(f"装备页锚点已变化，请复核 {before[:48]!r}")
        self.html = self.html.replace(before, after)

    def block(self, start: str, end: str, content: str = ""):
        if self.html.count(start) != 1 or self.html.count(end) != 1:
            raise BuildError(f"无法定位装备页区间 {start!r} 至 {end!r}")
        i, j = self.html.index(start), self.html.index(end)
        if i >= j:
            raise BuildError(f"装备页区间顺序已变化 {start!r} 至 {end!r}")
        self.html = self.html[:i] + content + self.html[j:]

    def read_json(self, key: str):
        lines = re.findall(r"^const " + key + r"=(.+);$", self.html, re.M)
        if len(lines) != 1:
            raise BuildError(f"未找到唯一的数据项 {key}")
        return json.loads(lines[0])


def js_value(value) -> str:
    return json.dumps(value, ensure_ascii=False, separators=(",", ":")).replace("<", r"\u003c")


def replace_catalog(page: Page):
    catalog = page.read_json("catalog")
    manual = page.read_json("manual")
    categories = re.findall(r"^const categories=\{(.+)\}$", page.html, re.M)
    if len(categories) != 1:
        raise BuildError("未找到装备分类")
    names = re.findall(r"(?:^|,)(\w+):'[^']+'", categories[0])
    if len(set(names)) != 16 or len(names) != 16:
        raise BuildError("预览版分类已变化，请复核部位示意图")
    if not manual[5].startswith("https://si.shimano.com/") or not manual[5].endswith(".pdf"):
        raise BuildError("后拨手册地址已变化")
    for item in catalog:
        item.pop("imgs", None)
        if item.keys() - {"id", "code", "brand", "name", "tag", "spec", "url", "draw"}:
            raise BuildError(f"请检查新增字段 {item['id']}")
    page.block("const catalog=", "const $=s=>",
               f"const catalog={js_value(catalog)};\nconst shimanoUrl={js_value(manual[5])};\n")
    page.block("const categories=", "const kind=",
               f"const categories={js_value(names)}\n")
    page.change("Object.keys(categories)", "categories", 2)
    page.change("product(categories[tag])", "product(tag)")
    page.block("const knownPictures=", "const popularTags=")
    page.change("spec:{},imgs:[],code:", "spec:{},code:")
    page.change(" r.idx=directory.length",
                " r.hasSpecs=r.type!=='备件'&&Object.keys(r.spec).length>0\n r.idx=directory.length")
    page.block(" r.hot=highlight.indexOf", " directory.push(r);byId.set(r.id,r)",
               " r.hot=highlight.indexOf(r.id)\n"
               " r.rank=r.hot>=0?r.hot:r.hasSpecs?30:r.type==='手册'?50+(r.section||0):70\n")
    page.change("photo catalog", "featured catalog")
    page.block(",imgs:id==='2979'", "\n}\nfor(const [k,name]of Object.entries(data[2])", "})")
    page.block("imgs:k==='v-10-8-my25'", "spec:k==='v-10-8-my25'")
    page.change("图示车型", "参考车型")
    page.change("r.imgs.length?product(r.imgs[0],'thumb'):examplePicture(r)", "examplePicture(r)")
    page.change("+(r.diagram&&r.imgs.length?' · 手册插图':'')", "")


def replace_views(page: Page):
    # Remove preview-specific UI first, so replacements can reuse the same names.
    page.block("function hero(garage=false)", "function home()")
    page.block("function workshopLink()", "function fitLinks(r)")
    page.block("function book()", "function detail()")
    page.block("function showPicture(index)", "page.addEventListener('change'")
    page.block(" if(act==='pic')", " if(act==='save'||act==='mount')",
               " if(act==='zoom')return zoomPart(byId.get(state.id))\n")
    page.block(" if(key==='next'||key==='prev')", "})\ndocument.addEventListener('keydown'")
    page.change(",pic:0", "")
    page.change("product(r.imgs[0])", "product(categoryOf(r))", 2)
    page.change("photo(r.imgs[0],r.name)", "diagram(r.tag)")
    page.change("section('查看产品',btn('photos','全部有图型号'", "section('常用型号',btn('specs','查看有规格的型号'")
    page.change("act==='photos'", "act==='specs'")
    page.change("state.images&&!r.imgs.length", "state.withSpecs&&!r.hasSpecs")
    page.change("||!r.imgs.length", "", 2)
    page.change("images", "withSpecs", 8)
    page.change("只看有图", "只看有规格")
    page.change("r.type==='手册'?'技术手册':'配件资料'",
                "r.type==='手册'?'技术手册':r.type==='整车'?'车型资料':'配件资料'")
    page.change("'车把','控制器','整车'", "'前拨','车把','功率计','控制器','电池','整车'", 2)

    page.change("离线可读", "联网打开")
    page.change("可离线阅读", "联网打开")
    page.change("离线阅读", "联网打开", 2)
    page.change("查看标识位置实拍图','三拓官方图示 · 离线手册", "查看前叉序列号位置','联网打开三拓官方 PDF")
    page.change("object('1')", "serialUrl", 2)
    page.change("看后胆的序列号位置'", "查看后胆序列号位置','联网打开三拓官方 PDF'")
    page.block("""'<img class="guidepic" src="'+object('scene-giantxb2')""",
               "<p class=\"fine\">后胆位于", "product('后胆','guideArt')+'")
    page.block("""'<img class="guidepic" src="'+object('scene-giantxc3')""",
               "<p class=\"fine\">后拨就在", "product('后拨','guideArt')+'")
    page.change("img-src 'self' blob: data:", "img-src data:")
    page.change('aria-label="放大图片"', 'aria-label="放大示意图"')
    page.block("function object(k)", "const header=", (HERE / "parts.js").read_text(encoding="utf-8") + "\n")
    page.change("</style>", (HERE / "store.css").read_text(encoding="utf-8") + "</style>")


def validate(html: str):
    forbidden = (
        "imagePaths", "imgs", "santa-v10", "biggiant", "scene-giant", "img-sram", "img-sf",
        "foxtune", "foxair", "foxfloat", "/manual/", "厂商产品图", "手册插图", "离线",
        "showPicture(", "state.pic", "object(", "photo(", "data:image/", "base64,iVBOR",
        "http://", "<iframe", "<object", "<embed", "<image ", "<script ", "srcset=",
    )
    lowered = html.lower()
    for token in forbidden:
        if token.lower() in lowered:
            raise BuildError(f"生成页面含未允许的内容 {token!r}")
    if re.search(r"\burl\s*\(|\.(?:png|jpe?g|webp|gif|avif|bmp|svg)\b", html, re.I):
        raise BuildError("页面含外部图片引用")
    if set(re.findall(r"https://([^/\s\"']+)", html)) - BRANDS:
        raise BuildError("新增厂商域名需先核实")
    if lowered.count("<img") != 1 or html.count("""<img src="'+custom+'" alt="我的单车">""") != 1:
        raise BuildError("仅允许车库内用户自行选择的照片")
    for token in ("default-src 'none'; img-src data:;", 'href="/exit"', "window.ridgeBack=",
                  "ridge.workshop.photo.v2", "ridge.workshop.bike.v1", "ridge.workshop.build.v1",
                  "function bikeArt(", "function diagram(", "const data=", "const catalog="):
        if html.count(token) != 1:
            raise BuildError(f"生成页面缺失或重复 {token!r}")


def render() -> bytes:
    page = Page(SOURCE.read_text(encoding="utf-8"))
    replace_catalog(page)
    replace_views(page)
    validate(page.html)
    data = page.html.rstrip().encode("utf-8")
    return data + STAMP + hashlib.sha256(data).hexdigest().encode() + b" -->\n"


def is_ours(path: Path) -> bool:
    if path.is_symlink() or not path.is_file():
        return False
    data, stamp, digest = path.read_bytes().rpartition(STAMP)
    return bool(stamp) and digest == hashlib.sha256(data).hexdigest().encode() + b" -->\n"


def target_path(out: Path) -> Path:
    out = out.absolute()
    if ".." in out.parts or any(p.is_symlink() for p in (out, *out.parents)):
        raise BuildError("输出路径不能包含符号链接或上级目录跳转")
    src = PROJECT / "app/src"
    if out == src or src in out.parents or out in SOURCE.parents:
        raise BuildError("输出路径与项目源目录冲突")
    child = out / "gear"
    target = child / "index.html"
    if out.exists():
        if not out.is_dir():
            raise BuildError("输出路径不是目录")
        entries = list(out.iterdir())
        if entries and (entries != [child] or child.is_symlink() or not child.is_dir()
                        or list(child.iterdir()) != [target] or not is_ours(target)):
            raise BuildError("只允许空目录或未经改动的专用生成目录")
    return target


def generate(out: Path) -> Path:
    dest = target_path(out)
    data = render()
    if dest.exists() and dest.read_bytes() == data:
        return dest
    dest.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=dest.parent, delete=False) as temp:
        path = Path(temp.name)
        try:
            temp.write(data)
            temp.flush()
            path.chmod(0o644)
            path.replace(dest)
        finally:
            path.unlink(missing_ok=True)
    return dest


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", required=True, type=Path, help="专用的 assets 输出目录")
    try:
        dest = generate(parser.parse_args().out)
    except (OSError, ValueError, IndexError, KeyError) as error:
        parser.error(str(error))
    print(f"{dest}  {dest.stat().st_size} bytes  SHA-256 {hashlib.sha256(dest.read_bytes()).hexdigest()}")


if __name__ == "__main__":
    main()
