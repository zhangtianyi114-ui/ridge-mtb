// Run with playwright-core and GEAR_BROWSER pointing to a Chromium-based browser.
// A local-only fixture mirrors the bundled WebView origin and storage.
const {chromium}=require('playwright-core')
const {join}=require('node:path')
const assert=require('node:assert/strict')
const assets=join(__dirname,'../app/src/main/assets/gear')
const origin='https://appassets.androidplatform.net/gear/'
async function check(browser,width,height,theme){
 const page=await browser.newPage({viewport:{width,height},isMobile:true,hasTouch:true})
 page.setDefaultTimeout(3000)
 const errors=[]
 page.on('pageerror',e=>errors.push(e.message))
 await page.route('**/*',route=>{
  const url=route.request().url(),name=new URL(url).pathname.split('/').pop()
  if(!url.startsWith(origin)||!/^[\w-]+\.(html|jpg|webp)$/.test(name))return route.abort()
  return route.fulfill({path:join(assets,name)})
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
  if(process.env.GEAR_SHOTS)await page.screenshot({path:join(process.env.GEAR_SHOTS,theme+'-'+name+'.png')})
 }
 try{
 await page.goto(origin+'index.html?'+theme)
 await wait('typeof ranked!=="undefined" && !!ranked')
 assert.deepEqual(await evaluate('[directory.length,byId.size]'),[5423,5423])
 await shot('home')
 assert.equal(await evaluate('Array.from(document.images).filter(i=>i.complete&&!i.naturalWidth).length'),0)
 await press('build')
 await shot('build')
 const edit={frame:'hard',paint:'ember',fork:'sram-fs-zeb-ult-a3',front:'sram-db-code-ult-c1',rear:'sram-db-mvn-ult-a1'}
 for(const [slot,id] of Object.entries(edit)){
  await press('slot:'+slot)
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
 assert.equal(await page.locator('table img').count(),2)
 await press('home');await press('q:M8100')
 await shot('search')
 assert.equal(await evaluate('lookup[0].id'),'RD-M8100-SGS')
 await page.locator('#query').fill('禧玛诺 BR-M8100')
 await wait('lookup.length>0 && lookup[0].id==="BR-M8100"')
 await press('clear')
 await page.locator('#query').fill('三拓前叉')
 await wait('lookup.length>18 && lookup.every(r=>r.brand===sun&&r.tag==="前叉")')
 const old=await page.locator('#results .line').count()
 await press('more')
 assert.equal(await page.locator('#results .line').count(),old+18)
 await press('home')
 await press('book')
 assert.equal(await page.locator('a[href="/manual/0#page=14"]').count(),1)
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
 await press('pic:1');await press('zoom');await press('next')
 assert.equal(await evaluate('state.pic'),2)
 await evaluate('ridgeBack()')
 assert.deepEqual(errors,[])
 console.log(theme,width,height,'OK')
 }finally{
  if(errors.length)console.log(errors)
  await page.close()
 }
}
;(async()=>{
 const browser=await chromium.launch({executablePath:process.env.GEAR_BROWSER,headless:true})
 try{
  await check(browser,390,844,'light')
  await check(browser,320,640,'dark-contrast')
 }finally{await browser.close()}
})().catch(error=>{console.error(error);process.exitCode=1})
