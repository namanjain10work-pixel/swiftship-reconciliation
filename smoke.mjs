// Run against a local server with Node 20+. UI logic only, no browser rendering.
import {readFileSync} from 'node:fs'
import assert from 'node:assert/strict'
const elements={}
const document={
 getElementById(id){return elements[id]??={close(){this.open=false},showModal(){this.open=true}}},
 querySelectorAll(){return []}
}
let cookie=''
async function fetch(url,options){
 options.headers.cookie=cookie
 const response=await globalThis.fetch('http://127.0.0.1:8000'+url,options)
 cookie=response.headers.get('set-cookie')?.split(';')[0]||cookie
 return response
}
const script=readFileSync('src/main/resources/static/index.html','utf8').split('<script>')[1].split('</script>')[0]
const AsyncFunction=Object.getPrototypeOf(async function(){}).constructor
await new AsyncFunction('document','fetch','assert',script.trim().slice(0,-5)+`
await run()
assert.equal(data.total,2308940)
assert.ok(el('view').innerHTML.includes('$23,089.40'))
for(let i=0;i<data.rows.length;i++){
 detail(i)
 assert.ok(el('content').innerHTML.includes('ERP order'))
 el('modal').close()
}
for(const op of ['Approve dispute','Escalate','Mark resolved']){
 await run({op,key:data.rows[0].key})
 assert.equal(data.rows[0].status,op)
}
tab('Audit log')
audit(0)
assert.ok(el('content').innerHTML.includes('SS-7111'))
await run({op:'simulate'})
assert.equal(data.quarantine.length,6)
edit(1)
const row=JSON.parse(el('raw').value)
row.due=row.promised_at
delete row.promised_at
await run({op:'repair',qid:data.quarantine[1].qid,row})
assert.equal(data.total,2392940)
filters={carrier:'Atlas',tier:'Enterprise',kind:'SLA breach'}
tab('Overview')
await run()
assert.ok(data.rows.some(r=>r.order==='DEMO-1'))
assert.ok(data.rows.every(r=>r.carrier==='Atlas'&&r.tier==='Enterprise'&&r.type==='SLA breach'))
filters={}
await run({op:'reset'})
assert.equal(data.audit.length,0)
assert.equal(data.total,2308940)
clearTimeout(timer)
`)(document,fetch,assert)
console.log('PASS: API, all detail views, filters, audit, simulation, repair, reset')
