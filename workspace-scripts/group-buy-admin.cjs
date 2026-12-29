// Exercise the real drawer's Vue state and methods without external services.
const fs = require('node:fs')
const assert = require('node:assert/strict')
const path = require('node:path')
const {createRequire} = require('node:module')
const local = createRequire(path.join(__dirname,'../RuoYi-Vue3/package.json'))
const {ref,computed} = local('vue')
const sfc = fs.readFileSync(path.join(__dirname,'../RuoYi-Vue3/src/views/qicai/GroupBuyManager.vue'),'utf8')
const script = sfc.split('<script setup>')[1].split('</script>')[0].replace(/^import .+$/gm,'')
const drawer = new Function('ref','computed','api','ElMessage','onMounted','onBeforeUnmount',
  script+'\nreturn {config,enabled,refresh,rows,active,rounds,progress,milestones,milestone,shareText,onCreated,toggle,switchAll,displayTime}')
const formSource = fs.readFileSync(path.join(__dirname,'../RuoYi-Vue3/src/views/qicai/GroupBuyForm.vue'),'utf8')
  .split('<script setup>')[1].split('</script>')[0].replace(/^import .+$/gm,'')
const buildForm = new Function('ref','computed','api','ElMessage','onMounted','defineEmits','groupWarehouses',
  formSource+'\nreturn {siteMode,siteOptions,matchSite,productMode,siteIds,productIds,warehouseIds,items,eligible,cutoff,discount,target,applyBatch,create,load}')
const product = {id:7,unit:'盒',memberPrice:50,stock:30}
let enabled = false, version = 0, activity, posted
const api = {
  async groupSwitch(){return {data:{enabled,version,purchaseEnabled:true,paymentsReady:true}}},
  async saveGroupSwitch(body){assert.equal(body.version,version);version++; enabled=body.enabled;return api.groupSwitch()},
  async groupOptions(){return {data:{
    products:[product,{id:8,unit:'件',memberPrice:59.90,stock:20},{id:9,unit:'箱',memberPrice:0.01,stock:3}],
    warehouses:[{id:10,district:'成华区',name:'西仓'},{id:11,name:'春熙路仓',address:'成都市锦江区东路'},{id:12,district:'锦江区',name:'东门仓'}],occupied:[{productId:8,warehouseId:10}]
  }} },
  async listGroupBuys(){return {data:activity?[activity]:[]}},
  async groupRounds(id){assert.equal(id,12);return {data:[{warehouseId:1,canShare:1,serverTime:1,name:'北仓',paidQty:12,state:'WON'},{warehouseId:2,canShare:1,serverTime:1,name:'南仓',paidQty:4,state:'OPEN'}]}},
  async createGroupBuy(body){posted=body;activity={...body.items[0],campaignId:12,enabled:true,serverTime:1,cutoffAt:2,unit:'盒'};return {data:activity}},
  async toggleGroupBuy(id,on){assert.equal(id,12);activity.enabled=on}
}
async function run(){
  const warnings=[]
  const ui = drawer(ref,computed,api,{success(){},warning:m=>warnings.push(m)},()=>{},()=>{})
  await ui.refresh()
  assert.equal(ui.enabled.value,false)
  await ui.switchAll(true); await ui.refresh()
  assert.equal(ui.enabled.value,true)
  const emitted=[]
  const {groupWarehouses}=await import('../RuoYi-Vue3/src/views/qicai/warehouseDistrict.js')
  const f=buildForm(ref,computed,api,{success(){},warning:m=>warnings.push(m)},()=>{},()=>((...args)=>emitted.push(args)),groupWarehouses)
  await f.load()
  assert.equal(f.siteOptions.value.length,2)
  const east=f.siteOptions.value.find(g=>g.label==='锦江区')
  assert.deepEqual(east.children.map(s=>s.value),[11,12])
  const node={pathLabels:[east.label,east.children[0].label],data:east.children[0]}
  for(const term of ['锦江','春熙','东路'])assert.equal(f.matchSite(node,term),true)
  assert.equal(f.matchSite(node,'成华'),false)
  assert.deepEqual(f.warehouseIds.value,[10,11,12])
  assert.equal(f.items.value.length,0)
  assert.equal(f.eligible.value.length,2)
  f.siteMode.value='some'
  f.cutoff.value='18:00'
  await f.create()
  assert.equal(posted,undefined)
  f.siteIds.value=[11]
  f.productIds.value=[7]
  f.items.value[0].groupPrice=55
  await f.create()
  assert.equal(warnings.length,2)
  assert.equal(posted,undefined)
  f.items.value[0].groupPrice=39.9
  f.items.value[0].targetQty=10
  await f.create()
  assert.deepEqual(posted,{warehouseIds:[11],items:[{productId:7,targetQty:10,groupPrice:'39.90'}],cutoff:'18:00'})
  assert.deepEqual(emitted[0],['created',12])
  await ui.refresh()
  assert.equal(ui.progress(ui.rounds.value[0]),'已成团')
  assert.equal(ui.progress(ui.rounds.value[1]),'差 6 盒')
  const south=ui.rounds.value[1]
  assert.equal(ui.milestones.value.length,2)
  assert.equal(ui.milestone(south),'ten')
  assert.equal(ui.milestone({...south,paidQty:5}),'five')
  assert.equal(ui.milestone({...south,paidQty:9}),'one')
  assert.equal(ui.milestone({...south,canShare:0}),'')
  assert.match(ui.shareText(south),/已拼 4 盒，还差 6 盒成团/)
  assert.doesNotMatch(ui.shareText(south),/北仓/)
  assert.match(ui.shareText(ui.rounds.value[0]),/已成团/)
  assert.equal(ui.displayTime(Date.UTC(2026,11,17,10)),'2026-12-17 18:00')
  f.productIds.value=[7,8]
  f.siteIds.value=[11,12]
  f.discount.value=8.5;f.target.value=4
  f.applyBatch()
  assert.deepEqual(f.items.value.map(p=>p.groupPrice),[42.5,50.92])
  f.items.value[0].groupPrice=38
  await f.create()
  assert.deepEqual(posted,{warehouseIds:[11,12],items:[
    {productId:7,targetQty:4,groupPrice:'38.00'},{productId:8,targetQty:4,groupPrice:'50.92'}
  ],cutoff:'18:00'})
  f.siteMode.value='all'
  const prev=posted
  await f.create()
  assert.equal(posted,prev)
  f.productMode.value='all'
  f.applyBatch()
  await f.create()
  assert.deepEqual(posted.warehouseIds,[10,11,12])
  assert.deepEqual(posted.items.map(p=>p.productId),[7,9])
  assert.equal(posted.items[1].groupPrice,'0.01')
  console.log('PASS selected and all warehouses and products, per-SKU overrides, rounded discounts, overlap prevention')
  await ui.toggle(activity,false);await ui.refresh()
  assert.equal(ui.rows.value[0].enabled,false)
  await ui.switchAll(false);await ui.refresh()
  assert.equal(ui.enabled.value,false)
  assert.equal(ui.rounds.value.length,2)
  console.log('PASS admin switch, price, unit, creation, per-warehouse counts, pause and history')
}
run().catch(err=>{console.error(err);process.exitCode=1})
