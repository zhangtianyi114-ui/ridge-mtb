"use strict";

// Retain the selected file only in the current form. The public-facing
// preview is rendered exclusively from the server's normalized points.
trailsUI=(()=>{
  const root=$("trails"), path="/admin/trails", size=30;
  const stages={draft:"草稿",published:"已发布",withdrawn:"已撤回"};
  const conditions={unknown:"待确认",open:"开放",closed:"关闭"};
  const idPattern=/^[1-9]\d{0,18}$/;
  const texts={park:60,name:100,city:60,description:2000,permission:200,advisory:240};
  let current=null, start=0, dirtyForm=false, locked=false;
  const unsaved=()=>dirtyForm;
  const allowLeave=async()=>!dirtyForm || ask("放弃未保存的修改？","离开后需要重新填写这次修改的内容。","放弃修改",[],true);
  function reset(){
    start=0;
    current=null;
    dirtyForm=locked=false;
    root.replaceChildren();
  }
  function show(row,...children){
    current=row;
    dirtyForm=locked=false;
    root.replaceChildren(...children);
    notice("");
    $("result").hidden=true;
    $("subtitle").textContent=stamp();
    window.scrollTo(0,0);
  }
  function expired(date) {
    return date<new Date(Date.now()+8*3600000).toISOString().slice(0,10);
  }
  function validateRow(r,detail=false){
    if (typeof r.id!=="string" || !idPattern.test(r.id) || !Number.isSafeInteger(r.revision) || r.revision<1 ||
      !Object.hasOwn(stages,r.stage) || !Object.hasOwn(conditions,r.status) ||
      !Number.isInteger(r.difficulty) || r.difficulty<1 || r.difficulty>5 ||
      !Number.isInteger(r.samples) || r.samples<2 || r.samples>5000 ||
      !Number.isFinite(r.distanceM) || r.distanceM<0 || !Number.isInteger(r.ascentM) ||
      !/^\d{4}-\d{2}-\d{2}$/.test(r.expires) || !Number.isFinite(Date.parse(r.updatedAt)) ||
      !Object.keys(texts).every(k=>typeof r[k]==="string")) throw new Error();
    if (detail && (!Array.isArray(r.points) || r.points.length!==r.samples ||
      !r.points.every(p=>Array.isArray(p) && p.length===3 && Number.isSafeInteger(p[0]) &&
      Number.isSafeInteger(p[1]) && Math.abs(p[0])<=90000000 && Math.abs(p[1])<=180000000 &&
      (p[2]===null || Number.isSafeInteger(p[2]))))) throw new Error();
  }
  async function read(offset,id){
    if (busy || !token || (dirtyForm && !await allowLeave())) return;
    const req=++requestID;
    notice("");
    setBusy(true);
    try {
      if (id) {
        const data=await api(path+"/"+id);
        if (requestID!==req) return;
        if (data.id!==id) throw new Error();
        showDetail(data);
      } else {
        let data=await api(path+"?offset="+offset);
        if (requestID!==req) return;
        if (offset && offset>=data.total) {
          offset=0;
          data=await api(path+"?offset=0");
        }
        if (requestID===req) showList(data,offset);
      }
    } catch(e) {
      if (requestID===req) notice(e.status===404?"路线已不存在，请返回列表。":"读取失败，仍保留当前内容。",
        button(e.status===404?"返回列表":"重试","button",()=>e.status===404?read(0):read(offset,id)));
    } finally {
      if (requestID===req) setBusy(false);
    }
  }
  const refresh=()=>read(start,current?.id);
  const distance=m=>m<1000?num(m)+" 米":(m/1000).toFixed(2)+" 公里";
  const summary=r=>distance(r.distanceM)+" · 爬升 "+num(r.ascentM)+" 米 · 难度 "+r.difficulty+" 级";
  const labels=r=>box("cluster",
    elem("span","badge"+(r.stage==="published"?"":" neutral"),stages[r.stage]),
    elem("span","badge "+(r.status==="closed"?"danger":r.status==="unknown"?"warn":""),conditions[r.status]),
    ...(expired(r.expires)?[elem("span","badge danger","授权已过期")]:[]));
  function pager(offset,total){
    const prev=button("上一页","button",()=>read(offset-size));
    const next=button("下一页","button",()=>read(offset+size));
    prev.disabled=offset===0;
    next.disabled=offset+size>=total;
    return box("cluster pager",prev,elem("span","hint",num(offset/size+1)+" / "+num(Math.ceil(total/size))+" 页"),next);
  }
  function showList(data,offset){
    const {total,items}=data;
    if (!Array.isArray(items) || !Number.isSafeInteger(total) || total<0 ||
        items.length!==Math.max(0,Math.min(size,total-offset))) throw new Error();
    items.forEach(r=>validateRow(r));
    start=offset;
    const heading=box("pair trail-header",box("",elem("h2",null,"全部路线 · "+num(total)),
      elem("p","hint","包含草稿、已发布和已撤回的路线。")),button("新增路线","button primary",()=>edit(null)));
    const list=box("surface trail-list");
    for (const r of items){
      const go=button("查看","button",()=>read(offset,r.id));
      go.setAttribute("aria-label","查看 "+r.name);
      list.append(box("trail-row",
        box("trail-text",elem("h3",null,r.name),elem("p","hint",r.city+" · "+r.park),elem("small",null,summary(r))),
        box("trail-text",labels(r),elem("p","hint",time(r.updatedAt)+" 更新")),go));
    }
    if (!items.length) list.append(empty("还没有车场路线","请先向车场取得授权和连续轨迹文件，再新增路线。"));
    show(null,heading,list,...(total>size?[pager(offset,total)]:[]));
  }
  function routeShape(r) {
    const pathView=svg("svg",{viewBox:"0 0 480 242",role:"img","aria-label":"路线形状，圆点为起点，方块为终点，图上方为北"});
    let lon=r.points[0][1]/1e6;
    const points=r.points.map(([la,lo])=>{
      lon+=((lo/1e6-lon+540)%360)-180;
      return [lon,la/1e6];
    });
    const xs=points.map(p=>p[0]), ys=points.map(p=>p[1]);
    const x0=Math.min(...xs),x1=Math.max(...xs),y0=Math.min(...ys),y1=Math.max(...ys);
    const scaleX=Math.cos((y0+y1)*Math.PI/360);
    const scale=Math.min(416/Math.max((x1-x0)*scaleX,1e-12),188/Math.max(y1-y0,1e-12));
    const xy=points.map(([x,y])=>[240+(x-(x0+x1)/2)*scale*scaleX,121-(y-(y0+y1)/2)*scale]);
    const line=xy.map(p=>p.map(n=>n.toFixed(2)).join(",")).join(" ");
    for (const [color,width] of [["#fff",10],["#1b6046",5]]) {
      pathView.append(svg("polyline",{points:line,stroke:color,"stroke-width":width,"stroke-linecap":"round","stroke-linejoin":"round",fill:"none"}));
    }
    const [a,b]=xy[0],[x,y]=xy[xy.length-1];
    pathView.append(svg("circle",{cx:a,cy:b,r:9,fill:"#1b6046",stroke:"white","stroke-width":3}),
      svg("rect",{x:x-5.5,y:y-5.5,width:11,height:11,rx:1.5,fill:"#426fc4",stroke:"white","stroke-width":2}),
      svg("text",{x:456,y:24,"text-anchor":"middle",fill:"#5a6a61","font-size":14},"北"));
    return box("trail-map",pathView,box("legend cluster",elem("span",null,"起点"),elem("span",null,"终点"),
      elem("small",null,"轨迹示意 · "+num(r.samples)+" 点")));
  }
  function back(){
    return button("‹ 返回路线列表","link",()=>read(start));
  }
  function checkText(r){
    if (r.status==="unknown") return "开放情况待确认，请向车场核对后再更新。";
    return r.checkedAt && Number.isFinite(Date.parse(r.checkedAt)) ?
      "状态更新时间 "+time(r.checkedAt)+" · 北京时间" : "尚无状态更新时间";
  }
  function detailPanel(row){
    const title=box("trail-text",labels(row),elem("h2",null,row.name),elem("p","hint",row.city+" · "+row.park));
    return box("surface trail-preview",title,routeShape(row),elem("b",null,summary(row)),
      elem("p","trail-copy",row.description||"未填写路线介绍"),elem("p","hint","修订 "+row.revision+" · "+time(row.updatedAt)+" 更新"));
  }
  function showDetail(r){
    validateRow(r,true);
    const published=r.stage==="published", overdue=expired(r.expires);
    const info=box("surface trail-panel",elem("h2",null,"授权信息"),
      elem("p",overdue?"field-error":"",overdue?"授权已于 "+r.expires+" 到期":"有效至 "+r.expires+"（北京时间）"),
      elem("p","trail-copy",r.permission),elem("small",null,"凭证备注仅管理人员可见。"));
    const controls=box("cluster trail-actions");
    if (published){
      controls.append(button("撤回路线","button danger",()=>confirmStage(r,"withdraw")));
      info.append(elem("small",null,"需要更换轨迹、修改资料或续期时，请先撤回路线。"));
    } else {
      const publish=button("核对并发布","button primary",()=>confirmStage(r,"publish"));
      publish.disabled=overdue;
      controls.append(button("编辑草稿","button",()=>edit(r)),publish);
      if (overdue) info.append(elem("small","field-error","请在编辑草稿时更新授权后再发布。"));
    }
    info.append(controls);
    const condition=published && !overdue ? conditionForm(r) :
      box("surface trail-panel",elem("h2",null,"开放情况 · "+conditions[r.status]),
        elem("p","trail-copy",r.advisory||"未填写状态说明"),
        elem("small",null,published?"授权已过期，路线已停止展示。请先撤回并更新授权。":checkText(r)));
    show(r,box("pair",back(),elem("span","hint","路线编号 "+r.id)),
      box("columns trail-columns",detailPanel(r),box("stack",condition,info)));
  }
  async function confirmStage(r,action){
    if (busy || locked) return;
    const publish=action==="publish";
    if (publish && expired(r.expires)) return notice("授权已过期，请先更新授权。");
    if (!publish && dirtyForm && !await allowLeave()) return;
    const details=[elem("b",null,r.city+" · "+r.park+" · "+r.name),elem("p",null,summary(r))];
    if (publish) details.push(elem("p","trail-copy","开放情况 · "+conditions[r.status]+"\n"+r.advisory),
      elem("p","trail-copy","授权有效至 "+r.expires+"\n"+r.permission));
    const message=publish?"请确认已取得车场的公开展示授权，轨迹、难度和开放情况与车场提供的信息一致。":"撤回后骑友将无法从车场路线列表中查看这条路线。";
    if (await ask(publish?"发布这条路线？":"撤回这条路线？",message,publish?"确认发布":"确认撤回",details,!publish)) {
      await write({action,id:r.id,revision:r.revision,confirmed:true});
    }
  }
  function field(name,title,value,kind="text",hint="",choices=null) {
    const tag=kind==="select" || kind==="textarea"?kind:"input";
    const input=elem(tag);
    input.id="trail-"+name;
    input.name=name;
    input.required=!["description","advisory"].includes(name);
    input.autocomplete="off";
    if (tag==="input") input.type=kind;
    if (choices) {
      for (const [key,text] of Object.entries(choices)) input.add(new Option(text,key));
    }
    if (kind==="textarea") input.rows=name==="description"?5:3;
    if (kind==="file") {
      input.accept=".gpx,application/gpx+xml";
      input.required=!value;
    } else input.value=value??"";
    if (kind==="number"){
      input.min="0";
      input.max="50000";
      input.step="1";
      input.inputMode="numeric";
    }
    if (kind==="date") {
      input.min="0001-01-01";
      input.max="9999-12-31";
    }
    const label=elem("label",null,title);
    label.htmlFor=input.id;
    const hintNode=elem("small",null,hint);
    hintNode.id=input.id+"-hint";
    if (hint) input.setAttribute("aria-describedby",hintNode.id);
    const wrapper=box("trail-field",label,input);
    if (hint) wrapper.append(hintNode);
    const limit=texts[name];
    if (limit) {
      const count=elem("small","trail-counter");
      label.append(count);
      input.maxLength=limit*2;
      const update=()=>{
        const clean=input.value.trim();
        const length=Array.from(clean).length;
        count.textContent=num(length)+" / "+num(limit);
        input.setCustomValidity(length>limit?"最多填写 "+num(limit)+" 字。":
          input.required && !clean?"请填写"+title+"。":
          /[\u0000-\u0009\u000b-\u001f\u007f-\u009f\u202a-\u202e\u2066-\u2069\ud800-\udfff\ufffd]/u.test(clean)?
          "请移除无法识别的字符或控制符。":"");
      };
      input.addEventListener("input",update);
      update();
    }
    return wrapper;
  }
  function statusFields(r){
    const status=field("status","开放情况",r?.status??"unknown","select","",
      conditions);
    const advisory=field("advisory","状态说明",r?.advisory,"textarea","骑友可见。关闭路线时，请填写原因或限制范围。");
    const choice=status.querySelector("select"), advice=advisory.querySelector("textarea");
    function update(){
      advice.required=choice.value==="closed";
      advice.dispatchEvent(new Event("input"));
    }
    choice.addEventListener("change",update);
    update();
    return [status,advisory,elem("small",null,"开放 7 天后自动转为待确认。关闭状态保留至下次更新。")];
  }
  function submitButton(text){
    const node=elem("button","button primary",text);
    node.type="submit";
    return node;
  }
  function conditionForm(r){
    const form=elem("form","surface trail-panel");
    const submit=submitButton("更新状态");
    form.append(elem("h2",null,"更新开放情况"),elem("small",null,checkText(r)),...statusFields(r),submit);
    const values=()=>({status:form.elements.status.value,advisory:form.elements.advisory.value.trim()});
    function update(){
      const {status,advisory}=values();
      dirtyForm=status!==r.status||advisory!==r.advisory;
      submit.textContent=status===r.status?(status==="unknown"?"保存说明":"重新确认状态"):
        status==="closed"?"关闭路线":status==="open"?(r.status==="closed"?"重新开放":"确认开放"):"标记为待确认";
      submit.disabled=locked || (!dirtyForm && status==="unknown");
    }
    form.oninput=form.onchange=update;
    update();
    form.onsubmit=async e=>{
      e.preventDefault();
      if (busy || locked || submit.disabled) return;
      const {status,advisory}=values();
      const text=status==="unknown"?"骑友将看到开放情况待确认。":
        status==="open"?"请确认刚向车场核对过开放情况。本次确认有效期为 7 天。":"请确认车场已通知关闭，骑友将看到关闭说明。";
      if (!await ask(submit.textContent+"？",text,"确认更新",[elem("b",null,r.park+" · "+r.name),
        elem("p",null,conditions[r.status]+" → "+conditions[status]),elem("p","trail-copy",advisory)],status==="closed")) return;
      await write({action:"condition",id:r.id,revision:r.revision,status,advisory,confirmed:true});
    };
    return form;
  }
  function edit(r){
    const form=elem("form","stack");
    const track=field("gpx",r?"更换 GPX（可选）":"车场 GPX 文件",r,"file",
      "UTF-8 编码，最多 1 MiB。使用 WGS84 坐标，仅含一个连续轨迹段，2 至 5,000 点。相邻点不超过 1 公里，全长 10 米至 300 公里。");
    const file=track.querySelector("input");
    file.onchange=()=>{
      const f=file.files[0];
      file.setCustomValidity(f && (f.size>1048576 || !f.size)?"请选择非空且不超过 1 MiB 的 GPX 文件。":"");
      if (f) file.reportValidity();
    };
    const summaryFields=box("surface trail-panel",elem("h2",null,"路线资料"),
      field("park","车场名称",r?.park),field("name","路线名称",r?.name),field("city","所在城市",r?.city),
      box("fields",field("difficulty","难度等级",r?.difficulty,"select","",{"":"请选择",1:"1 级",2:"2 级",3:"3 级",4:"4 级",5:"5 级"}),
        field("ascentM","累计爬升（米）",r?.ascentM,"number")),
      field("description","路线介绍（可选）",r?.description,"textarea"),track,
      elem("small",null,r?"未选文件时沿用当前轨迹。":"请使用已获授权的车场轨迹。保存草稿后可预览处理后的线路。"));
    const authFields=box("surface trail-panel",elem("h2",null,"展示授权"),
      field("permission","凭证备注",r?.permission,"textarea","仅管理人员可见。填写授权范围、文档编号或存档位置，避免填写个人联系方式。"),
      field("expires","授权截止日期",r?.expires,"date","截止日当天有效，按北京时间计算。授权过期后不能发布。"));
    const conditionsPanel=box("surface trail-panel",elem("h2",null,"车场通告"),...statusFields(r));
    form.append(box("columns trail-columns",summaryFields,box("stack",authFields,conditionsPanel)),
      box("pair surface trail-footer",elem("small",null,"草稿仅管理人员可见。"),submitButton("保存草稿并预览")));
    form.oninput=form.onchange=()=>{dirtyForm=true;};
    form.onsubmit=async e=>{
      e.preventDefault();
      if (busy || locked) return;
      const row={action:"save",id:r?.id??"0",revision:r?.revision??0};
      for (const key of [...Object.keys(texts),"status","expires"]) row[key]=form.elements[key].value.trim();
      row.difficulty=Number(form.elements.difficulty.value);
      row.ascentM=Number(form.elements.ascentM.value);
      const auth=generation;
      if (file.files[0]) {
        setBusy(true);
        try {
          row.gpx=new TextDecoder("utf-8",{fatal:true}).decode(await file.files[0].arrayBuffer());
          if (!row.gpx.trim()) throw new Error();
        } catch {
          if (auth===generation) notice("无法读取轨迹，请选择 UTF-8 编码的 GPX 文件。");
          return;
        } finally {
          if (auth===generation) setBusy(false);
        }
      }
      if (auth===generation) await write(row);
    };
    const leave=r?button("‹ 返回路线详情","link",()=>read(start,r.id)):back();
    show(r,box("pair",leave,elem("b",null,r?"编辑草稿":"新增路线")),form);
  }
  async function write(body){
    if (busy || locked || !token) return;
    const req=++requestID;
    setBusy(true);
    notice("");
    try {
      const data=await api(path,body);
      if (req!==requestID) return;
      if ((body.id!=="0" && data.id!==body.id) || data.revision<=body.revision) throw new Error();
      showDetail(data);
      toast({save:"已保存草稿",publish:"已发布路线",withdraw:"已撤回路线",condition:"已更新开放情况"}[body.action]);
    } catch(e){
      if (req!==requestID) return;
      if ([400,413,422].includes(e.status)){
        const hints={
          invalid_gpx:"轨迹未通过检查。请核对坐标、轨迹段数、相邻间距和总长度。",
          expired_permission:"授权已过期，请先更新授权。",
          invalid_trail:"路线资料不完整或格式有误，请核对授权、难度、状态说明和日期。"
        };
        notice(e.status===413?"文件过大，请选择不超过 1 MiB 的轨迹。":hints[e.code]||"未能提交，请核对路线资料。");
      } else {
        locked=true;
        root.querySelectorAll('button[type=submit],.trail-actions button').forEach(b=>{b.disabled=true;});
        notice([409,404].includes(e.status)?"路线已变化，请刷新后重新核对。":"提交结果尚未确认，请先刷新核对，避免重复提交。",
          button("刷新","button",refresh));
      }
    } finally {
      if (req===requestID) setBusy(false);
    }
  }
  return {showList,allowLeave,unsaved,refresh,reset};
})();
