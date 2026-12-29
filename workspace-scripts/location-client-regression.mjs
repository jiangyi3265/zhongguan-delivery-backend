import fs from 'node:fs/promises'
import path from 'node:path'
import vm from 'node:vm'
import assert from 'node:assert/strict'
const root = path.resolve(import.meta.dirname, '..'), out = path.resolve(process.env.QICAI_EVIDENCE_DIR || 'tmp/remediation-20261017/frontend')
const report = { startedAt: new Date().toISOString(), kind: 'Actual location helper/page source with synthetic wx device callbacks. Not real native map, permission or physical phone evidence.', checks: [] }
const selected = { deliveryLatitude: 31.2304, deliveryLongitude: 121.4737, deliveryLocationName: '合成收货点' }
const sources = await Promise.all(['privacy.js','location.js'].map(name =>
  fs.readFile(path.join(root, '三端配送小程序/common', name), 'utf8')))
function platformSource(src, platform) {
  let keep = true
  return src.split(/\r?\n/).filter(line => {
    const guard = line.match(/\/\/ #(ifdef|ifndef) (\S+)/)
    if (guard) { keep = (guard[2] === platform) === (guard[1] === 'ifdef'); return false }
    if (line.includes('// #endif')) { keep = true; return false }
    return keep && !line.startsWith('import ')
  }).join('\n').replace(/^export /gm, '')
}
async function helper(platform, overrides = {}) {
  const calls = [], storage = new Map()
  const ctx = { reactive: value => value, wx: {requirePrivacyAuthorize: o => o.success({})}, uni: {
    getStorageSync: key => storage.get(key), setStorageSync: (key, value) => storage.set(key, value),
    removeStorageSync: key => storage.delete(key),
    showToast: x => calls.push({type: 'toast', ...x}),
    getLocation: o => { calls.push({type: 'locate', system: o.type}); o.success({latitude: selected.deliveryLatitude, longitude: selected.deliveryLongitude}) },
    chooseLocation: o => { calls.push({type: 'choose'}); o.success({latitude: selected.deliveryLatitude, longitude: selected.deliveryLongitude, name: selected.deliveryLocationName, address: '合成详细地址'}) },
    openLocation: o => { calls.push({type: 'open', ...o}); o.success({}) }, ...overrides
  }}
  vm.runInNewContext(sources.map(src => platformSource(src, platform)).join('\n'), ctx)
  ctx.acceptPrivacyConsent()
  return { ctx, calls }
}
async function test(name, run) { try { await run(); report.checks.push({ name, passed: true }) } catch (error) { report.checks.push({ name, passed: false, error: error.stack }); process.exitCode = 1 } }
await test('MP chosen location preserves GCJ-02 values and provider address', async () => { const { ctx } = await helper('MP-WEIXIN'); assert.equal(ctx.canChooseLocation(), true); const result = await ctx.chooseDeliveryLocation(); assert.equal(result.deliveryLatitude, selected.deliveryLatitude); assert.equal(result.deliveryLongitude, selected.deliveryLongitude); assert.equal(result.deliveryLocationName, selected.deliveryLocationName); assert.equal(result.address, '合成详细地址') })
await test('Warehouse recommendation requests GCJ-02 coordinates after WeChat privacy permission', async () => {
  const {ctx, calls} = await helper('MP-WEIXIN')
  ctx.wx.requirePrivacyAuthorize = o => { calls.push({type: 'privacy'}); o.success({}) }
  const position = await ctx.currentWarehouseLocation()
  assert.deepEqual(calls, [{type: 'privacy'}, {type: 'locate', system: 'gcj02'}])
  assert.equal(position.latitude, selected.deliveryLatitude)
  assert.equal(position.longitude, selected.deliveryLongitude)
})
await test('Missing storefront privacy consent blocks both native permission and coordinates', async () => {
  const {ctx, calls} = await helper('MP-WEIXIN')
  ctx.clearPrivacyConsent()
  ctx.wx.requirePrivacyAuthorize = () => assert.fail('Native privacy authorization must not start')
  await assert.rejects(ctx.currentWarehouseLocation(), error => error.qicaiHandled === true)
  assert.deepEqual(calls.map(c => c.type), ['toast'])
})
await test('Declining WeChat privacy authorization prevents the warehouse position request', async () => {
  const {ctx, calls} = await helper('MP-WEIXIN')
  ctx.wx.requirePrivacyAuthorize = o => o.fail({errMsg: 'deny'})
  assert.equal(await ctx.currentWarehouseLocation(), null)
  assert.deepEqual(calls.map(c => c.type), ['toast'])
  assert.match(calls[0].title, /隐私保护/)
})
await test('Warehouse geolocation denial leaves manual warehouse selection available', async () => {
  const {ctx, calls} = await helper('MP-WEIXIN', {getLocation: o => o.fail({errMsg: 'getLocation:fail auth deny'})})
  assert.equal(await ctx.currentWarehouseLocation(), null)
  assert.match(calls[0].title, /手动选择前置仓/)
})
await test('Missing, null, blank, nonfinite or out-of-range location is never defaulted to zero', async () => { const { ctx } = await helper('MP-WEIXIN'); for (const candidate of [{}, { ...selected, deliveryLatitude: null }, { ...selected, deliveryLongitude: '' }, { ...selected, deliveryLatitude: 91 }, { ...selected, deliveryLongitude: Infinity }, { ...selected, deliveryLocationName: '' }]) assert.equal(ctx.hasDeliveryLocation(candidate), false); assert.equal(ctx.hasDeliveryLocation(selected), true) })
await test('User cancel preserves form: choose returns null without success/toast', async () => { const { ctx, calls } = await helper('MP-WEIXIN', { chooseLocation: o => o.fail({ errMsg: 'chooseLocation:fail cancel' }) }); assert.equal(await ctx.chooseDeliveryLocation(), null); assert.equal(calls.length, 0) })
await test('Permission denied reports recoverable failure and returns no fake location', async () => { const { ctx, calls } = await helper('MP-WEIXIN', { chooseLocation: o => o.fail({ errMsg: 'chooseLocation:fail auth deny' }) }); assert.equal(await ctx.chooseDeliveryLocation(), null); assert.match(calls[0].title, /权限/); assert.equal(calls[0].icon, 'none') })
await test('Navigation uses persisted coordinates, name and unchanged order address', async () => { const { ctx, calls } = await helper('MP-WEIXIN'); assert.equal(await ctx.openDeliveryLocation({ ...selected, deliveryAddress: '原始订单详细地址' }), true); const opened = calls.find(x => x.type === 'open'); assert.equal(opened.latitude, selected.deliveryLatitude); assert.equal(opened.longitude, selected.deliveryLongitude); assert.equal(opened.address, '原始订单详细地址'); assert.equal(opened.name, selected.deliveryLocationName) })
await test('Legacy order without location cannot invoke native navigation', async () => { const { ctx, calls } = await helper('MP-WEIXIN'); assert.equal(await ctx.openDeliveryLocation({ deliveryAddress: '原始地址' }), false); assert(!calls.some(x => x.type === 'open')); assert.match(calls[0].title, /补选/) })
await test('Native navigation failure is visible and never reported as success', async () => { const { ctx, calls } = await helper('MP-WEIXIN', { openLocation: o => o.fail({ errMsg: 'openLocation:fail unavailable' }) }); assert.equal(await ctx.openDeliveryLocation(selected), false); assert(calls.some(x => x.type === 'toast')) })
await test('H5 has no fake wx location or provider calls', async () => { const { ctx, calls } = await helper('H5'); assert.equal(ctx.canChooseLocation(), false); assert.equal(await ctx.chooseDeliveryLocation(), null); assert.equal(await ctx.openDeliveryLocation(selected), false); assert(!calls.some(x => ['choose', 'open'].includes(x.type))); assert(calls.every(x => /微信小程序/.test(x.title))) })
report.endedAt = new Date().toISOString(); report.exitCode = process.exitCode || 0
await fs.mkdir(out, { recursive: true }); await fs.writeFile(path.join(out, 'location-client-results.json'), JSON.stringify(report, null, 2)); console.log(JSON.stringify({ checks: report.checks.length, failed: report.checks.filter(x => !x.passed).length, exitCode: report.exitCode }))
