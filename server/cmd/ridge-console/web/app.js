"use strict";

// No credentials in query strings, links or persistent browser storage.
const storageKey = "ridge.console.credential";
const fragment = new URLSearchParams(location.hash.slice(1));
if (location.hash) history.replaceState(null, "", location.pathname);
function rememberToken(value) {
  try {
    if (value) sessionStorage.setItem(storageKey, value);
    else sessionStorage.removeItem(storageKey);
  } catch { /* Private browser windows may disable storage. Keep this tab usable. */ }
}
function readToken() {
  try { return sessionStorage.getItem(storageKey) || ""; } catch { return ""; }
}
let token = fragment.get("token") || readToken();
fragment.delete("token");

const $ = id => document.getElementById(id);
const num = value => value.toLocaleString("zh-CN");
const dates = new Intl.DateTimeFormat("zh-CN", {
  timeZone:"Asia/Shanghai", year:"numeric",month:"2-digit",day:"2-digit",
  hour:"2-digit",minute:"2-digit",hourCycle:"h23"
});
const time = value => dates.format(new Date(value));
const stamp = () => time(Date.now()) + " 更新 · 北京时间";
const channelNames = {china:"国内版",preview:"预览版",play:"Google Play"};
const features = {
  publishing:["发布动态与评论","关闭后暂停发布，已有内容仍可查看。"],
  teamCreation:["创建车队","关闭后暂停创建，已有车队不受影响。"],
  cloudBackup:["轨迹备份","关闭后暂停上传新备份，已备份的轨迹保留。"],
  weather:["天气预报","控制应用中的天气查询入口。"]
};
let trailsUI = null;
const nav = {
  summary:["使用概况","/admin/overview",renderSummary],
  submissions:["路线投稿","/admin/route-submissions?offset=0",data=>showSubmissions(data,0)],
  trails:["车场路线","/admin/trails?offset=0",data=>trailsUI.showList(data,0)],
  control:["云控与更新","/admin/config",renderControl],
  moderation:["举报审核","/admin/reports",renderReports]
};
let page = "summary", busy = false, generation = 0, requestID = 0;
let savedConfig = null, channel = "china", dirty = false, blocked = false;
let reportView = "pending";
const reportOffsets = {pending:0,hidden:0}, reportPageSize = 100;
let overview, period = 30, sample = [], pointerIndex = -1, toastTimer;

function elem(tag, cls, text) {
  const node = document.createElement(tag);
  if (cls) node.className = cls;
  if (text !== undefined) node.textContent = text;
  return node;
}
function box(cls, ...children) {
  const node = elem("div", cls);
  node.append(...children);
  return node;
}
function button(text, cls, click) {
  const node = elem("button",cls,text);
  node.type = "button";
  node.addEventListener("click",click);
  return node;
}
function svg(tag, attrs, text) {
  const node = document.createElementNS("http://www.w3.org/2000/svg", tag);
  for (const [key,value] of Object.entries(attrs)) node.setAttribute(key,String(value));
  if (text !== undefined) node.textContent = text;
  return node;
}
function icon(name) {
  const node = svg("svg", {class:"icon","aria-hidden":true});
  node.append(svg("use",{href:"#"+name}));
  return node;
}
function empty(heading,note) {
  return box("empty",elem("b",null,heading),elem("small",null,note));
}
function setCount(count) {
  $("pending-count").textContent = count > 99 ? "99+" : num(count);
  $("pending-count").hidden = !count;
}
function toast(text) {
  clearTimeout(toastTimer);
  $("result").textContent = text;
  $("result").hidden = false;
  toastTimer = setTimeout(() => { $("result").hidden = true; },3600);
}
function notice(text,action) {
  $("notice").hidden = !text;
  $("notice").replaceChildren();
  if (text) {
    $("notice").append(elem("p",null,text));
    if (action) $("notice").append(action);
    $("notice").scrollIntoView({block:"nearest"});
  }
}
function ask(title,body,accept,details=[],danger=false) {
  const modal = $("confirm");
  if (modal.open) return Promise.resolve(false);
  $("dialog-title").textContent = title;
  $("dialog-summary").textContent = body;
  $("dialog-details").replaceChildren(...details);
  $("dialog-details").hidden = !details.length;
  $("accept").textContent = accept || "";
  $("accept").hidden = !accept;
  $("cancel").textContent = accept ? "取消" : "关闭";
  $("accept").className = danger ? "button danger" : "button primary";
  modal.classList.toggle("photo",!accept);
  modal.returnValue = "";
  return new Promise(resolve => {
    modal.addEventListener("close",() => {
      $("dialog-details").replaceChildren();
      resolve(modal.returnValue === "confirm");
    },{once:true});
    modal.showModal();
    $("dialog-details").scrollTop = 0;
  });
}
$("cancel").onclick = () => $("confirm").close();
$("accept").onclick = () => $("confirm").close("confirm");
function lock(reason = "") {
  ++generation;
  ++requestID;
  token = "";
  rememberToken("");
  if ($("confirm").open) $("confirm").close();
  $("login").reset();
  $("settings").reset();
  trailsUI?.reset();
  for (const id of ["history","versions","kpis","graph","reading","community","rows","install-stats","queue","channels","submissions"]) {
    $(id).replaceChildren();
  }
  clearPhotos();
  savedConfig = overview = null;
  sample = [];
  dirty = blocked = false;
  channel = "china";
  reportView = "pending";
  reportOffsets.pending = reportOffsets.hidden = 0;
  $("result").hidden = true;
  notice("");
  setCount(0);
  setBusy(false);
  $("console").hidden = true;
  $("entry").hidden = false;
  $("login-error").hidden = !reason;
  $("login-error").textContent = reason;
  $("token").focus();
}
function setBusy(value) {
  busy = value;
  $("reload").disabled = value;
  $("reload").querySelector("svg").classList.toggle("spin",value);
  document.querySelectorAll("nav button,#logout-button").forEach(n => {n.disabled = value;});
  $("settings").inert = value;
  $("channels").inert = value;
  $("history").inert = value;
  $("queue").inert = value;
  $("trails").inert = value;
  $("submissions").inert=value;
}
// Fetches can outlive a tab change. No automatic retry for any mutating request.
async function api(path, body, image = false) {
  const auth = generation;
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(),15000);
  try {
    const headers = {Authorization:"Bearer "+token};
    if (body) headers["Content-Type"]="application/json";
    const response = await fetch(path,{
      method:body ? "POST" : "GET", headers, credentials:"omit", cache:"no-store",
      mode:"same-origin", redirect:"error", referrerPolicy:"no-referrer",
      signal:controller.signal, body:body ? JSON.stringify(body) : undefined
    });
    if (auth !== generation) throw new Error();
    if (!response.ok) {
      if (response.status===401 || response.status===403) lock("管理令牌失效或无权访问。请从本机管理脚本重新打开。");
      const error = new Error();
      error.status=response.status;
      try { error.code=(await response.json()).error; } catch { /* Never print raw response bodies. */ }
      throw error;
    }
    if (image) {
      if (response.headers.get("Content-Type")?.split(";")[0]!=="image/jpeg") throw new Error();
      const blob=await response.blob();
      if (!blob.size || blob.size>1048576) throw new Error();
      return blob;
    }
    if (response.status===204) return;
    return await response.json();
  } finally { clearTimeout(timeout); }
}

