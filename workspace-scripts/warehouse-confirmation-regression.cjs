// Run after building mp-weixin. Vue drives the real picker's lifecycle and prop watchers.
// Location permission and position are simulated. No customer data or network calls are used.
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const vm = require('node:vm')
const mobile = path.resolve(__dirname, '../三端配送小程序')
const build = path.join(mobile, 'dist/build/mp-weixin')
const { createRenderer, h, nextTick, reactive, ref } = require(require.resolve('vue', {paths: [mobile]}))
const renderer = createRenderer({
  createComment: () => ({}), insert() {}, remove() {}, parentNode() {}, nextSibling() {}
})
const far = { id: 10, version: 2, name: '城南仓', address: '南路1号', latitude: 30.55, longitude: 104.06 }
const near = { id: 20, version: 1, name: '城北仓', address: '北路2号', latitude: 30.70, longitude: 104.10 }

function load(file, modules, capture) {
  const exports = {}
  const source = fs.readFileSync(path.join(build, file), 'utf8')
  const run = vm.runInThisContext('(function(require,exports,wx){' + source + '\n})', {filename: file})
  run(id => {
    const name = path.basename(id)
    assert(Object.hasOwn(modules, name), 'Unexpected dependency ' + id)
    return modules[name]
  }, exports, {createComponent: capture, createPage: capture})
  return exports
}

function mountPicker({native = true, groupMode = false, points = [far, near], remembered = null, preferred = null} = {}) {
  let positionRequests = 0, resolvePosition, options
  const events = []
  const vendor = { index: {showToast() {}}, _export_sfc: definition => definition }
  const modules = { 'vendor.js': vendor, 'privacy.js': {} }
  modules['location.js'] = {
    ...load('common/location.js', modules),
    canChooseLocation: () => native,
    currentWarehouseLocation() {
      positionRequests++
      return new Promise(resolve => { resolvePosition = resolve })
    }
  }
  modules['warehouse-district.js'] = load('common/warehouse-district.js', {})
  load('components/WarehousePicker.js', modules, definition => { options = definition })
  const component = { ...options, render: () => null }
  const pickerRef = ref()
  const props = reactive({points, groupMode, remembered, preferred, active: true, selectedId: 0})
  const app = renderer.createApp({render: () => h(component, {
    ...props, ref: pickerRef, onSelect(point) { events.push(point); props.selectedId = point.id }
  })})
  app.mount({})
  return {
    picker: pickerRef.value, props, events, requests: () => positionRequests,
    async locateAt(coords) { assert(resolvePosition); resolvePosition(coords); await nextTick(); await nextTick() },
    unmount: () => app.unmount()
  }
}

