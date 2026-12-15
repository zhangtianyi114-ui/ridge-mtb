// Original RIDGE pictograms. They identify categories only, never a product.
const outline = '#272c32',steel = '#909da4',copper = '#c36636'
const trace=(d,w=4,c=outline)=>'<path d="'+d+'" stroke="'+c+'" stroke-width="'+w+'"/>'
const ring=(x,y,r,w=4,c=outline,dash='')=>'<circle cx="'+x+'" cy="'+y+'" r="'+r+'" stroke-width="'+w+'" stroke="'+c+'" '+(dash?'stroke-dasharray="'+dash+'"':'')+'/>'
const spin=(n,d,w=3,c=outline)=>Array.from({length:n},(_,i)=>'<g transform="rotate('+i*360/n+' 50 50)">'+trace(d,w,c)+'</g>').join('')
const plates=ring(50,50,33,4,steel)+spin(18,'M50 12v4',3)+ring(50,50,8,5)
const parts={
 前叉:trace('M50 8V26M31 29Q50 19 69 29',8)+trace('M33 29V78M67 29V78',7,steel)+trace('M33 56Q50 35 67 56',5)+trace('M32 51V87M68 51V87',12)+trace('M30 56V66M66 56V66',3,copper)+trace('M31 28V26M69 28V26',5,copper)+ring(32,87,2,1.8,steel)+ring(68,87,2,1.8,steel),
 后胆:'<g transform="rotate(32 50 50)">'+ring(50,12,6,4)+ring(50,88,6,4)+trace('M50 18V81',9,steel)+trace('M50 24V57',18)+trace('M35 23H65M35 68H65',5)+Array.from({length:7},(_,i)=>trace('M36 '+(28+i*5.6)+'l28 4',3.6,copper)).join('')+trace('M53 24H74V35',6)+trace('M74 34v15',13)+'</g>',
 前拨:trace('M22 49L28 21L53 14L64 36L52 46L41 49',10)+ring(37,32,8,4,steel)+trace('M16 62Q43 40 84 54L81 74L19 79Z',7,steel)+trace('M27 67L71 62',4,copper),
 功率计:ring(50,50,27,6)+ring(50,50,13,6,steel)+spin(4,'M48 13L62 36',7)+trace('M51 34L43 52H53L49 66L60 46H51Z',3,copper),
 电池:trace('M32 17H68V87H32ZM44 9H56',6)+trace('M43 32H57M50 25V39M43 72H57',4,copper)+trace('M39 49H61V58H39Z',5,steel),
 后拨:trace('M36 13L31 32L47 45L59 41L71 21Z',9)+trace('M34 19L66 26M35 28L61 35',3,steel)+trace('M48 44L40 53L59 79',12)+ring(40,53,10,5)+ring(59,79,9,5)+ring(40,53,3,3,steel)+ring(59,79,3,3,steel)+ring(71,20,6,4,copper)+trace('M49 49L61 67',3,steel),
 刹车:trace('M15 19H37L49 24H62M32 23Q48 38 72 34',6)+trace('M60 20C92 20 96 45 66 61',2.5,steel)+trace('M22 73L32 55H63L74 73M16 74H31M66 74H81',11)+trace('M36 66H60',9,steel)+trace('M32 61H65',4,copper)+ring(18,74,3,2,steel)+ring(79,74,3,2,steel),
 飞轮:spin(24,'M50 10v6',3)+ring(50,50,34,6)+spin(6,'M46 22L56 29L51 41',6,steel)+ring(50,50,25,3)+ring(50,50,18,4,copper)+ring(50,50,10,5),
 牙盘:'<g transform="translate(7 1) scale(.86)">'+plates+spin(4,'M58 42L66 26',6)+'</g>'+trace('M50 44L87 73',11)+ring(86,73,3,2,steel)+ring(50,44,4,2,copper),
 链条:'<g transform="rotate(-34 50 50)">'+[18,40,62].map((x,i)=>trace('M'+x+' 41h22a9 9 0 1 1 0 18h-22a9 9 0 1 1 0-18Z',5,i===1?copper:outline)).join('')+[18,40,62,84].map(x=>ring(x,50,3.3,2,steel)).join('')+'</g>',
 轮组:ring(50,50,38,7)+ring(50,50,32,2,steel)+spin(16,'M52 44L50 18',1.4,steel)+ring(50,50,10,3)+ring(50,50,4,3,copper),
 座管:trace('M45 14L56 86',8,steel)+trace('M50 44L56 86',12)+trace('M43 43L56 41',4,copper)+trace('M32 14L58 10',7),
 脚踏:trace('M13 45H29M29 28L38 18H76L85 30V70L76 81H38L29 70ZM54 21L39 47L56 78M64 21L77 48L63 79',6)+trace('M24 48H77',9,steel)+trace('M28 48H77',3)+trace('M40 12H46M67 12H72M40 87H46M67 87H72',4,copper),
 碟片:ring(50,50,34,9,steel)+ring(50,50,34,2.7,outline,'2 6')+spin(6,'M47 40L54 29L48 20',4)+ring(50,50,12,4)+ring(50,50,8,2,copper,'2 6'),
 指拨:ring(48,26,12,6)+trace('M40 41L28 51L56 62L67 44Z',13)+trace('M34 49H61',3,steel)+trace('M37 57L15 74H26M56 58L71 72H83',7)+trace('M72 71H80',3,copper),
 中轴:trace('M18 50H80',26,steel)+trace('M29 33V67M71 33V67',13)+trace('M39 36V64M61 36V64',3,copper)+trace('M18 43V56M80 43V56',3),
 盘片:plates+spin(5,'M50 42L58 30L54 17',5),
 车把:trace('M12 33H23L41 51H59L77 33H88',6)+trace('M7 33H24M76 33H93',10)+trace('M41 50H59',3,copper),
 电机:trace('M19 52L32 26H61L83 50L67 76H38L19 63Z',12)+ring(56,52,21,10,steel)+ring(56,52,8,6,copper),
 控制器:trace('M30 17H70V81H30Z',7)+trace('M42 34H58M50 26V42M42 63H58',5)+trace('M33 50H67',2,steel),
 刹把:trace('M16 30H51L62 39L82 37M30 38Q44 62 81 64',8)+ring(34,36,4,3,copper),
}
const selectArt=tag=>parts[tag]?tag:({油碟:'刹车',线碟:'刹车',夹器:'刹车',平踏:'脚踏',锁踏:'脚踏'})[tag]
function diagram(tag){
 const key=selectArt(tag)
 if(!key)return ''
 return '<svg class="partIcon" viewBox="0 0 100 100" fill="none" stroke-linecap="round" stroke-linejoin="round" role="img" aria-label="'+h(key)+'部位示意">'+parts[key]+'</svg>'
}
function product(tag,c=''){
 const art=diagram(tag)
 return art?'<span class="product '+c+'">'+art+'</span>':''
}
function examplePicture(r){
 if(r.type==='备件'||r.type==='手册')return ''
 return product(r.tag,'thumb example')
}
function categoryOf(r){
 return r.tag||kind[r.code?.split('-')[0].toLowerCase()]||'配件'
}