function selectView(key) {
  if (page==="trails") trailsUI?.reset();
  page = key;
  $("result").hidden = true;
  $("entry").hidden = true;
  $("console").hidden = false;
  $("loading").hidden = true;
  $("title").textContent = nav[page][0];
  document.title = nav[page][0]+" · RIDGE";
  $("subtitle").textContent = "";
  notice("");
  for (const name of Object.keys(nav)) $(name).hidden=true;
  document.querySelectorAll("nav button").forEach(el => {
    if (el.dataset.page===page) el.setAttribute("aria-current","page");
    else el.removeAttribute("aria-current");
  });
  clearPhotos();
  window.scrollTo(0,0);
}
async function load(key,view=reportView,offset=reportOffsets[view]) {
  if (!token || busy) return;
  if (page==="trails" && key===page && !$("trails").hidden) return trailsUI.refresh();
  if ((page==="control" && dirty || page==="trails") && !await allowLeave()) return;
  const prior = key===page && !$(page).hidden;
  const req = ++requestID;
  if (!prior) selectView(key);
  notice("");
  $("loading").hidden=prior;
  setBusy(true);
  try {
    const data = key==="moderation" ? await readReports(view,offset,req) : await api(nav[key][1]);
    if (req!==requestID) return;
    nav[key][2](data);
    $(page).hidden=false;
    $("subtitle").textContent=stamp();
    rememberToken(token);
  } catch {
    if (req!==requestID) return;
    if (prior) {
      notice("读取失败，仍显示上次读取的内容。请检查管理连接。",button("重试","button",()=>load(key,view,offset)));
    } else {
      notice("无法读取数据。请检查本机管理连接后重试。",button("重试","button",()=>load(key,view,offset)));
    }
  } finally {
    if (req===requestID) {
      setBusy(false);
      $("loading").hidden=true;
    }
  }
}
async function allowLeave() {
  if (page==="trails") return trailsUI?.allowLeave() ?? true;
  if (page!=="control" || !dirty) return true;
  return ask("放弃未发布的修改？","离开后将重新加载已发布的设置。","放弃修改",[],true);
}
$("login").onsubmit = event => {
  event.preventDefault();
  token = $("token").value.trim();
  $("token").value = "";
  if (!token || !/^[\x21-\x7e]+$/.test(token)) return lock("请输入有效的管理令牌。");
  load("summary");
};
$("logout-button").onclick = async () => { if (await allowLeave()) lock(); };
document.querySelectorAll("nav button").forEach(el => el.onclick=() => {
  if (page!==el.dataset.page) load(el.dataset.page);
});
$("review-now").onclick=() => load("moderation","pending",0);
$("reload").onclick=() => load(page);
window.addEventListener("beforeunload",e=>{
  if (page==="control" && dirty || page==="trails" && trailsUI?.unsaved()) {e.preventDefault();e.returnValue="";}
});
window.addEventListener("pageshow",e=>{
  if (e.persisted && (!token || token!==readToken())) lock();
});