async function verifyCheckout() {
  const toasts = [], submissions = []
  const storage = new Map([['qc_warehouse_1', {id: far.id, version: far.version}]])
  const vendor = { _export_sfc: definition => definition, index: {
    getStorageSync: key => storage.get(key), setStorageSync: (key, value) => storage.set(key, value),
    showToast: ({title}) => toasts.push(title)
  }}
  const api = {
    profile: async () => ({id: 1, audience: 'consumer', contactName: '测试', phone: '13900000000'}),
    product: async () => ({id: 3, price: 20, stock: 3}),
    coupons: async () => [{claimStatus: 'AVAILABLE', thresholdAmount: 0, discountAmount: 1, customerCouponId: 1}],
    forwardWarehouses: async () => [far, near]
  }
  const modules = {
    'vendor.js': vendor, 'privacy.js': {}, 'arrival-notice.js': {}, 'payment.js': {}, 'group-buy.js': load('common/group-buy.js',{}),
    'api.js': {api, getToken: () => 'test-token', getSessionRevision: () => 1, productKind: () => 'default'},
    'session.js': {formatPrice: String, getProductPrice: product => Number(product.price), setAudience() {}},
    'store-features.js': {refreshStoreFeatures: async () => {}}
  }
  modules['fulfillment.js'] = load('common/fulfillment.js', {})
  modules['cart.js'] = load('common/cart.js', modules)
  modules['group-share.js'] = load('common/group-share.js', modules)
  modules['location.js'] = load('common/location.js', modules)
  let options
  load('pages/buyer/checkout.js', modules, definition => { options = definition })
  const page = Object.assign(options.data(), options.methods, {
    sessionRevision: 1, productId: '3', purchaseEnabled: true, privacyGranted: true,
    sendSubmission: async pending => submissions.push(pending.payload)
  })
  for (const [key, getter] of Object.entries(options.computed))
    Object.defineProperty(page, key, {get: () => getter.call(page)})
  await page.load()
  assert.equal(page.rememberedWarehouse.id, far.id)
  assert.equal(page.selectedWarehouseId, 0)
  assert.equal(page.couponPickerOpen, false)
  await page.submit()
  assert.equal(toasts.at(-1), '请选择前置仓')
  assert.equal(submissions.length, 0)
  page.selectWarehouse(near)
  assert.equal(page.couponPickerOpen, true)
  await page.submit()
  assert.equal(submissions.length, 1)
  assert.deepEqual(storage.get('qc_warehouse_1'), {id: near.id, version: near.version})
  assert.equal(submissions[0].forwardWarehouseId, near.id)
  assert.equal(submissions[0].forwardWarehouseVersion, near.version)
  assert.equal(submissions[0].deliveryAddress, near.address)
  assert.equal(submissions[0].campaignId, undefined)
  assert.equal(page.submissionStorageKey(),'qc_pending_order_1_3')
  // Open a fresh checkout with the choice made on the cover, including after an account sign-in.
  for (const mode of ['DELIVERY','IN_STOCK']) {
    modules['fulfillment.js'].chooseWarehouse(mode,near)
    storage.delete('qc_pending_order_1_3')
    const checkout = newPage(options)
    let submitted
    checkout.sendSubmission = async pending => { submitted = pending.payload }
    await options.onLoad.call(checkout,{id:'3'})
    assert.equal(checkout.selectedWarehouseId,near.id)
    assert.equal(checkout.inStock,mode==='IN_STOCK')
    await checkout.submit()
    assert.equal(submitted.forwardWarehouseId,near.id)
    assert.equal(submitted.fulfillmentMode,mode==='IN_STOCK' ? 'IN_STOCK' : undefined)
    storage.delete('qc_pending_order_1_3')
    modules['fulfillment.js'].chooseWarehouse(mode,{...near,version:0})
    const stale = newPage(options)
    await options.onLoad.call(stale,{id:'3'})
    assert.equal(stale.selectedWarehouseId,0)
  }
  console.log('PASS both cover choices reach checkout, old warehouse versions require confirmation')
  // Simulate a fresh share launch without any selection.
  modules['fulfillment.js'] = load('common/fulfillment.js', {})
  api.groupBuys = async ({warehouseId}) => [{ campaignId:71, productId:3, groupPrice:12.34, warehouseId, targetQty:4, paidQty:2 }]
  const group = Object.assign(options.data(), options.methods, {
    purchaseEnabled:true, privacyGranted:true, sendSubmission:async pending=>submissions.push(pending.payload)
  })
  for (const [key,getter] of Object.entries(options.computed))
    Object.defineProperty(group,key,{get:()=>getter.call(group)})
  await options.onLoad.call(group,{id:'3',campaignId:'71',warehouseId:'20',warehouseVersion:'1'})
  assert.equal(group.preferredPoint.id,near.id)
  assert.deepEqual(group.warehousePoints,[near])
  assert.equal(group.group.warehouseId,near.id)
  assert.equal(group.selectedWarehouseId,0)
  group.selectWarehouse(far)
  assert.equal(group.selectedWarehouseId,0)
  assert.notEqual(group.submissionStorageKey(),page.submissionStorageKey())
  group.selectWarehouse(near)
  await nextTick()
  group.change(1)
  assert.equal(group.couponPickerOpen,false)
  assert.equal(group.progress.warehouseId,near.id)
  await group.submit()
  assert.equal(submissions[1].campaignId,71)
  assert.equal(submissions[1].expectedUnitPrice,'12.34')
  assert.equal(submissions[1].expectedPayableAmount,'24.68')
  assert.equal(submissions[1].customerCouponId,undefined)
  assert.equal(submissions[1].forwardWarehouseId,near.id)
  let groupOptions, url
  vendor.index.navigateTo = o => {url=o.url}
  let shareMenu=false
  vendor.wx$1 = {hideShareMenu(){shareMenu=false},showShareMenu(){shareMenu=true}}
  modules['store-features.js'].requirePurchasing=async()=>true
  modules['wechat-session.js']={ensureWechatSession:async()=>{}}
  load('pages/catalog/group-buy.js',modules,definition=>{groupOptions=definition})
  function newPage(definition) {
    const instance=Object.assign(definition.data(),definition.methods,{purchaseEnabled:true,privacyGranted:true})
    for(const [key,getter] of Object.entries(definition.computed)) Object.defineProperty(instance,key,{get:()=>getter.call(instance)})
    return instance
  }
  const offer=newPage(groupOptions)
  const nearCode='a'.repeat(32),farCode='b'.repeat(32)
  groupOptions.onLoad.call(offer,{campaignId:71,warehouseId:near.id})
  const activities=async ({warehouseId})=>[71,72].map(campaignId=>({campaignId,name:'测试',productId:3,groupPrice:12.34,warehouseId,unit:'盒',serverTime:Date.now(),cutoffAt:Date.now()+50000,targetQty:5,paidQty:warehouseId===near.id?2:1,groupInviteCode:warehouseId===near.id?nearCode:farCode}))
  api.groupBuys=activities
  const link='/pages/catalog/group-buy?warehouseId=20&campaignId=71&groupInviteCode='+nearCode
  const parse=url=>Object.fromEntries(new URL(url,'https://example.test').searchParams)
  try {
    await offer.start()
    assert.equal(offer.point.id,near.id)
    assert.equal(offer.rows.length,1)
    assert.equal(offer.rows[0].paidQty,2)
    const event={target:{dataset:{id:'71'}}}
    assert.equal(groupOptions.onShareAppMessage.call(offer,event).path,link)
    await offer.previewProgress(71)
    assert.equal(offer.previewCurrent,true)
    assert.match(offer.preview.title,/已拼 2 盒，还差 3 盒/)
    offer.preview.imageUrl='wxfile://poster.png'
    assert.equal(groupOptions.onShareAppMessage.call(offer,event).imageUrl,offer.preview.imageUrl)
    offer.rows[0].paidQty=5;offer.rows[0].state='WON'
    assert.equal(offer.previewCurrent,false)
    const won=groupOptions.onShareAppMessage.call(offer,event)
    assert.match(won.title,/已拼 5 盒，已成团/)
    assert.equal(won.imageUrl,undefined)
    assert.equal(won.path,link)
    offer.preview=null; await offer.refresh()
    offer.choose(far); await nextTick()
    assert.equal(offer.point.id,near.id)
    assert.equal(offer.rows[0].paidQty,2)
    assert.equal(groupOptions.onShareAppMessage.call(offer,{}).path,link)
    await offer.join(71)
    assert.equal(url,'/pages/buyer/checkout?id=3&campaignId=71&warehouseId=20&warehouseVersion=1&groupInviteCode='+nearCode)
    const checkout=newPage(options)
    const target=parse(url)
    storage.set('qc_warehouse_1',{id:far.id,version:far.version})
    await options.onLoad.call(checkout,target)
    assert.deepEqual(checkout.warehousePoints,[near])
    assert.equal(checkout.rememberedWarehouse,null)
    assert.notEqual(checkout.submissionStorageKey(),group.submissionStorageKey())
    checkout.selectWarehouse(far)
    assert.equal(checkout.selectedWarehouseId,0)
    await checkout.submit()
    assert.equal(toasts.at(-1),'请先确认邀请的提货仓')
    checkout.selectWarehouse(near);await nextTick()
    assert.equal(checkout.progress.warehouseId,near.id)
    assert.equal(storage.get('qc_warehouse_1').id,far.id)
    assert.equal(checkout.matchesInvite({...submissions[1],forwardWarehouseId:far.id,groupInviteCode:nearCode}),false)
    let payload
    api.createOrder=async body=>{payload=body;return {id:99}}
    checkout.acceptOrder=async()=>{}
    await checkout.submit()
    assert.equal(payload.forwardWarehouseId,near.id)
    assert.equal(payload.groupInviteCode,nearCode)
    assert.equal(payload.campaignId,71)
    const replay=newPage(options)
    await options.onLoad.call(replay,{...target,warehouseId:far.id,warehouseVersion:far.version})
    assert.match(replay.error,/上次提交与本次邀请不符/)
    storage.delete(checkout.submissionStorageKey())
    const mismatch=newPage(options)
    await options.onLoad.call(mismatch,{...target,warehouseId:far.id,warehouseVersion:far.version})
    assert.match(mismatch.error,/已变化/)
    const stale=newPage(options)
    await options.onLoad.call(stale,{...target,warehouseVersion:near.version+1})
    assert.match(stale.error,/已变化/)
    api.groupBuys=async()=>[]
    await offer.refresh()
    assert.equal(offer.rows.length,0)
    assert.equal(offer.shareable,false)
  } finally {offer.stop()}
  api.groupBuys=activities
  const forwarded=newPage(groupOptions)
  groupOptions.onLoad.call(forwarded,parse(link))
  try {
    await forwarded.start()
    assert.equal(groupOptions.onShareAppMessage.call(forwarded,{}).path,link)
    api.forwardWarehouses=async()=>[far]
    await forwarded.start()
    assert.match(forwarded.error,/停用/)
    assert.equal(forwarded.rows.length,0)
    assert.equal(forwarded.warehouseId,near.id)
    api.forwardWarehouses=async()=>[far,near]
  } finally {forwarded.stop()}
  for(const query of [{campaignId:'71'},{warehouseId:'0'},{...parse(link),warehouseId:far.id},{...parse(link),groupInviteCode:'bad'}]) {
    const invalid=newPage(groupOptions)
    groupOptions.onLoad.call(invalid,query)
    try {await invalid.start();assert.equal(invalid.rows.length,0);assert.equal(invalid.shareable,false)}
    finally {invalid.stop()}
  }
  const direct=newPage(groupOptions)
  groupOptions.onLoad.call(direct,{})
  try {
    const queries=[]
    const universal={campaignId:72,name:'全仓商品',productId:4,unit:'盒',groupPrice:12.34,
      warehouseId:null,state:null,paidQty:null,targetQty:5,serverTime:Date.now(),cutoffAt:Date.now()+50000}
    api.groupBuys=async params=>{
      queries.push(params)
      if(params.warehouseId)return activities(params)
      return [universal, (await activities({warehouseId:near.id}))[0]]
    }
    await direct.start()
    assert.deepEqual(queries,[{}], 'Only ask for universal offers before picking a warehouse')
    assert.deepEqual(direct.displayedRows,[universal], 'Never preview rows belonging to a specific warehouse')
    assert.equal(direct.point,undefined)
    assert.equal(direct.shareable,false)
    assert.equal(shareMenu,false)
    url=undefined
    await direct.join(72)
    await direct.previewProgress(72)
    assert.equal(url,undefined)
    assert.equal(direct.preview,null)
    assert.match(groupOptions.onShareAppMessage.call(direct,{}).title,/失效/)
    let scrolled
    vendor.index.pageScrollTo=options=>{scrolled=options.scrollTop}
    direct.pickFor(72)
    assert.equal(scrolled,0)
    assert.equal(direct.focusedOffer,universal)
    direct.choose({...near, version: near.version+1})
    assert.deepEqual(queries,[{}], 'Ignore a stale selection')
    direct.choose(near);await new Promise(resolve=>setImmediate(resolve))
    assert.deepEqual(queries[1],{warehouseId:near.id})
    assert.deepEqual(direct.displayedRows.map(row=>row.campaignId),[72,71])
    assert(direct.displayedRows.every(row=>row.warehouseId===near.id && row.paidQty===2))
    groupOptions.watch.shareable.call(direct,direct.shareable)
    assert.equal(shareMenu,true)
    direct.switching=true
    assert.equal(direct.shareable,false)
    await direct.join(71)
    assert.equal(direct.joining,0)
    assert.match(groupOptions.onShareAppMessage.call(direct,{}).title,/失效/)
    direct.switching=false
    assert.equal(groupOptions.onShareAppMessage.call(direct,{target:{dataset:{id:'71'}}}).path,link)
    direct.choose(far);await new Promise(resolve=>setImmediate(resolve))
    assert.equal(direct.rows[0].paidQty,1)
    assert.equal(direct.focusedOffer,null)
    await direct.join(71)
    assert.equal(url,'/pages/buyer/checkout?id=3&campaignId=71&warehouseId=10&warehouseVersion=2')
    let reissue
    api.groupBuys=({warehouseId})=>warehouseId===near.id ? new Promise(resolve=>{reissue=resolve}) : Promise.resolve([])
    direct.choose(near)
    direct.choose(far)
    reissue(await activities({warehouseId:near.id}));await nextTick()
    assert.equal(direct.rows.length,0)
    assert.equal(direct.shareable,false)
    // The directory stays usable while the public catalog is still in flight.
    // Opening the group catalog again carries the selected delivery warehouse.
    const sameVisit=newPage(groupOptions)
    api.groupBuys=activities
    try { await sameVisit.start(); assert.equal(sameVisit.warehouseId,far.id) }
    finally { sameVisit.stop() }
    // Reload the module just as WeChat does on an independent cold start.
    modules['fulfillment.js']=load('common/fulfillment.js',{})
    load('pages/catalog/group-buy.js',modules,definition=>{groupOptions=definition})
    const fresh=newPage(groupOptions)
    try {
      let finishPreview
      api.groupBuys=params=>params.warehouseId ? activities(params) : new Promise(resolve=>{finishPreview=resolve})
      const pending=fresh.start()
      await new Promise(resolve=>setImmediate(resolve))
      assert.equal(fresh.loading,false)
      fresh.choose(near)
      await nextTick()
      finishPreview([universal])
      await pending
      assert.deepEqual(fresh.rows.map(row=>row.warehouseId),[near.id,near.id])
      assert.equal(fresh.shareable,true)
    } finally {fresh.stop()}
  } finally {direct.stop()}
  console.log('PASS universal preview, scoped progress, late responses, locked group invitations, forwarding, disabled warehouse, invalid links, invite checkout and cached order isolation')
}

