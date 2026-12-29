// End-to-end checks on the disposable services started by commission-acceptance.py.
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const { chromium, expect } = require('./playwright-runtime.cjs').test
const { QICAI_BASE_URL: api, QICAI_ADMIN_URL: site, QICAI_ADMIN_PASSWORD: password, QICAI_EVIDENCE_DIR: out } = process.env
assert.equal(process.env.QICAI_ISOLATED_TEST, '1')
assert.equal(api, 'http://127.0.0.1:15190')
assert.equal(site, 'http://127.0.0.1:25186')

async function call(url, headers, data, method = data ? 'POST' : 'GET') {
  const res = await fetch(api + url, {method, headers:{'Content-Type':'application/json', ...headers}, body:JSON.stringify(data)})
  const result = await res.json()
  assert.equal(result.code, 200, url + ' ' + result.msg)
  return result.data ?? result
}

const username = '批量验收用户'
const privacy = {'X-Qicai-Privacy-Accepted':'1','X-Qicai-Privacy-Version':'2026-10-27.1'}
const mobile = (who, url, ...args) => call('/qicai/mobile'+url, {...privacy,'X-Qicai-Token':who.token}, ...args)
async function proof(who) {
  const form = new FormData()
  form.append('file',new Blob([fs.readFileSync(path.join(out,'courier-mobile.png'))],{type:'image/png'}),'proof.png')
  const res = await fetch(api+'/qicai/mobile/upload',{method:'POST',headers:{...privacy,'X-Qicai-Token':who.token},body:form})
  assert.equal(res.status,201)
  return (await res.json()).data.fileName
}
async function race(admin) {
  const buyer = await call('/qicai/mobile/auth/login',privacy,{audience:'consumer',phone:'13810101110',password})
  const courier = await call('/qicai/mobile/courier/login',privacy,{phone:'13810105555',password})
  const destination = (await admin('/forward-warehouses')).find(row=>row.name==='西区验收仓')
  const report = () => admin('/commissions?group=warehouse&targetId='+destination.id)
  const before = (await report()).amount
  const order = await mobile(buyer,'/orders',{productId:1,quantity:1,contactName:'并发验收客户',contactPhone:'13810101110',deliveryAddress:'测试地址',
    forwardWarehouseId:destination.id,forwardWarehouseVersion:destination.version,idempotencyKey:'test-same-delivery'})
  const task = await admin('/deliveries/assign',{orderId:order.id,courierId:courier.profile.id,warehouseName:'测试仓',warehouseAddress:'测试地址',distanceKm:1})
  const taskUrl = '/courier/tasks/'+task.id
  const update = data=>mobile(courier,taskUrl+'/status',data,'PUT')
  await update({status:'PICKED_UP',pickupProofUrls:[await proof(courier)]})
  await update({status:'IN_DELIVERY'})
  const sign = {signedName:'模拟收货',proofUrls:[await proof(buyer)]}
  const deliver = {status:'DELIVERED',signedName:'模拟送达',deliveryProofUrls:[await proof(courier)]}
  const results = await Promise.all(Array.from({length:8},(_,i)=>i%2 ? mobile(buyer,'/orders/'+order.id+'/receipt',sign) : update(deliver)))
  const current = await mobile(courier,taskUrl)
  assert.equal(current.status,'DELIVERED')
  assert.equal(current.events.filter(e=>e.status==='DELIVERED').length,1)
  assert.equal(Math.round(((await report()).amount-before)*100),125)
  console.log('PASS simultaneous courier and customer confirmations, one event and one 1.25 share. Responses:',results.map(r=>r.status))
  results.forEach((r,i)=>assert.equal(r.status,i%2?'COMPLETED':'DELIVERED'))
}