function metric(title,value,note,symbol) {
  return box("surface kpi",box("pair",elem("b",null,title),icon(symbol)),
    elem("b","num"+(value>=1000000 ? " wide":""),num(value)),elem("span","hint",note));
}
function renderSummary(data) {
  const span = data.since ? "自 "+data.since+" 起" : "按北京时间统计";
  $("kpis").replaceChildren(
    metric("注册账号",data.registered,"今日新增 "+num(data.newToday),"group"),
    metric("今日活跃",data.dau,"今日 00:00 至今","pulse"),
    metric("7 天活跃",data.wau,"最近 7 天去重账号","calendar"),
    metric("30 天活跃",data.mau,"最近 30 天去重账号","chart")
  );
  $("install-stats").replaceChildren(...[[data.installsToday,"今日"],[data.installs30,"近 30 天"]].map(
    ([value,label])=>box("",elem("b","num",num(value)),elem("small",null,label))));
  const versions = (data.versions || []).slice().sort((a,b)=>b.installs-a.installs || b.code-a.code);
  $("versions").replaceChildren();
  if (!versions.length) $("versions").append(empty("暂无版本数据","收到安装上报后在这里显示"));
  for (const item of versions) {
    const label = (channelNames[item.channel] || "未知渠道")+" · 版本号 "+item.code;
    const bar = elem("progress");
    bar.max=Math.max(1,data.installs30);
    bar.value=item.installs;
    bar.setAttribute("aria-label",label+"，"+item.installs+" 个安装");
    $("versions").append(box("version-row",box("pair",elem("span",null,label),elem("b","num",num(item.installs))),bar));
  }
  $("community").replaceChildren(...[
    ["动态",data.posts],["评论",data.comments],["车队",data.teams],["轨迹备份",data.backups],["待审内容",data.pending]
  ].map(([name,count],i)=>box("",elem("dt",null,name),elem("dd","num"+(i===4 && count?" alert":""),num(count)))));
  setCount(data.pending);
  $("definition").textContent = span+"统计活跃账号和安装。活跃账号按登录后成功使用在线功能的账号去重，访客不计入。统计开始前的活跃记录用横线表示。";
  overview=data;
  renderPeriod();
}
function renderPeriod() {
  for (const node of $("period").children) node.setAttribute("aria-pressed",Number(node.dataset.days)===period);
  sample = (overview.days || []).slice(-period);
  pointerIndex=sample.length-1;
  $("rows").replaceChildren(...sample.slice().reverse().map(d=>{
    const row=elem("tr"), observed=d.date>=overview.since;
    for (const cell of [d.date,observed?num(d.active):"—",num(d.joined),observed?num(d.installs):"—"]) row.append(elem("td",null,cell));
    return row;
  }));
  $("day-table").hidden=!sample.length;
  requestAnimationFrame(drawTrend);
}
for (const node of $("period").children) node.onclick=()=>{
  period=Number(node.dataset.days);
  renderPeriod();
};
const px = 34, right = 14;
function drawTrend() {
  const graph=$("graph"), w=graph.clientWidth, h=graph.clientHeight;
  if (!w || !h || !overview) return;
  graph.replaceChildren();
  graph.setAttribute("viewBox","0 0 "+w+" "+h);
  $("reading").replaceChildren();
  if (!sample.length){
    graph.append(svg("text",{x:w/2,y:h/2,"text-anchor":"middle"},"暂时没有每日记录"));
    return;
  }
  const peak=Math.max(1,...sample.map(d=>Math.max(d.joined,d.date>=overview.since?d.active:0)));
  const step=Math.pow(10,Math.floor(Math.log10(peak/4)));
  const ymax=4*Math.max(1,Math.ceil(peak/(4*step))*step);
  const x=i=>px+(w-px-right)*(sample.length===1 ? .5 :i/(sample.length-1));
  const y=v=>14+(h-41)*(1-v/ymax);
  const axisLabel=new Intl.NumberFormat("zh-CN",{notation:"compact",maximumFractionDigits:1});
  for(let i=0;i<=4;i++) {
    const val=i*ymax/4;
    graph.append(svg("line",{class:"guide",x1:px,y1:y(val),x2:w-right,y2:y(val)}));
    graph.append(svg("text",{x:px-6,y:y(val)+4,"text-anchor":"end"},axisLabel.format(val)));
  }
  const slots=Math.min(w<380?4:6,sample.length);
  for(let k=0;k<slots;k++) {
    const i=slots===1?0:Math.round(k*(sample.length-1)/(slots-1));
    graph.append(svg("text",{x:x(i),y:h-5,"text-anchor":slots>1 && k===slots-1?"end":"middle"},sample[i].date.slice(5).replace("-","/")));
  }
  const selected=sample[pointerIndex];
  graph.append(svg("line",{class:"cursor",x1:x(pointerIndex),y1:12,x2:x(pointerIndex),y2:h-24}));
  for (const [key,color] of [["joined","#426fc4"],["active","#1b6046"]]) {
    const observed=i=>key==="joined" || sample[i].date>=overview.since;
    const coords=sample.map((d,i)=>observed(i)?x(i)+","+y(d[key]):null).filter(Boolean);
    if (!coords.length) continue;
    if (key==="active"){
      const gradient=svg("linearGradient",{id:"fade",x1:0,y1:0,x2:0,y2:1});
      gradient.append(svg("stop",{offset:0,"stop-color":color,"stop-opacity":.17}),svg("stop",{offset:1,"stop-color":color,"stop-opacity":0}));
      graph.append(gradient,svg("polygon",{points:[...coords,x(sample.length-1)+","+y(0),x(sample.length-coords.length)+","+y(0)].join(" "),fill:"url(#fade)"}));
    }
    graph.append(svg("polyline",{class:"series",points:coords.join(" "),stroke:color}));
    if (coords.length===1 || observed(pointerIndex)) {
      const i=coords.length===1?sample.length-1:pointerIndex;
      graph.append(svg("circle",{class:"circle",cx:x(i),cy:y(sample[i][key]),r:4.5,fill:color}));
    }
  }
  if (!sample.some(d=>d.joined || (d.date>=overview.since && d.active))) {
    graph.append(svg("text",{x:(w+px)/2,y:h*.46,"text-anchor":"middle"},"所选日期暂无注册或活跃记录"));
  }
  $("reading").append(elem("b",null,selected.date),elem("span",null,"活跃 "+(selected.date>=overview.since?num(selected.active):"—")),elem("span",null,"新注册 "+num(selected.joined)));
}
function moveTo(i) {
  if (pointerIndex===i || !sample.length) return;
  pointerIndex=Math.min(sample.length-1,Math.max(0,i));
  drawTrend();
}
function pointAt(event) {
  const rect=$("plot").getBoundingClientRect();
  moveTo(Math.round((event.clientX-rect.left-px)*(sample.length-1)/(rect.width-px-right)));
}
$("plot").onpointermove=pointAt;
$("plot").onpointerdown=pointAt;
$("plot").onkeydown=e=>{
  if(e.key==="ArrowLeft" || e.key==="ArrowRight") {
    e.preventDefault();
    moveTo(pointerIndex+(e.key==="ArrowLeft"?-1:1));
  }
};
new ResizeObserver(()=>requestAnimationFrame(drawTrend)).observe($("plot"));