// These targets correspond to the 595x312 park-frame viewBox in bikeArt.
// Keep the help view a full suspension bike even if a saved build is a hardtail.
function hero(garage=false){
 const marks=[['后拨',120,225],['前叉',426,140],['后胆',287,98],['牙盘',235,204]]
 const custom=garage&&db.bike
 const hotspots=marks.map(([n,x,y])=>'<button data-key="cat:'+n+'" aria-label="查找'+n+'" class="point" style="left:'+100*x/595+'%;top:'+100*y/312+'%"></button>').join('')
 const body=custom?'<img src="'+custom+'" alt="我的单车">':'<div class="mapArt">'+bikeArt(original)+hotspots+'</div>'
 const action=garage?btn('photo',ic('photo')+(custom?'更换照片':'添加照片'),'text'):btn('guide','型号在哪看？'+ic('right',15),'text')
 return '<div class="hero '+(custom?'custom':'')+'">'+body+'<span class="stamp">'+(custom?'我的单车':'按位置找配件')+'</span><div class="herofoot"><span>'+(custom?'本机照片':'部位示意')+'</span>'+action+'</div></div>'
}
function workshopLink(){
 const p=savedPlan||original
 return btn('build','<span><b>整车选配</b><small>'+(savedPlan?'已保存 · '+h(frames[p.frame]):'车架、前叉和刹车')+'</small><em>'+(savedPlan?'继续搭配':'开始搭配')+ic('right',14)+'</em></span><span class="showbike">'+bikeArt(p)+'<i>整车示意</i></span>','workshop')
}
function book(){
 return header('三拓前叉中文手册')+'<div class="notice"><b>SR SUNTOUR · MY26</b><p>先核对前叉年款。点选章节后联网打开官方 PDF。若浏览器未跳转到对应页，可按下方页码查找。</p></div>'+
 jump(manualUrl,'打开完整手册','简体中文 · 共 20 页')+section('按问题查找')+
 bookChapters.map(([q,n])=>jump(manualUrl+'#page='+n,q+' · 第 '+n+' 页')).join('')+
 section('更多资料')+jump(base+'general-fork-manual-22/','其他年份和语言')
}
function shimano(r){
 if(!/^RD-M8100-S?GS$/.test(r.code))return ''
 return section('后拨手册 · 中文')+jump(shimanoUrl,'查看经销商手册','DM-MARD001-05 · 联网打开官方 PDF')
}
function gallery(r){
 if(r.type!=='型号')return ''
 const art=diagram(r.tag)
 if(!art)return ''
 return btn('zoom',art+'<span class="enlarge">'+ic('zoom')+'</span>','product detailPic','放大'+h(r.tag)+'示意图')+
 '<small class="space">'+h(r.tag)+'部位示意，外形和规格以实际产品为准。</small>'
}
function zoomPart(r){
 viewer.innerHTML='<div class="spread"><b>'+h(r.tag)+'部位示意</b>'+btn('close',ic('close',22),'text','关闭预览')+'</div>'+diagram(r.tag)
 viewer.showModal()
 viewer.scrollTop=0
}
