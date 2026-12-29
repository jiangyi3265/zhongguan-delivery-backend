const { chromium, expect } = require('./playwright-runtime.cjs').test
const assert = require('node:assert/strict'), fs = require('node:fs'), path = require('node:path')
const base = process.env.QICAI_BASE_URL, out = process.env.QICAI_EVIDENCE_DIR, password = process.env.QICAI_ADMIN_PASSWORD
assert.equal(process.env.QICAI_ISOLATED_TEST, '1'); assert.equal(base, 'http://127.0.0.1:15190')
const consent = { 'X-Qicai-Privacy-Accepted': '1', 'X-Qicai-Privacy-Version': '2026-10-27.1' }
let browser, admin, customer, business
const checks = [], errors = []
async function call(url, method = 'GET', body, token, adminAuth = false, expected = 200) {
  const response = await fetch(base + url, { method, headers: { 'Content-Type': 'application/json', ...consent, ...(token ? { [adminAuth ? 'Authorization' : 'X-Qicai-Token']: adminAuth ? 'Bearer ' + token : token } : {}) }, body: body === undefined ? undefined : JSON.stringify(body) })
  const data = await response.json(); assert.equal(data.code, expected, url + ': ' + data.msg); return data.data ?? data
}
const a = (url, method, body) => call('/qicai/admin' + url, method, body, admin, true)
const m = (url, method, body, token = customer) => call('/qicai/mobile' + url, method, body, token)
const pass = message => { checks.push(message); console.log('PASS ' + message) }
function monitor(page) { page.on('pageerror', e => errors.push(e.message)); page.on('console', m => { if (m.type() === 'error') errors.push(m.text()) }); page.on('requestfailed', r => errors.push(r.url() + ': ' + r.failure()?.errorText)) }
;(async () => { try {
  admin = (await call('/login', 'POST', { username: 'admin', password })).token
  customer = (await m('/auth/login', 'POST', { audience: 'consumer', phone: '13810101110', password }, null)).token
  business = (await m('/auth/login', 'POST', { audience: 'business', phone: '13810101111', password }, null)).token
  const orders = await m('/orders'), order = orders.rows.find(o => o.status === 'COMPLETED')
  assert(order); assert.match(order.pickupCode, /^[1-9][0-9]{5}$/); assert.equal(order.pickupCodeValid, true)
  const detail = await m('/orders/' + order.id), back = await a('/orders/' + order.id)
  assert.equal(order.pickupCode, detail.pickupCode); assert.equal(order.pickupCode, back.pickupCode)
  await call('/qicai/mobile/orders/' + order.id, 'GET', undefined, business, false, 404)
  const found = await a('/orders?audience=consumer&forwardWarehouseId=' + detail.forwardWarehouse.id + '&keyword=' + order.pickupCode)
  assert(found.rows.some(o => o.id === order.id && o.pickupCode === order.pickupCode))
  pass('客户列表、详情与后台同码；按码查单成功，其他客户不能读取')
  const wh = (await a('/forward-warehouses')).find(w => w.id === detail.forwardWarehouse.id)
  const request = { productId: 1, quantity: 1, contactName: '提货客户', contactPhone: '13810101110', deliveryAddress: '测试', forwardWarehouseId: wh.id, forwardWarehouseVersion: wh.version, idempotencyKey: 'pickup-retry-test' }
  const retry = await Promise.all([m('/orders', 'POST', request), m('/orders', 'POST', request)])
  assert.equal(retry[0].id, retry[1].id); assert.equal(retry[0].pickupCode, retry[1].pickupCode); assert.notEqual(order.pickupCode, retry[0].pickupCode)
  await a('/orders/' + retry[0].id + '/cancel', 'POST')
  assert.equal((await m('/orders/' + retry[0].id)).pickupCodeValid, false)
  pass('并发重复提交不换码；不同订单不重码；取消后不可用于提货')
  browser = await chromium.launch({ headless: true, executablePath: 'C:/Program Files/Google/Chrome/Application/chrome.exe' })
  const mobile = await browser.newPage({ viewport: { width: 390, height: 844 } }); monitor(mobile)
  await mobile.goto(process.env.QICAI_H5_URL + '/#/pages/auth/login?audience=consumer&returnTo=orders')
  await mobile.locator('.privacy-check').click(); await mobile.locator('uni-button').filter({ hasText: /^同意并继续$/ }).click()
  await mobile.locator('uni-input').filter({ hasText: '请输入手机号' }).locator('input').fill('13810101110'); await mobile.locator('uni-input').filter({ hasText: '请输入密码' }).locator('input').fill(password); await mobile.locator('.login__button').click()
  await mobile.waitForURL(/pages\/buyer\/orders/)
  const card = mobile.locator('.order').filter({ has: mobile.locator('.pickup-code__number', { hasText: order.pickupCode }) })
  await expect(card.locator('.pickup-code__number')).toHaveText(order.pickupCode)
  await mobile.screenshot({ path: path.join(out, 'pickup-customer-orders.png'), fullPage: true })
  await card.locator('uni-button').filter({ hasText: /^查看提货码$/ }).click(); await mobile.waitForURL(/pages\/buyer\/delivery/)
  await expect(mobile.locator('.pickup-code__number')).toHaveText(order.pickupCode)
  await expect(mobile.locator('.pickup-code__hint')).toContainText('前置仓工作人员')
  assert(await mobile.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
  await mobile.screenshot({ path: path.join(out, 'pickup-customer-detail.png'), fullPage: true })
  pass('手机实际登录后可在列表出示数字码，已送达订单仍可打开提货码，无横向溢出')
  const adminPage = await browser.newPage({ viewport: { width: 1440, height: 950 } }); monitor(adminPage)
  await adminPage.goto(process.env.QICAI_ADMIN_URL + '/login'); await adminPage.getByPlaceholder('账号').fill('admin'); await adminPage.getByPlaceholder('密码').fill(password); await adminPage.getByRole('button', { name: /登.*录/ }).click(); await adminPage.waitForURL(/index/)
  await adminPage.goto(process.env.QICAI_ADMIN_URL + '/qicai/orders')
  await adminPage.getByPlaceholder('搜索区县、仓点名称或地址').fill(wh.name)
  await adminPage.locator('.directory .entry').click()
  await adminPage.locator('.warehouse-folders .el-table__row').filter({ hasText: wh.name }).getByRole('button', { name: '查看仓内订单' }).click()
  await adminPage.getByPlaceholder('提货码、订单号、联系人或电话').fill(order.pickupCode); await adminPage.getByRole('button', { name: '查询', exact: true }).click()
  const row = adminPage.locator('.el-table__row').filter({ hasText: order.pickupCode })
  await expect(row).toHaveCount(1); await row.getByRole('button', { name: '详情', exact: true }).click()
  await expect(adminPage.locator('.el-drawer .pickup-number')).toHaveText(order.pickupCode)
  await adminPage.screenshot({ path: path.join(out, 'pickup-admin-detail.png'), fullPage: true })
  pass('后台实际按提货码查询并打开对应订单，详情数字与客户端完全一致')
  assert.deepEqual(errors, [])
} catch (error) {
  if (browser) for (const [index, page] of browser.contexts().flatMap(c => c.pages()).entries()) await page.screenshot({ path: path.join(out, 'pickup-failure-' + index + '.png'), fullPage: true }).catch(() => {})
  throw error
} finally {
  if (browser) await browser.close()
  fs.writeFileSync(path.join(out, 'pickup-results.json'), JSON.stringify({ checks, errors }, null, 2))
} })().catch(error => { console.error(error); process.exitCode = 1 })