// Channel revisions are optimistic locks. Restoration copies settings into
// a new revision, always using the current revision as the expected base.
function current() { return savedConfig.current.find(row=>row.channel===channel); }
function values(row) {
  return {
    ...Object.fromEntries(Object.entries(features).map(([key,[label]])=>[label,row.features[key]?"开放":"暂停"])),
    "应用公告":row.notice, "版本名":row.update.name, "版本号":String(row.update.code),
    "更新地址":row.update.url, "最低建议版本号":String(row.update.minimum), "更新说明":row.update.notes
  };
}
function differences(oldRow,next) {
  const a=values(oldRow),b=values(next);
  return Object.entries(a).filter(([k,v])=>v!==b[k]).map(([k,v])=>[k,v,b[k]]);
}
function formValues() {
  return {
    ...current(),
    notice:$("announcement").value,
    features:Object.fromEntries(Object.keys(features).map(key=>[key,$("flag-"+key).checked])),
    update:{code:$("release-code").value,name:$("release-name").value,minimum:$("minimum").value,
            url:$("release-url").value,notes:$("release-notes").value}
  };
}
function setError(id,message) {
  $(id).setCustomValidity(message);
}
const playUrl="https://play.google.com/store/apps/details?id=cn.ridge.mtb";
function previewUrl(code) {return "https://trails.maplezhang.top/releases/ridge-"+code+".apk";}
function validate() {
  const row=formValues(), update=row.update;
  const changes=differences(current(),row);
  dirty=changes.length>0;
  const count=Array.from(row.notice).length, notesCount=Array.from(update.notes).length;
  $("notice-count").textContent=count+" / 160";
  $("notes-count").textContent=notesCount+" / 600";
  const unprintable=/[\u0000-\u0009\u000b-\u001f\u007f-\u009f\u202a-\u202e\u2066-\u2069\ud800-\udfff\ufffd]/u;
  const invalidText="请移除无法识别的字符或控制符。";
  setError("announcement",count>160?"公告不能超过 160 字。":unprintable.test(row.notice)?invalidText:"");
  setError("release-notes",notesCount>600?"更新说明不能超过 600 字。":unprintable.test(update.notes)?invalidText:"");
  setError("release-name",/^(0|[1-9]\d{0,3})(\.(0|[1-9]\d{0,3})){2}$/.test(update.name)?"":"请输入三段式版本名，每段 1 到 4 位数字，不要补零，例如 1.2.3。");
  const validCode=/^[1-9]\d{0,9}$/.test(update.code) && Number(update.code)<=2100000000;
  setError("release-code",validCode?"":"请输入 1 到 2100000000 之间的整数。");
  const validMinimum=/^(0|[1-9]\d{0,9})$/.test(update.minimum) && Number(update.minimum)<=Number(update.code);
  setError("minimum",!validMinimum?"请输入 0 到当前版本号之间的整数。":(!update.url && update.minimum!=="0"?"未填写更新地址时请填 0。":""));
  const urlOk=channel==="preview"?update.url===previewUrl(update.code):
      channel==="play"?update.url===playUrl:/^https:\/\/appgallery\.huawei\.com\/app\/C\d{1,20}$/.test(update.url);
  setError("release-url",update.url && !urlOk?"请按当前渠道的地址规则填写，或留空关闭更新提醒。":"");
  $("fill-url").hidden=channel==="china";
  $("fill-url").disabled=channel==="preview" && !validCode;
  $("undo").disabled=!dirty;
  $("publish").disabled=!dirty || blocked;
  $("draft-state").classList.toggle("dirty",dirty || blocked);
  $("draft-state").textContent=blocked?"发布前请先刷新并核对当前配置。":dirty?
    channelNames[channel]+" · "+changes.length+" 项修改尚未发布":"配置已同步 · 应用缓存 "+Math.round(row.ttlSeconds/60)+" 分钟";
}
function populate() {
  const row=current();
  for (const [key,[label,hint]] of Object.entries(features)) {
    const id="flag-"+key;
    if (!$(id)) {
      const field=elem("label","feature");
      const toggle=elem("input");
      toggle.type="checkbox";
      toggle.id=id;
      toggle.setAttribute("role","switch");
      toggle.setAttribute("aria-label",label);
      field.append(box("",elem("b",null,label),elem("small",null,hint)),toggle);
      $("features").append(field);
    }
    $(id).checked=row.features[key];
  }
  $("announcement").value=row.notice;
  $("release-name").value=row.update.name;
  $("release-code").value=row.update.code;
  $("release-url").value=row.update.url;
  $("minimum").value=row.update.minimum;
  $("release-notes").value=row.update.notes;
  $("update-help").textContent=channelNames[channel]+"渠道 · 更新地址留空时不提示升级。";
  const rules = {
    preview:"仅限已上传的 RIDGE 预览包。文件名中的版本号须与上方版本号一致。",
    play:"仅限 RIDGE 的 Google Play 应用详情页。",
    china:"仅限华为应用市场详情页，例如 https://appgallery.huawei.com/app/C123456。"
  };
  $("url-hint").textContent=rules[channel];
  validate();
}
function historyItem(row) {
  const record=elem("details"), title=elem("summary");
  const active=row.revision===current().revision;
  title.append("修订 "+row.revision+" · "+row.update.name+" ("+row.update.code+")",
    elem("small",null,time(row.publishedAt)+(row.notice?" · 含公告":"")));
  const list=elem("dl","preview");
  for (const [label,value] of Object.entries(values(row))) {
    list.append(box("",elem("dt",null,label),elem("dd",null,value || "未设置")));
  }
  record.append(title,list);
  const restore=button("恢复此版","button",async()=>{
    if (busy || blocked) return;
    if (dirty) {
      toast("先发布当前修改或点「还原」，再恢复历史设置。");
      return;
    }
    const prior=current();
    const next={...prior,notice:row.notice,features:row.features,update:row.update};
    await apply(next,row.revision);
  });
  if (active) return box("history-item",record,elem("span","badge","当前设置"));
  if (!differences(current(),row).length) return box("history-item",record,elem("span","badge neutral","与当前相同"));
  restore.disabled=blocked;
  return box("history-item",record,restore);
}
function setChannel() {
  const row=current();
  $("channels").replaceChildren(...Object.entries(channelNames).map(([key,label])=>{
    const tab=button(label,null,async()=>{
      if (busy || key===channel || !await allowLeave()) return;
      channel=key;
      setChannel();
    });
    tab.setAttribute("aria-pressed",String(key===channel));
    return tab;
  }));
  $("revision").textContent="当前修订号 "+row.revision+" · "+time(row.publishedAt)+" 发布";
  populate();
  const rows=[row,...(savedConfig.history || []).filter(item=>item.channel===channel && item.revision!==row.revision)];
  $("history").replaceChildren(...rows.map(historyItem));
}
function renderControl(data) {
  if (!Object.keys(channelNames).every(name=>data.current.some(row=>row.channel===name))) throw new Error();
  savedConfig=data;
  blocked=false;
  setChannel();
}
$("settings").oninput=validate;
$("fill-url").onclick=()=>{
  const field=$("release-url");
  field.value=channel==="preview"?previewUrl($("release-code").value):playUrl;
  validate();
  field.focus();
};
$("undo").onclick=async()=>{
  if (!await allowLeave()) return;
  populate();
};
$("settings").onsubmit=async e=>{
  e.preventDefault();
  if (busy || !dirty || blocked) return;
  validate();
  if (!$("settings").reportValidity()) return;
  const next=formValues();
  next.update.code=Number(next.update.code);
  next.update.minimum=Number(next.update.minimum);
  await apply(next);
};
function failWrite(error,configAction) {
  const stale=error.status===409 || error.status===404;
  const rejected=error.status===400 || error.status===422 || error.status===413;
  const text=stale?(configAction?"配置已被其他管理员修改。":"举报内容或状态已变化。"):
    configAction && error.code==="package_missing"?"未找到对应版本的预览安装包，请先上传并核对版本号。":
    rejected?(configAction?"配置未通过校验，请核对版本、更新地址和公告长度。":"未能处理这条举报。"):
    "未收到确认，请先刷新核对，避免重复提交。";
  if (!rejected) {
    blocked=true;
    if (configAction) {
      validate();
      $("history").querySelectorAll("button").forEach(el=>{el.disabled=true;});
    } else {
      $("queue").querySelectorAll(".actions button").forEach(el=>{el.disabled=true;});
    }
  }
  notice(text,rejected?null:button("刷新","button",()=>load(page)));
}
async function apply(next,restoreRevision) {
  const row=current(), changes=differences(row,next);
  if (!changes.length || busy || blocked) return;
  const edits=changes.map(([name,before,after])=>box("delta",
    elem("b",null,name),elem("div","old","原来　"+(before || "未设置")),elem("div","new","改为　"+(after || "未设置"))));
  const title=channelNames[channel]+(restoreRevision?" · 恢复修订 "+restoreRevision:" · 发布设置");
  const info="将修改 "+changes.length+" 项设置。仅影响此渠道，应用下次获取配置时生效。";
  if (!await ask(title,info,restoreRevision?"确认恢复":"确认发布",edits)) return;
  const auth=generation;
  setBusy(true);
  notice("");
  try {
    const updated=await api("/admin/config",next);
    if (generation!==auth) return;
    if (updated.channel!==channel || updated.revision===row.revision) throw new Error();
    savedConfig.current=savedConfig.current.map(item=>item.channel===channel?updated:item);
    savedConfig.history=[row,...(savedConfig.history || []).filter(item=>item.channel!==channel || item.revision!==row.revision)];
    setChannel();
    $("subtitle").textContent=stamp();
    toast(channelNames[channel]+"已发布 · 修订号 "+updated.revision);
  } catch (error) {
    if (generation===auth) failWrite(error,true);
  } finally {
    if (generation===auth) setBusy(false);
  }
}