function verifyGroupOrderMessages() {
  const { groupSummary, remaining } = load('common/group-buy.js', {})
  const message = (paymentStatus, state, memberState, refundStatus, paidQty = 15) =>
    groupSummary({ paymentStatus, groupBuy: {
      state, memberState, refundStatus, paidQty, targetQty: 20, serverTime: 1, cutoffAt: 200000, unit: '盒'
    } })
  assert.match(message('PAID', 'OPEN', 'WAITING'), /还差 5 盒/)
  assert.match(message('PAID', 'WON', 'READY', null, 20), /已成团/)
  assert.match(message('REFUNDING', 'LOST', 'FAILED', 'PROCESSING'), /正在全额原路退款/)
  assert.match(message('REFUNDED', 'LOST', 'FAILED', 'SUCCESS'), /已全额原路退款/)
  assert.match(message('PAID', 'LOST', 'FAILED', 'CLOSED'), /需核查/)
  assert.match(message('REFUNDING', 'LOST', 'FAILED', 'ABNORMAL'), /需核查/)
  assert.match(message('REFUNDING', 'WON', 'FAILED', 'APPROVED'), /超时付款/)
  assert.match(message('CLOSED', 'LOST', 'VOID'), /未付款/)
  assert.equal(remaining(1000, 1000), '00:00:00')
  assert.equal(remaining(1500, 1000), '00:00:01')
  console.log('PASS group progress, refund status, late payment, cancellation and cutoff messages')
}