async function bulk(admin) {
  const wh = (await admin('/warehouse-partners')).find(row=>row.name==='批量验收仓')
  await admin('/warehouse-partners/'+wh.warehouseId,{username,password,enabled:true,version:-1},'PUT')
  const {token}=await call('/qicai/partner/login',{},{username,password})
  const my = q=>call('/qicai/partner/commissions?'+q,{'X-Warehouse-Session':token})
  const start=Date.now()
  const url = '/commissions?start=2024-02-29&end=2024-02-29&group='
  const [w,c,lines,feb,last,march] = await Promise.all([
    admin(url+'warehouse'),admin(url+'courier'),admin(url+'warehouse&targetId='+wh.warehouseId),
    my('period=month&month=2024-02'),my('period=all&page=151'),my('period=month&month=2024-03')])
  assert.deepEqual([w.amount,c.amount,lines.amount,feb.amount],[5400,2500,5400,5400])
  assert.deepEqual([w.rows[0].orderCount,c.rows[0].orderCount,w.rows[0].quantity,lines.rows.length],[2000,2000,4000,2])
  assert.deepEqual([feb.total,march.total,march.amount,last.amount,last.total,last.rows.length],[3000,1,2.35,5402.35,3001,1])
  assert.equal(last.rows[0].customer,'客户1')
  assert.equal(march.rows[0].customer,'客户2001')
  const seen=new Set()
  let cents=0
  for (let page=1;page<=151;page++) {
    const result=page===151?last:await my('period=all&page='+page)
    assert.equal(result.total,3001)
    assert.equal(result.amount,5402.35)
    for (const item of result.rows) {
      const key=item.customer+'/'+item.sku
      assert(!seen.has(key), 'duplicate item on page '+page)
      seen.add(key)
      cents+=Math.round(item.amount*100)
    }
  }
  assert.equal(seen.size,3001)
  assert.equal(cents,540235)
  console.log('PASS 2001 orders, all 3001 lines over 151 pages, leap day and midnight, 540235 cents in',Date.now()-start,'ms')
}