// Moderation only retrieves photos for an opened report. Revoke every object
// URL on collapse, navigation, a successful decision, or credential loss.
const photos = new Map();
function clearPhotos() {
  for (const release of [...photos.values()]) release();
}
function photoList(report) {
  const group=elem("details");
  const title=elem("summary",null,"查看照片 · "+report.photos+" 张");
  const grid=box("photos");
  group.append(title,grid);
  let ticket=0;
  function release() {
    ++ticket;
    for (const img of grid.querySelectorAll("img")) URL.revokeObjectURL(img.src);
    grid.replaceChildren();
    photos.delete(group);
  }
  group.ontoggle=async()=>{
    release();
    if (!group.open || !group.isConnected) return;
    const id=ticket;
    photos.set(group,release);
    const progress=elem("small",null,"正在加载照片…");
    grid.append(progress);
    const active=()=>id===ticket && group.open && group.isConnected;
    for (let i=0;i<report.photos && active();i++) {
      const label="第 "+(i+1)+" 张照片";
      try {
        const blob=await api("/admin/reports/"+report.id+"/photos/"+i,undefined,true);
        if (!active()) return;
        const src=URL.createObjectURL(blob);
        const item=elem("img");
        item.alt=label;
        item.src=src;
        const open=button("",null,()=>{
          const preview=elem("img");
          preview.alt=label;
          preview.src=src;
          ask(label,"",null,[preview]);
        });
        open.title="放大"+label;
        open.append(item);
        grid.insertBefore(open,progress);
      } catch {
        if (active()) grid.insertBefore(elem("small",null,label+"读取失败，请收起后重试。"),progress);
      }
    }
    progress.remove();
  };
  return group;
}
const decisions={
  dismiss:["保留内容","保留这条内容并结束本次审核？","该内容仍对其他骑友可见。"],
  hide:["下架","下架这条内容？","内容将对骑友隐藏。可在「已下架」中恢复。"],
  restore:["恢复展示","恢复这条内容？","内容将重新对骑友可见。"]
};
async function decide(report,action) {
  if (busy || blocked) return;
  const [label,title,message]=decisions[action];
  const info=(report.comment?"评论":"动态")+" #"+report.id+" · "+report.count+" 人举报";
  if (!await ask(title,message,"确认"+label,[elem("p","hint",info),elem("p","review-content",report.body)],action==="hide")) return;
  const auth=generation;
  setBusy(true);
  notice("");
  try {
    await api("/admin/reports",{id:report.id,count:report.count,action});
    if (generation!==auth) return;
    blocked=true;
    $("queue").querySelectorAll(".actions button").forEach(el=>{el.disabled=true;});
    toast("已处理 · "+label);
  } catch (error) {
    if (generation===auth) failWrite(error,false);
    return;
  } finally {
    if (generation===auth) setBusy(false);
  }
  // Re-read server state. Hiding a top-level post may also affect comments.
  await load("moderation");
}
function reportCard(report) {
  const card=elem("article","surface report");
  const meta=box("pair",box("cluster",elem("span","badge "+(report.hidden?"neutral":"warn"),report.comment?"评论":"动态"),
    elem("b",null,"#"+report.id)),elem("span","hint",time(report.createdAt)+" 发布"));
  card.append(meta,elem("p","review-content",report.body));
  if (report.photos>0) card.append(photoList(report));
  const actions=box("cluster");
  for (const action of report.hidden?["restore"]:["dismiss","hide"]) {
    const option=button(decisions[action][0],"button"+(action==="hide"?" danger":""),()=>decide(report,action));
    option.disabled=blocked;
    actions.append(option);
  }
  card.append(box("pair actions",elem("b",null,num(report.count)+" 人举报"),actions));
  return card;
}
// Read both totals from the same snapshot as the records. If a decision or
// another reviewer emptied this page, retrieve the last remaining page.
async function readReports(view,offset,req) {
  for (let attempt=0;attempt<3;attempt++) {
    const data=await api(nav.moderation[1]+(offset?"?offset="+offset:""));
    if (req!==requestID) return;
    const totals={pending:data.pendingTotal,hidden:data.hiddenTotal};
    if (!Object.values(totals).every(n=>Number.isSafeInteger(n) && n>=0)
        || !Array.isArray(data.reports) || !data.reports.every(r=>typeof r.id==="string" && /^[1-9]\d{0,18}$/.test(r.id)
        && typeof r.body==="string" && typeof r.hidden==="boolean" && typeof r.comment==="boolean"
        && Number.isFinite(Date.parse(r.createdAt)) && Number.isInteger(r.photos) && r.photos>=0 && r.photos<=9
        && Number.isSafeInteger(r.count) && r.count>=0)) throw new Error();
    if (offset && offset>=totals[view]) {
      offset=attempt===0 ? Math.max(0,Math.floor((totals[view]-1)/reportPageSize)*reportPageSize) : 0;
      continue;
    }
    const records=data.reports.filter(r=>r.hidden===(view==="hidden"));
    if (records.length!==Math.min(reportPageSize,totals[view]-offset)) throw new Error();
    return {view,offset,totals,records};
  }
  throw new Error();
}
function reportPager(view,offset,total) {
  const prev=button("上一页","button",()=>load("moderation",view,offset-reportPageSize));
  const next=button("下一页","button",()=>load("moderation",view,offset+reportPageSize));
  prev.disabled=!offset;
  next.disabled=offset+reportPageSize>=total;
  const number=elem("span","hint",num(offset/reportPageSize+1)+" / "+num(Math.ceil(total/reportPageSize))+" 页");
  return box("cluster pager",prev,number,next);
}
function renderReports({view,offset,totals,records}) {
  clearPhotos();
  const moved=reportView!==view || offset!==reportOffsets[view];
  reportView=view;
  reportOffsets[view]=offset;
  blocked=false;
  const group=box("group");
  group.setAttribute("role","group");
  group.setAttribute("aria-label","审核状态");
  for (const [value,name] of [["pending","待处理"],["hidden","已下架"]]) {
    const tab=button(name+" "+num(totals[value]),null,()=>{
      if (view!==value) load("moderation",value);
    });
    tab.setAttribute("aria-pressed",String(view===value));
    group.append(tab);
  }
  const tabs=box("cluster tabs",group);
  const paged=totals[view]>reportPageSize;
  if (paged) tabs.append(reportPager(view,offset,totals[view]));
  $("queue").replaceChildren(tabs);
  if (!records.length) {
    $("queue").append(empty(view==="pending"?"没有待处理的举报":"没有已下架的内容",
      view==="pending"?"新收到的举报会在刷新后显示。":"下架后可以在这里重新审核。"));
  } else {
    $("queue").append(...records.map(reportCard));
  }
  if (paged && records.length>4) $("queue").append(reportPager(view,offset,totals[view]));
  setCount(totals.pending);
  if (moved) window.scrollTo(0,0);
}