async function run() {
  verifyGroupOrderMessages()
  const wxml = fs.readFileSync(path.join(build, 'components/WarehousePicker.wxml'), 'utf8')
  const heading = wxml.match(/<view class="picker-heading[^"]*">([\s\S]*?)<\/view>/)
  assert(heading && /<button\b[^>]*\bwx:if=/.test(heading[1]), 'Only offer the collapse/change toggle after a warehouse is selected')
  // Lists are deliberately in the wrong distance order. A previous visit chose the far warehouse.
  const c = mountPicker({remembered: far})
  assert.equal(c.requests(), 1)
  await c.locateAt({latitude: 30.699, longitude: 104.101})
  assert.equal(c.picker.candidate.id, near.id)
  assert.equal(c.events.length, 0, 'GPS must not submit a warehouse choice')
  c.picker.cancelWarehouse()
  assert.equal(c.events.length, 0)
  c.picker.choose(far)
  assert.equal(c.picker.candidate.id, far.id)
  assert.equal(c.events.length, 0)
  c.picker.confirmWarehouse()
  c.picker.confirmWarehouse()
  assert.deepEqual(c.events.map(p => [p.id, p.version]), [[far.id, far.version]])
  c.props.points = [...c.props.points]
  await nextTick()
  assert.equal(c.requests(), 1)
  c.picker.choose(near)
  c.picker.cancelWarehouse()
  assert.equal(c.props.selectedId, far.id)
  c.unmount()

  const manual = mountPicker()
  manual.picker.choose(far)
  await manual.locateAt(near)
  assert.equal(manual.picker.candidate.id, far.id, 'Late GPS must respect the manual choice')
  manual.props.points = [near, {...far, version: far.version + 1, address: '已变更的地址'}]
  await nextTick()
  manual.picker.confirmWarehouse()
  assert.equal(manual.events.length, 0, 'An obsolete warehouse version requires a fresh confirmation')
  manual.unmount()

  const searching = mountPicker({remembered: far})
  const farMarkerId = searching.picker.markers.find(marker => marker.callout.content === far.name).id
  searching.picker.searchWarehouses({detail: {value: far.name}})
  await searching.locateAt(near)
  assert.equal(searching.picker.keyword, far.name)
  assert.deepEqual(searching.picker.filtered.map(point => point.id), [far.id])
  assert.equal(searching.picker.candidate, null, 'Typing a search takes priority over a pending recommendation')
  searching.picker.searchWarehouses({detail: {value: near.name}})
  searching.picker.markerTap({detail: {markerId: farMarkerId}})
  assert.equal(searching.picker.candidate, null, 'Ignore a delayed tap on a marker that is no longer visible')
  const retry = searching.picker.locate()
  await searching.locateAt(near)
  await retry
  assert.equal(searching.picker.candidate.id, near.id, 'The customer can explicitly request a recommendation again')
  searching.picker.cancelWarehouse()
  searching.picker.markerTap({detail: {markerId: farMarkerId}})
  assert.equal(searching.picker.candidate.id, far.id, 'Sorting the map must not change a marker’s warehouse')
  assert.equal(searching.events.length, 0)
  searching.unmount()

  const denied = mountPicker()
  await denied.locateAt(null)
  assert.equal(denied.events.length, 0)
  assert.equal(denied.picker.candidate, null)
  denied.picker.markerTap({detail: {markerId: denied.picker.markers[0].id}})
  assert.equal(denied.picker.candidate.id, far.id)
  denied.picker.confirmWarehouse()
  assert.equal(denied.events[0].id, far.id)
  denied.unmount()

  const web = mountPicker({native: false, remembered: far})
  await nextTick()
  assert.equal(web.requests(), 0)
  assert.equal(web.picker.candidate.id, far.id)
  assert.equal(web.events.length, 0, 'A remembered warehouse is only a suggestion')
  web.unmount()

  const hidden = mountPicker()
  hidden.props.active = false
  await nextTick()
  await hidden.locateAt(near)
  hidden.picker.confirmWarehouse()
  assert.equal(hidden.events.length, 0)
  hidden.unmount()
  const departed = mountPicker()
  departed.unmount()
  await departed.locateAt(near)
  assert.equal(departed.picker.candidate, null)
  assert.equal(departed.events.length, 0)
  const empty = mountPicker({points: []})
  assert.equal(empty.requests(), 0)
  assert.equal(empty.events.length, 0)
  empty.unmount()
  const groupPicker=mountPicker({preferred:far,remembered:near})
  assert.equal(groupPicker.requests(),0)
  assert.equal(groupPicker.picker.candidate.id,far.id)
  assert.equal(groupPicker.events.length,0)
  groupPicker.picker.confirmWarehouse()
  assert.equal(groupPicker.events[0].id,far.id)
  groupPicker.unmount()
  const north = {...near, address:'四川省成都市成华区北路2号'}
  const south = {...far, district:' 武侯区 ', address:'成华区南路1号'}
  const points = [north, south, {...far, id: 30, address:'幸福小区北门'}]
  const manualDistrict = mountPicker({points})
  assert.equal(manualDistrict.picker.currentDistrict,undefined)
  assert.deepEqual(manualDistrict.picker.filtered,[])
  assert.equal(manualDistrict.picker.districts.at(-1).name,'未分区')
  manualDistrict.picker.selectDistrict('武侯区')
  await manualDistrict.locateAt(north)
  assert.equal(manualDistrict.picker.candidate,null,'A district selection must win against late GPS')
  assert.deepEqual(manualDistrict.picker.markers.map(m=>m.id), [south.id])
  manualDistrict.picker.searchWarehouses({detail:{value:'城南'}})
  manualDistrict.picker.selectDistrict('成华区')
  assert.equal(manualDistrict.picker.keyword,'')
  manualDistrict.picker.markerTap({detail:{markerId:south.id}})
  assert.equal(manualDistrict.picker.candidate,null)
  assert.equal(manualDistrict.picker.center.id,north.id)
  manualDistrict.picker.markerTap({detail:{markerId:north.id}})
  manualDistrict.picker.confirmWarehouse()
  await nextTick()
  manualDistrict.picker.toggle()
  assert.equal(manualDistrict.picker.currentDistrict,undefined)
  manualDistrict.picker.selectDistrict('武侯区')
  assert.equal(manualDistrict.picker.center.id,south.id)
  const gps = manualDistrict.picker.locate()
  await manualDistrict.locateAt(north)
  await gps
  assert.equal(manualDistrict.picker.candidate.id,north.id)
  manualDistrict.picker.cancelWarehouse()
  manualDistrict.props.points=[north,points[2]]
  await nextTick()
  assert.equal(manualDistrict.picker.district,'')
  manualDistrict.unmount()
  const singleDistrict=mountPicker({groupMode:true,points:[north,{...north,id:99}]})
  assert.equal(singleDistrict.picker.districts.length,1)
  assert.equal(singleDistrict.picker.filtered.length,0)
  singleDistrict.props.groupProduct='全仓通用商品'
  await nextTick()
  assert.equal(singleDistrict.picker.currentDistrict.name,'成华区')
  assert.equal(singleDistrict.picker.filtered.length,2)
  assert.equal(singleDistrict.events.length,0,'Never select a warehouse on behalf of the customer')
  singleDistrict.unmount()
  const directory=mountPicker({groupMode:true,points})
  directory.props.groupProduct='全仓通用商品'
  await nextTick()
  assert.equal(directory.picker.currentDistrict,undefined)
  assert.equal(directory.requests(),0)
  directory.picker.selectDistrict('成华区')
  assert.deepEqual(directory.picker.filtered.map(p=>p.id),[north.id])
  directory.picker.choose(directory.picker.filtered[0])
  assert.equal(directory.events[0].id,north.id)
  assert.equal(directory.picker.candidate,null)
  directory.unmount()
  console.log('PASS district selection, search reset, manual district, fallback, area change, GPS and group directory')
  await verifyCheckout()
  console.log('PASS nearest recommendation, cancellation, explicit confirmation, remembered warehouse, manual/map selection, late GPS, changed warehouse, checkout gating and confirmed order payload')
}
run().catch(error => { console.error(error); process.exitCode = 1 })
