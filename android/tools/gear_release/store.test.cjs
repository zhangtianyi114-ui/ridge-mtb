// Run with playwright-core and GEAR_BROWSER pointing to a Chromium-based browser.
// A local-only fixture mirrors the bundled WebView origin and storage.
const {chromium}=require('playwright-core')
const {join}=require('node:path')
const assert=require('node:assert/strict')
const {execFileSync}=require('node:child_process')
const {mkdtempSync,readFileSync,rmSync}=require('node:fs')
const origin='https://appassets.androidplatform.net/gear/'
async function check(browser,width,height,theme,html){
 const page=await browser.newPage({viewport:{width,height},isMobile:true,hasTouch:true})
 page.setDefaultTimeout(3000)
 const errors=[], requests=[]
 page.on('console',m=>{if(m.type()==='error')errors.push(m.text())})
 page.on('pageerror',e=>errors.push(e.message))
 await page.route('**/*',route=>{
  const url=route.request().url()
  if(url!==origin+'index.html?'+theme){
   requests.push(url)
   return route.abort()
  }
  return route.fulfill({body:html,contentType:'text/html;charset=utf-8'})
 })
 const key=k=>page.locator('[data-key="'+k+'"]').first()
 const press=k=>key(k).click()
 const evaluate=expr=>page.evaluate(expr)
 const wait=async expr=>{
  for(let i=0;i<60;i++){
   if(await evaluate(expr))return
   await new Promise(resolve=>setTimeout(resolve,35))
  }
  throw Error('Timeout '+expr)
 }
 const art=()=>page.locator('.canvas svg.bicycle').innerHTML()
 const shot=async name=>{
  await page.evaluate(async()=>{
   await Promise.all(document.getAnimations().map(a=>a.finished.catch(()=>{})))
  })
  assert.ok(await evaluate('document.body.scrollWidth<=innerWidth'),name+' overflow')
  assert.deepEqual(errors,[])
  assert.deepEqual(requests,[])
  if(process.env.GEAR_SHOTS)await page.screenshot({path:join(process.env.GEAR_SHOTS,theme+'-'+name+'.png')})
 }
 try{
 await page.goto(origin+'index.html?'+theme)
 await wait('typeof ranked!=="undefined" && !!ranked')
 assert.deepEqual(await evaluate('[directory.length,byId.size]'),[5423,5423])
 await shot('home')
 assert.equal(await evaluate('document.images.length'),0)
 assert.equal(await page.locator('.grid .partIcon').count(),8)
 assert.equal(await page.locator('.showcase .partIcon').count(),5)
 assert.equal(await page.locator('.mapArt .point').count(),4)
 assert.equal(await page.locator('.workshop .bicycle').count(),1)
 assert.equal(await page.locator('a[href="/exit"]').count(),1)
 assert.equal(await evaluate('ridgeBack()'),false)
 assert.equal(await evaluate('catalog.every(r=>!!parts[categoryOf(r)])'),true)
 assert.equal(await evaluate('directory.every(r=>!r.imgs && new URL(r.url).protocol==="https:" && (!r.draw || new URL(r.draw).protocol==="https:"))'),true)
 // Build all pages without navigation or network access. The original state is restored.
 const summary=await page.evaluate(()=>{
  const prev=state, counts={}, demos=new Set()
  let bad=0
  try{
   for(const r of directory){
    state={view:'detail',id:r.id}
    const view=detail()
    if(!view.includes(h(r.name)) || !view.includes(h(r.url)) || view.includes('<img') || view.includes('/manual/'))bad++
    counts[r.type]=(counts[r.type]||0)+1
   }
   for(const frame of Object.keys(frames))for(const paint of Object.keys(paints))
    for(const fork of Object.keys(forks))for(const front of Object.keys(brakes))
     for(const rear of Object.keys(brakes))demos.add(bikeArt({frame,paint,fork,front,rear}))
  }finally{state=prev}
  return {counts,bad,builds:demos.size,specs:directory.filter(r=>r.hasSpecs&&r.type==='型号').length}
 })
 console.log(JSON.stringify(summary))
 assert.equal(summary.bad,0)
 assert.equal(summary.builds,540)
 await page.locator('.mapArt').scrollIntoViewIfNeeded()
 await shot('hotspots')
 for(const tag of ['前叉','牙盘','后拨','后胆']){
  const point=page.locator('.mapArt .point[data-key="cat:'+tag+'"]')
  const {width,height}=await point.boundingBox()
  assert.ok(width>=44 && height>=44)
  await point.click()
  assert.equal(await evaluate('state.cat'),tag)
  assert.ok(await evaluate('lookup.length>0 && lookup.every(r=>r.tag===state.cat)'))
  await evaluate('ridgeBack()')
 }
 await press('guide')
 assert.equal(await page.locator('.guideArt .partIcon').count(),2)
 assert.equal(await page.locator('a[href^="https://www.srsuntour.com/"][href*="Where_to_find.pdf#page="]').count(),2)
 await shot('guide')
 await press('home')
 await press('q:V10')
 assert.equal(await evaluate('lookup[0].id'),'scv-10-8-my25')
 await page.locator('#results .line').first().click()
 assert.equal(await page.locator('.bar h2').innerText(),'车型资料')
 assert.match(await page.locator('.detail').innerText(),/前 200 mm/)
 assert.equal(await page.locator('.detailPic,.detail img,.detail .bicycle').count(),0)
 assert.equal(await page.locator('a[href^="https://www.santacruzbicycles.com/"]').count(),1)
 await shot('v10')
 await press('home')
 await press('specs')
 assert.ok(await evaluate('lookup.length>18 && lookup.every(r=>r.hasSpecs && r.type==="型号" && Object.keys(r.spec).length)'))
 const count=await evaluate('lookup.length')
 await page.locator('[data-filter="withSpecs"]').uncheck()
 assert.ok(await evaluate('lookup.length')>count)
 await press('home')
 await press('build')
 await shot('build')
 const edit={frame:'hard',paint:'ember',fork:'sram-fs-lyrk-ult-d1',front:'sram-db-code-ult-c1',rear:'sram-db-mvn-ult-a1'}
 for(const [slot,id] of Object.entries(edit)){
  await press('slot:'+slot)
  if(['front','rear','fork'].includes(slot)){
   assert.equal(await page.locator('.option .partIcon').count(),slot==='fork'?4:3)
  }
  const before=await art()
  await press('choose:'+id)
  assert.notEqual(await art(),before)
  assert.equal(await key('choose:'+id).getAttribute('aria-pressed'),'true')
 }
 await shot('brakes')
 await press('enlargeBike')
 assert.equal(await page.locator('#viewer .bicycle').count(),2)
 assert.ok(await evaluate('document.querySelector("#viewer").getBoundingClientRect().height>160'), 'Zoom dialog collapsed')
 assert.ok(await evaluate('document.querySelector("#viewer .bicycle").getBoundingClientRect().height>=128'), 'Bike preview collapsed')
 for(const slot of ['frame','fork','front','rear']){
  const art=page.locator('#viewer .partDetail svg')
  const before=await art.getAttribute('viewBox')
  await press('inspect:'+slot)
  assert.notEqual(await art.getAttribute('viewBox'),before)
  assert.equal(await key('inspect:'+slot).getAttribute('aria-pressed'),'true')
 }
 assert.deepEqual(await evaluate('state.plan'),edit)
 await shot('zoom')
 await evaluate('ridgeBack()')
 await press('saveBuild')
 await page.reload()
 await press('garage')
 await press('build')
 assert.deepEqual(await evaluate('state.plan'),edit)
 await press('featured:'+edit.front)
 await press('fit:rear')
 assert.equal(await evaluate('state.plan.rear'),edit.front)
 await press('home')
 await press('featured:sram-fs-lyrk-ult-d1')
 await press('save'); await press('mount'); await press('compare')
 await page.locator('#results .line').first().click()
 assert.equal(await page.locator('table .partIcon').count(),2)
 await shot('compare')
 await press('home');await press('q:M8100')
 await shot('search')
 assert.equal(await evaluate('lookup[0].id'),'RD-M8100-SGS')
 await page.locator('#results .line').first().click()
 assert.equal(await page.locator('a[href^="https://si.shimano.com/"][href$=".pdf"]').count(),1)
 await press('back')
 await page.locator('#query').fill('禧玛诺 BR-M8100')
 await wait('lookup.length>0 && lookup[0].id==="BR-M8100"')
 await press('clear')
 await page.locator('#query').fill('三拓前叉')
 await wait('lookup.length>18 && lookup.every(r=>r.brand===sun&&r.tag==="前叉")')
 const old=await page.locator('#results .line').count()
 await press('more')
 assert.equal(await page.locator('#results .line').count(),old+18)
 await page.locator('select[data-filter="wheel"]').selectOption("29")
 assert.ok(await evaluate('lookup.length>0 && lookup.every(r=>r.spec.轮径.includes("29"))'))
 await page.locator('#results .line').first().click()
 assert.equal(await page.locator('a[href^="https://www.srsuntour.com/support/"]').count(),1)
 await press('home')
 await press('book')
 assert.equal(await page.locator('a[href^="https://www.srsuntour.com/"][href$=".pdf#page=14"]').count(),1)
 assert.equal(await page.locator('a[href*="#page="]').count(),10)
 await shot('book')
 await page.reload()
 await press('saved')
 assert.equal(await page.locator('.line').count(),1)
 await press('home');await press('garage')
 assert.equal(await page.locator('.line').count(),1)
 // Restore a legacy photo and favorites. Changing a bookmark must preserve both.
 await page.evaluate(()=>{
  const c=document.createElement('canvas');c.width=12;c.height=8
  localStorage.setItem('ridge.workshop.photo.v2',JSON.stringify({
   saved:['RD-M8100-SGS'],mounted:['BR-M8100'],recent:['RD-M8100-SGS'],bike:c.toDataURL('image/jpeg')
  }))
 })
 await page.reload()
 await press('garage')
 assert.equal(await page.locator('.hero.custom img').count(),1)
 await page.locator('.line').first().click()
 await press('save')
 await page.reload()
 await press('garage')
 assert.equal(await page.locator('.hero.custom img').count(),1)
 await press('home');await press('saved')
 assert.equal(await page.locator('.line').count(),2)
 await press('home');await press('q:三拓前叉')
 await page.locator('#results .line').first().click()
 await press('zoom')
 assert.equal(await page.locator('#viewer[open] .partIcon').count(),1)
 await shot('part')
 assert.equal(await evaluate('ridgeBack()'),true)
 assert.equal(await page.locator('#viewer[open]').count(),0)
 await press('home');await press('garage')
 assert.equal(await evaluate('!!localStorage.getItem(bikeKey)'),true)
 await press('remove')
 const png=await evaluate('document.createElement("canvas").toDataURL().split(",")[1]')
 await page.locator('input[type=file]').setInputFiles({name:'bike.png',mimeType:'image/png',buffer:Buffer.from(png,'base64')})
 await wait('db.bike.startsWith("data:image/jpeg;base64,")')
 await page.reload();await press('garage')
 await wait('document.querySelector(".hero.custom img")?.naturalWidth===300')
 await press('remove')
 await page.reload();await press('garage')
 assert.equal(await page.locator('.mapArt .point').count(),4)
 assert.equal(await evaluate('localStorage.getItem(bikeKey)'),null)
 assert.deepEqual(await evaluate('savedPlan'),edit)
 assert.deepEqual(errors,[])
 assert.deepEqual(requests,[])
 console.log(theme,width,height,'OK')
 }finally{
  if(errors.length)console.log(errors)
  await page.close()
 }
}
;(async()=>{
 const out=mkdtempSync(join(__dirname,'gear-test-'))
 try{
  execFileSync('python3',['-B',join(__dirname,'generate.py'),'--out',out],{stdio:'inherit'})
  const html=readFileSync(join(out,'gear/index.html'))
  const browser=await chromium.launch({executablePath:process.env.GEAR_BROWSER,headless:true})
  try{
   await check(browser,390,844,'light',html)
   await check(browser,320,640,'dark-contrast',html)
  }finally{await browser.close()}
 }finally{rmSync(out,{recursive:true,force:true})}
})().catch(error=>{console.error(error);process.exitCode=1})