async function browserCheck(name, mobileView, run) {
  const browser=await chromium.launch({headless:true,executablePath:'C:/Program Files/Google/Chrome/Application/chrome.exe'})
  const page=await browser.newPage(mobileView?{isMobile:true,hasTouch:true,viewport:{width:320,height:740}}:{viewport:{width:1340,height:870}})
  const errors=[]
  page.setDefaultTimeout(10000)
  page.on('pageerror',e=>errors.push(e.message))
  try {
    await run(page)
    assert.deepEqual(errors,[])
    await page.screenshot({path:path.join(out,name+'.png'),animations:'disabled'})
  } catch(e) {
    await page.screenshot({path:path.join(out,name+'-failed.png'),animations:'disabled'})
    throw e
  } finally { await browser.close() }
}
async function adminDates() {
  await browserCheck('date-preset',false,async page=>{
    await page.goto(site+'/qicai/commissions')
    await page.getByPlaceholder('账号').fill('admin')
    await page.getByPlaceholder('密码').fill(password)
    await page.getByRole('button',{name:/登\s*录/}).click()
    await page.waitForURL('**/qicai/commissions')
    await expect(page.locator('.sum')).toBeVisible()
    await page.clock.setFixedTime(new Date('2024-02-29T15:59:50Z'))
    const filters=page.locator('.filters')
    const preset=name=>filters.getByRole('button',{name,exact:true})
    await preset('本月').click()
    await expect(page.locator('.sum')).toContainText('5,400.00')
    await page.clock.setFixedTime(new Date('2024-02-29T16:00:01Z'))
    await page.evaluate(()=>document.dispatchEvent(new Event('visibilitychange')))
    await expect(page.locator('.sum')).toContainText('2024-03-01 至 2024-03-01')
    await expect(page.locator('.sum')).toContainText('2.35')
    await expect(preset('本月')).toHaveClass(/el-button--primary/)
    await preset('今日').click()
    await expect(preset('今日')).toHaveClass(/el-button--primary/)
    await page.clock.setFixedTime(new Date('2024-03-01T16:00:01Z'))
    await page.evaluate(()=>window.dispatchEvent(new Event('online')))
    await expect(page.locator('.sum')).toContainText('2024-03-02 至 2024-03-02')
    await expect(page.locator('.sum')).toContainText('0.00')
    console.log('PASS today and month presets refresh on reconnect and tab resume across Beijing midnight')
    await filters.getByPlaceholder('开始日期').click()
    const days=page.locator('.el-date-range-picker .is-left .el-date-table td.available')
    await days.filter({hasText:/^1$/}).click()
    await days.filter({hasText:/^2$/}).click()
    await expect(page.locator('.sum')).toContainText('2024-03-01 至 2024-03-02')
    await page.clock.setFixedTime(new Date('2024-03-02T16:00:01Z'))
    await preset('刷新').click()
    await expect(page.locator('.sum')).toContainText('2024-03-01 至 2024-03-02')
    await expect(page.locator('.sum')).toContainText('2.35')
    await page.getByRole('tab',{name:'配送员'}).click()
    await expect(page.locator('.sum')).toContainText('1.15')
    await expect(page.locator('.sum')).toContainText('2024-03-01 至 2024-03-02')
    console.log('PASS manual range matching this month stays fixed on refresh and tab change')
  })
}
async function partnerNetwork(admin) {
  await browserCheck('partner-network',true,async page=>{
    await page.goto(site+'/warehouse-partner')
    await page.locator('input[autocomplete=username]').fill(username)
    await page.locator('input[type=password]').fill(password)
    await page.getByRole('button',{name:'登录查看收款与分成'}).tap()
    await expect(page.locator('.report table')).toBeVisible()
    await page.getByText('历史累计',{exact:true}).tap()
    await expect(page.locator('.amount')).toContainText('5,402.35')
    await page.locator('.el-pager .number').last().tap()
    await expect(page.locator('.report tbody tr')).toHaveCount(1)
    await expect(page.locator('.report table')).toContainText('客户1')
    await page.context().setOffline(true)
    await expect(page.locator('.report table')).toHaveCount(0)
    await expect(page.locator('.partner > .el-alert')).toBeVisible()
    await expect(page.locator('.counter .el-alert')).toContainText('请勿交货')
    await page.context().setOffline(false)
    await expect(page.locator('.report tbody tr')).toHaveCount(1)
    await expect(page.locator('.el-alert')).toHaveCount(0)
    await expect(page.locator('.el-pager .is-active')).toHaveText('151')
    await expect(page.locator('.amount')).toContainText('5,402.35')
    assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth))
    console.log('PASS offline clears data, reconnect refreshes same page 151 at 320px')
    await page.screenshot({path:path.join(out,'partner-last-page.png'),animations:'disabled'})
    await page.context().setOffline(true)
    await expect(page.locator('.report table')).toHaveCount(0)
    const account = (await admin('/warehouse-partners')).find(row=>row.username===username)
    await admin('/warehouse-partners/'+account.warehouseId,{username,version:account.version,enabled:false},'PUT')
    await page.context().setOffline(false)
    await expect(page.locator('input[autocomplete=username]')).toBeVisible()
    await expect(page.locator('.el-alert')).toContainText('已停用')
    await expect(page.locator('.report')).toHaveCount(0)
    console.log('PASS disabled offline partner returns to login without showing the previous report')
  })
}
async function main() {
  const {token}=await call('/login',{},{username:'admin',password})
  const admin=(url,...args)=>call('/qicai/admin'+url,{Authorization:'Bearer '+token},...args)
  const errors=[]
  for (const check of [bulk,race,adminDates,partnerNetwork]) {
    try { await check(admin) } catch(e) { console.error(check.name,e); errors.push(check.name) }
  }
  assert.deepEqual(errors,[])
}
main().catch(e=>{console.error(e);process.exitCode=1})