// A small set of topographic contours uses the RIDGE app's own mark and palette.
for (let i=0;i<28;i++) {
  $("contours").append(svg("path",{
    d:"M-20 "+(380-i*9)+"c54 -60 87 -12 113 -73s-8 -81 44 -103 64 -5 120 -70",
    stroke:"currentColor",fill:"none","stroke-width":i%5===0 ? 1.4 : .75,
    transform:"rotate("+(-i*.36)+" 120 280)"
  }));
}
if (token) load("summary");
else lock();

// Keep coordinates inside the console. No map tiles, third-party requests or geocoding.
function routePreview(points) {
  const plot=elem("canvas","submission-plot");
  plot.width=800; plot.height=310;
  const pen=plot.getContext("2d");
  const lon=points.map(p=>p[1]*Math.cos(points[0][0]*Math.PI/180000000));
  const lat=points.map(p=>p[0]);
  const x0=Math.min(...lon),y0=Math.min(...lat);
  const dx=Math.max(...lon)-x0,dy=Math.max(...lat)-y0;
  const scale=Math.min(760/Math.max(dx,1),270/Math.max(dy,1));
  const x=i=>400+(lon[i]-x0-dx/2)*scale, y=i=>155-(lat[i]-y0-dy/2)*scale;
  pen.strokeStyle="#208368";pen.lineWidth=4;pen.lineJoin="round";pen.beginPath();
  points.forEach((_,i)=>pen.lineTo(x(i),y(i)));pen.stroke();
  for(const i of [0,points.length-1]){
    pen.fillStyle=i?"#bd5228":"#167056";pen.beginPath();pen.arc(x(i),y(i),8,0,Math.PI*2);pen.fill();
  }
  const coords=p=>p.map(v=>(v/1e6).toFixed(6)).join(", ");
  return box("stack",plot,elem("small",null,"起点 "+coords(points[0])+"　终点 "+coords(points.at(-1))+"　·　"+points.length+" 个定位点"));
}
async function updateSubmissions(offset,body) {
  if(busy || !token || page!=="submissions")return;
  const auth=generation;
  setBusy(true);notice("");
  try {
    if(body)await api("/admin/route-submissions",body);
    if(auth!==generation)return;
    const data=await api("/admin/route-submissions?offset="+offset);
    if(auth!==generation)return;
    showSubmissions(data,offset);
    if(body)toast("审核结果已保存");
  }catch{
    if(auth===generation)notice("操作未确认，请刷新列表核对状态。",button("刷新","button",()=>load("submissions")));
  }finally{if(auth===generation)setBusy(false);}
}
function showSubmissions({items},offset) {
  const list=$("submissions");
  list.replaceChildren(elem("p","hint","优先显示待审核的投稿。请核实公开授权、道路通行条件、名称与隐私，图形仅用于核对走向。"));
  const labels={road:"公路",greenway:"绿道",mountain:"山地",tour:"长途"};
  const stages={pending:"待审核",returned:"已退回",published:"已发布",withdrawn:"已撤回"};
  for(const row of items){
    const card=box("surface stack",box("pair",elem("b",null,row.name),elem("span","badge",stages[row.stage])),
      elem("span",null,[row.city,labels[row.category],(row.meters/1000).toFixed(2)+" km","难度 "+row.difficulty+"/5"].join(" · ")));
    if(row.points)card.append(routePreview(row.points));
    if(row.reason)card.append(elem("p",null,row.reason));
    const reason=elem("input");
    reason.placeholder="退回时填写原因，投稿人可见";reason.maxLength=200;
    const decide=(action,title,prompt)=>button(title,action==="publish"?"button primary":"button",async()=>{
      if(action==="return"&&!reason.value.trim()){reason.focus();return;}
      if(await ask(title+" · "+row.name,prompt,title,[],action==="withdraw"))
        await updateSubmissions(0,{id:row.id,action,reason:action==="return"?reason.value.trim():"",confirmed:true});
    });
    if(row.stage==="pending")card.append(reason,box("pair",
      decide("return","退回","退回后删除投稿轨迹，保留退回原因。"),
      decide("publish","确认发布","我已核实授权与隐私。名称、城市、难度、类型及图中路线将向所有人公开。")));
    if(row.stage==="published")card.append(decide("withdraw","撤回路线","路线将从公开目录移除。已保存的私人副本不受影响。"));
    list.append(card);
  }
  if(!items.length)list.append(empty("暂无投稿","有新的路线投稿后，可在这里审核。"));
  const pager=box("pair");
  if(offset>0)pager.append(button("上一页","button",()=>updateSubmissions(offset-10)));
  if(items.length===10)pager.append(button("下一页","button",()=>updateSubmissions(offset+10)));
  list.append(pager);
}
