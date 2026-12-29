// Exercise the compiled WeChat pages. All payment, network and consent results are local doubles.
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const vm = require('node:vm')
const build = path.resolve(__dirname, '../三端配送小程序/dist/build/mp-weixin')
const order = { id: 7, audience: 'consumer', status: 'PENDING_PAYMENT', paymentStatus: 'UNPAID' }

function client({ status = 'PAID', config = { enabled: true, templateId: 'local-template' }, choice = 'accept', settings = {}, afterSettings = {}, cancel = false, deferConsent = false } = {}) {
  const calls = []
  let reply
  let revision = 1
  const apiModule = {
    getSessionRevision: () => revision, getToken: () => 'local', paymentExpired: () => false,
    api: {
      paymentStatus: async () => ({ paymentStatus: status }),
      arrivalSubscription: async id => { calls.push(['config', id]); if (config instanceof Error) throw config; return config },
      subscribeArrival: async (id, body) => { calls.push(['save', id, body.templateId, body.accepted]) }
    }
  }
  const vendor = {
    index: { showToast() {}, redirectTo: () => calls.push(['orders']) },
    wx$1: { requestSubscribeMessage(options) {
      calls.push(['wechat', options.tmplIds[0]])
      reply = () => typeof choice === 'object' ? options.fail(choice) : options.success({ [options.tmplIds[0]]: choice })
      if (!deferConsent) reply()
    },
    getSetting(options) { assert.equal(options.withSubscriptions,true); options.success({subscriptionsSetting:settings}) },
    openSetting(options) { assert.equal(options.withSubscriptions,true); options.success({subscriptionsSetting:afterSettings}) } },
    _export_sfc: (options, properties) => Object.assign(options, Object.fromEntries(properties))
  }
  const modules = {
    'api.js': apiModule, 'vendor.js': vendor, 'privacy.js': {requirePrivacyConsent() {}},
    'payment.js': { payForOrder: async id => {
      calls.push(['payment', id])
      if (cancel) throw Object.assign(new Error('cancel'), { qicaiHandled: true })
      return { paymentStatus: status }
    } },
    'location.js': {canChooseLocation: () => false}, 'store-features.js': {}, 'session.js': {}
  }
  function load(file) {
    let options
    const exports = {}
    const capture = value => { options = value }
    vm.runInNewContext(fs.readFileSync(path.join(build, file), 'utf8'), {
      exports, require(id) { const name = path.posix.basename(id); assert(name in modules, name); return modules[name] },
      wx: { createPage: capture, createComponent: capture }, setTimeout() { return 1 }, clearTimeout() {}
    }, {filename:file})
    return options || exports
  }
  modules['fulfillment.js'] = load('common/fulfillment.js')
  modules['cart.js'] = load('common/cart.js')
  modules['group-buy.js'] = load('common/group-buy.js')
  modules['arrival-notice.js'] = load('common/arrival-notice.js')
  function page(name) {
    const options = load('pages/buyer/'+name+'.js')
    return Object.assign(options.data(), options.methods, {pageActive: true, sessionRevision: revision, clearSubmission() {}, load: async () => {}})
  }
  function prompt(offer, done) {
    const options = load('components/ArrivalNotice.js')
    return Object.assign(options.data(), options.methods, {
      order: offer.order, paymentTemplateId: offer.templateId, $emit(name, value) { assert.equal(name, 'dismiss'); done(value) }
    })
  }
  return {calls, page, prompt, answer() { reply() }, switchAccount() { revision++ }}
}

