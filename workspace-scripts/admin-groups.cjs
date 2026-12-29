// Run only against the disposable database prepared by commission-acceptance.py.
const assert = require('node:assert/strict')
const path = require('node:path')
const { chromium, expect } = require('./playwright-runtime.cjs').test
const { QICAI_BASE_URL: api, QICAI_ADMIN_URL: site, QICAI_ADMIN_PASSWORD: password, QICAI_EVIDENCE_DIR: out } = process.env
assert.equal(process.env.QICAI_ISOLATED_TEST, '1')
assert.equal(api, 'http://127.0.0.1:15190')
assert.equal(site, 'http://127.0.0.1:25186')

async function checkData() {
  const { districtOf, groupWarehouses } = await import('../RuoYi-Vue3/src/views/qicai/warehouseDistrict.js')
  for (const [address, district] of [
    ['成华区幸福超市','成华区'], ['四川省成都市武侯区玉林街','武侯区'], ['成都成华区','成华区'],
    ['成都高新区','高新区'], ['四川省成都市都江堰市','都江堰市'], ['上海市浦东新区','浦东新区'],
    ['江苏省南京市玄武区','玄武区'], ['成都市金堂县','金堂县'], ['幸福小区北门','未分区'],
    ['成都市文化路一号社区','未分区'], ['锦江区省医院','锦江区']
  ]) assert.equal(districtOf({address}),district,address)
  assert.deepEqual(groupWarehouses([{name:'武侯区仓'},{address:'成都市武侯区'}, {targetId:0},{}])
    .map(g=>[g.name,g.rows.length]), [['武侯区',2],['未分区',1],['未关联前置仓',1]])
  const {token} = await (await fetch(api+'/login', {method:'POST', headers:{'Content-Type':'application/json'},
    body:JSON.stringify({username:'admin',password})})).json()
  const admin = async (url, body, status=200) => {
    const r = await fetch(api+'/qicai/admin'+url, { method:body?'PUT':'GET', body:JSON.stringify(body),
      headers:{'Content-Type':'application/json', Authorization:'Bearer '+token} })
    const result = await r.json()
    assert.equal(result.code,status,url+' '+result.msg)
    return result.data
  }
  const byStatus = await admin('/product-groups?keyword=GROUP-&status=INACTIVE')
  assert.deepEqual(byStatus.map(g=>[g.name,g.total,g.active]),[['虾类',1,0]])
  assert.equal((await admin('/products?keyword=GROUP-&status=INACTIVE&foodCategoryId=2')).total,1)
  assert.equal((await admin('/products?keyword=GROUP-')).total,26)
  assert.equal((await admin('/products?keyword=GROUP-&foodCategoryId=4')).total,1)
  await admin('/products?foodCategoryId=-1',undefined,400)
  const row = (await admin('/forward-warehouses')).find(p=>p.name==='东门仓')
  const old = {...row,coordinateSystem:'GCJ-02'}
  delete old.district
  const saved = await admin('/forward-warehouses/'+row.id,old)
  assert.equal(saved.district,'锦江区')
  await admin('/forward-warehouses/'+row.id,{...old, district:'武侯区'},409)
  assert.equal((await admin('/order-warehouses')).find(p=>p.id===row.id).district,'锦江区')
  console.log('PASS district parsing, fallback, category filter parity, legacy edits and conflicts')
}
async function main() {
  await checkData()
  const browser = await chromium.launch({headless:true, executablePath:'C:/Program Files/Google/Chrome/Application/chrome.exe'})
  const page = await browser.newPage({viewport:{width:1440,height:1000}})
  page.setDefaultTimeout(10000)
  const errors = []
  page.on('pageerror', err => errors.push(err.message))
  const snap = async (name,area) => {
    if (area) {
      await expect(page.locator('.el-loading-mask:visible')).toHaveCount(0)
      await area.screenshot({path:path.join(out,name+'.png'), animations:'disabled'})
    } else await page.screenshot({path:path.join(out,name+'.png'), fullPage:true})
  }
  const entry = (name,root=page) => root.locator('.directory .entry').filter({hasText:name})
  const button = (name,root=page) => root.getByRole('button',{name,exact:true})
  const rows = page.locator('.qicai-page .el-table__body tbody tr')
  let versionChecks = 0, versionMode = 'current'
  await page.route(site+'/index.html',async route=>{
    versionChecks++
    if (versionMode === 'offline') return route.fulfill({status:503,body:'unavailable'})
    if (versionMode === 'changed') return route.fulfill({contentType:'text/html',body:'<script type="module" src="/static/js/index-new.js"></script>'})
    return route.continue()
  })
  try {
    await page.goto(site+'/qicai/products')
    await page.getByPlaceholder('账号').fill('admin')
    await page.getByPlaceholder('密码').fill(password)
    await page.getByRole('button',{name:/登\s*录/}).click()
    await page.waitForURL('**/qicai/products')
    await expect(entry('其他商品')).toBeVisible()
    await expect.poll(()=>versionChecks).toBe(1)
    await expect(page.locator('.el-message-box')).toHaveCount(0)
    await expect(entry('虾类')).toBeInViewport()
    await expect(page.locator('.el-loading-mask:visible')).toHaveCount(0)
    await snap('product-entry')
    await expect(rows).toHaveCount(0)
    await expect(entry('肉类')).toContainText('C 端隐藏')
    await snap('products',page.locator('.surface').filter({has:page.locator('.product-toolbar')}))
    const keyword = page.getByPlaceholder('商品名称或 SKU')
    await keyword.fill('GROUP-')
    await keyword.press('Enter')
    await expect(page.locator('.directory .entry')).toHaveCount(2)
    await expect(entry('虾类').locator('.count')).toHaveText(/25\s*款/)
    await expect(entry('虾类')).toContainText('上架 24 · 下架 1')
    await page.getByPlaceholder('搜索大类名称').fill('虾')
    await expect(page.locator('.directory .entry')).toHaveCount(1)
    await entry('虾类').click()
    await expect(rows).toHaveCount(20)
    await expect(rows.filter({hasText:'虾类'})).toHaveCount(20)
    await page.locator('.el-pagination .btn-next').click()
    await expect(rows).toHaveCount(5)
    await expect(rows.filter({hasText:/GROUP-2[67]/})).toHaveCount(0)
    await button('编辑',rows.first()).click()
    const dialog = page.getByRole('dialog')
    await expect(dialog).toContainText('编辑商品')
    await button('取消',dialog).click()
    await button('新增商品').click()
    await expect(dialog).toContainText('新增商品')
    await expect(dialog.locator('.el-select').first()).toContainText('虾类')
    await button('取消',dialog).click()
    await keyword.fill('GROUP-09')
    await keyword.press('Enter')
    await expect(rows).toHaveCount(1)
    await expect(rows.first()).toContainText('下架')
    await page.getByRole('button',{name:/返回食品大类/}).click()
    await expect(keyword).toHaveValue('GROUP-')
    await expect(page.getByPlaceholder('搜索大类名称')).toHaveValue('虾')
    await expect(entry('虾类').locator('.count')).toHaveText(/25\s*款/)
    console.log('PASS group counts, hidden/uncategorized items, page 2, edit/create and filter restore')

    await button('前置仓管理').click()
    const manager = page.locator('.warehouse-manager')
    await expect(entry('成华区',manager)).toContainText('启用 1 · 停用 1')
    await expect(entry('锦江区',manager)).toBeVisible()
    await expect(entry('未分区',manager)).toBeVisible()
    await snap('warehouse',manager)
    await entry('成华区',manager).click()
    const points = manager.locator('tbody tr')
    await expect(points).toHaveCount(2)
    await expect(points.filter({hasText:'北仓'})).toContainText('已停用')
    await snap('district-detail',manager)
    await button('编辑',points.filter({hasText:'东郊仓'})).click()
    await manager.getByPlaceholder('自动识别为成华区').fill('武侯区')
    await manager.locator('h2').click()
    await button('保存仓点',manager).click()
    await expect(manager.locator('.breadcrumb')).toContainText('武侯区')
    await expect(points).toHaveCount(2)
    await expect(points.filter({hasText:'东郊仓'})).toContainText('四川省成都市成华区建设路一号')
    await button('返回区县',manager).click()
    await entry('未分区',manager).click()
    await expect(points.filter({hasText:'老仓点'})).toHaveCount(1)
    console.log('PASS district from address/name, manual override, inactive and unclassified warehouses')

    await page.goto(site+'/qicai/orders')
    await expect(entry('武侯区').locator('.count')).toHaveText(/2\s*仓/)
    await page.getByPlaceholder('搜索区县、仓点名称或地址').fill('东郊仓')
    await entry('武侯区').click()
    await expect(rows).toHaveCount(1)
    await button('查看仓内订单').click()
    await expect(button('导出 Excel')).toBeVisible()
    await button('返回前置仓').click()
    await expect(rows.first()).toContainText('东郊仓')
    await button('返回区县').click()
    await expect(page.getByPlaceholder('搜索区县、仓点名称或地址')).toHaveValue('东郊仓')
    await page.goto(site+'/qicai/dashboard')
    await expect(entry('武侯区')).toBeVisible()
    await expect(button('按大类查看商品')).toBeInViewport()
    await expect(page.locator('.el-loading-mask:visible')).toHaveCount(0)
    await snap('overview-entry')
    await button('按大类查看商品').click()
    await expect(entry('虾类')).toBeVisible()
    const refresh = button('刷新数据')
    const prior = versionChecks
    versionMode='offline'
    await Promise.all([page.waitForResponse(r=>r.url().includes('/admin/product-groups')),refresh.click()])
    await expect.poll(()=>versionChecks).toBe(prior+1)
    await expect(entry('虾类')).toBeVisible()
    versionMode='changed'
    await refresh.click()
    const prompt=page.locator('.el-message-box')
    await expect(prompt).toContainText('后台有新版本')
    await button('稍后',prompt).click()
    await expect(prompt).toBeHidden()
    await refresh.click()
    await expect(prompt).toBeVisible()
    versionMode='current'
    await Promise.all([page.waitForEvent('domcontentloaded'),button('重新加载',prompt).click()])
    await expect(entry('虾类')).toBeVisible()
    await expect(page.locator('.el-message-box')).toHaveCount(0)
    console.log('PASS login check, direct category navigation, failed update check, defer and reload')
    await page.goto(site+'/qicai/commissions?tab=partners')
    await entry('武侯区').click()
    await expect(page.locator('tbody tr').filter({hasText:'东郊仓'})).toHaveCount(1)
    console.log('PASS orders, nested back navigation, dashboard and accounts')
    const fresh=await browser.newPage()
    try {
      await fresh.route(site+'/index.html',route=>route.fulfill({
        contentType:'text/html', body:'<script type="module" src="/static/js/index-another-build.js"></script>'
      }))
      await fresh.goto(site+'/qicai/products?v=20261215-003')
      await fresh.getByPlaceholder('账号').fill('admin')
      await fresh.getByPlaceholder('密码').fill(password)
      await fresh.getByRole('button',{name:/登\s*录/}).click()
      await expect(fresh.locator('.el-message-box')).toContainText('后台有新版本')
      await button('稍后',fresh.locator('.el-message-box')).click()
      await expect(entry('虾类',fresh)).toBeVisible()
      await expect(fresh).toHaveURL(site+'/qicai/products?v=20261215-003')
      console.log('PASS stale login page offers reload and retains requested product URL')
    } finally { await fresh.close() }
    assert.deepEqual(errors,[])
  } catch (e) {
    console.error('errors',errors)
    await snap('groups-error')
    throw e
  } finally {
    await browser.close()
  }
}
main().catch(err=>{ console.error(err);process.exitCode=1 })