async function checkout(c, current = order, fresh = true) {
  const page = c.page('checkout')
  await page.acceptOrder(current, {}, fresh, page.generation)
  return page
}
async function run() {
  const markup = fs.readFileSync(path.join(build, 'components/ArrivalNotice.wxml'), 'utf8')
  const buttons = [...markup.matchAll(/<button\b[^>]*>[\s\S]*?<\/button>/g)].map(match => match[0])
  const actionButtons = buttons.filter(button => !button.includes('暂不开启'))
  assert.equal(actionButtons.length,4)
  assert(actionButtons.every(button => button.includes('data-eventsync="true"')), 'Subscription and settings actions must keep the user tap')
  for (const changeAccount of [false, true]) {
    const c = client({ deferConsent: true }), p = await checkout(c)
    const sheet = c.prompt(p.arrivalOffer, () => assert.fail('A destroyed prompt cannot dismiss a page'))
    const pending = sheet.subscribe()
    sheet.alive = false
    if (changeAccount) c.switchAccount()
    c.answer()
    await pending
    assert.equal(c.calls.filter(([name]) => name === 'save').length, changeAccount ? 0 : 1)
  }
  for (const paymentStatus of ['UNPAID', 'NO_PAYMENT_REQUIRED', 'NOT_REQUIRED']) {
    const c = client()
    const p = await checkout(c, {...order, paymentStatus})
    assert.equal(p.arrivalOffer.order.id, order.id)
    assert.equal(c.calls.some(([name]) => name === 'payment'), paymentStatus === 'UNPAID')
    assert(!c.calls.some(([name]) => name === 'wechat' || name === 'orders'))
    await c.prompt(p.arrivalOffer, () => p.finishCheckout()).subscribe()
    assert.deepEqual(c.calls.slice(-3), [['wechat','local-template'],['save',7,'local-template',true],['orders']])
  }
  for (const [choice,settings,feedback,canOpenSettings] of [
    ['reject', {}, '本次订阅未获允许',true],
    ['reject', {itemSettings:{'local-template':'reject'}}, '已记住',true],
    ['reject', {mainSwitch:false}, '已关闭',true],
    [{errCode:20004}, {}, '已关闭',true],
    ['ban', {}, '已停用',false],
    ['filter', {}, '已过滤',false],
    ['unknown', {}, '没有返回',false],
    [{errCode:10003}, {}, '10003',false]
  ]) {
    const c=client({choice,settings}), p=await checkout(c)
    const sheet=c.prompt(p.arrivalOffer,()=>assert.fail('Keep the explanation visible until the customer dismisses it'))
    await sheet.subscribe()
    assert(sheet.feedback.includes(feedback))
    assert.equal(sheet.offerSettings,canOpenSettings)
    if (canOpenSettings) {
      await sheet.openNoticeSettings()
      assert(sheet.feedback.includes('再点一次'))
    }
    assert.equal(c.calls.filter(([name])=>name==='wechat').length,1)
    assert(!c.calls.some(([name]) => name === 'save'))
    p.finishCheckout()
    assert.equal(c.calls.at(-1)[0], 'orders')
  }
  for (const options of [{status:'UNPAID'},{config:{enabled:false}},{config:{enabled:true,subscribed:true,templateId:'old'}},{config:Error('offline')}]) {
    const c=client(options), p=await checkout(c)
    assert.equal(p.arrivalOffer,null)
    assert.equal(c.calls.at(-1)[0],'orders')
  }
  const stock = {...order, fulfillmentMode: 'IN_STOCK'}
  for (const paymentStatus of ['UNPAID', 'NO_PAYMENT_REQUIRED']) {
    const c = client(), p = await checkout(c, {...stock, paymentStatus})
    assert.equal(p.arrivalOffer, null)
    assert.deepEqual(c.calls, paymentStatus === 'UNPAID' ? [['payment', 7], ['orders']] : [])
  }
  for (const method of ['pay', 'queryPayment']) {
    const c = client(), p = c.page('orders')
    await p[method](stock)
    assert.equal(p.arrivalOffer, null)
    assert(!c.calls.some(([k]) => ['config', 'wechat', 'save'].includes(k)))
  }
  console.log('PASS in-stock checkout, free order, pay retry and status query skip all arrival prompts')
  const cancelled=client({cancel:true})
  await assert.rejects(checkout(cancelled), /cancel/)
  assert.deepEqual(cancelled.calls,[['payment',7],['orders']])
  for (const [audience, fresh] of [['business',true],['consumer',false]]) {
    const c=client(); assert.equal((await checkout(c,{...order,audience},fresh)).arrivalOffer,null)
    assert(!c.calls.some(([name])=>name==='config'))
  }
  for (const method of ['pay', 'queryPayment']) {
    const c=client(), p=c.page('orders')
    await p[method](order)
    assert.equal(p.arrivalOffer.order.id,7)
    const sheet=c.prompt(p.arrivalOffer, accepted=>p.finishArrivalOffer(accepted))
    await Promise.all([sheet.subscribe(),sheet.subscribe()])
    assert.equal(c.calls.filter(([name])=>name==='save').length,1)
    assert.equal(p.subscribedAfterPayment.includes(7),true)
    assert.equal(p.arrivalOffer,null)
  }
  const c=client(), p=await checkout(c), sheet=c.prompt(p.arrivalOffer,()=>p.finishCheckout())
  c.switchAccount();await sheet.subscribe()
  assert(!c.calls.some(([name])=>name==='wechat'||name==='save'))
  console.log('PASS checkout, zero-payment, retry, query, consent, skip, cancellation, account isolation, disabled and offline notification service')
}
run().catch(error=>{console.error(error);process.exitCode=1})
