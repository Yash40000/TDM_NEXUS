import assert from 'node:assert/strict';
import {mkdir,writeFile} from 'node:fs/promises';
const studio='http://127.0.0.1:19092',bank='http://127.0.0.1:19091';
async function api(base,path,body,expected=200){const r=await fetch(base+path,{method:body===undefined?'GET':'POST',headers:{'Content-Type':'application/json'},body:body===undefined?undefined:JSON.stringify(body),signal:AbortSignal.timeout(30000)});const value=await r.json();assert.equal(r.status,expected,JSON.stringify(value));return value;}
const sourceBefore=await api(bank,'/api/data?environment=SOURCE&count=100');
const evidence=[];
for(const [mode,count,status,scenario] of [['GENERATE',5,'ACTIVE','STANDARD'],['MASK',5,'ACTIVE','STANDARD'],['HYBRID',35,'ACTIVE','STANDARD'],['HYBRID',15,'FAILED','STANDARD'],['GENERATE',1,'ACTIVE','BOUNDARY'],['GENERATE',1,'ACTIVE','ZERO_BALANCE'],['GENERATE',1,'ACTIVE','BLOCKED_ACCOUNT']]){
  const run=await api(studio,'/api/plans',{mode,count,status,scenario,seed:2026,requirement:'Automated portable demo verification'});
  assert.equal(run.status,'PLANNED');assert.equal(run.plan.count,count);
  if(mode==='HYBRID')assert.equal(run.plan.generatedRoots,5);
  const done=await api(studio,`/api/runs/${run.id}/launch`,{reviewed:true});assert.equal(done.status,'COMPLETED',JSON.stringify(done));
  const repeat=await api(studio,`/api/runs/${run.id}/launch`,{reviewed:true});assert.equal(repeat.status,'COMPLETED');
  const bundle=await api(studio,`/api/runs/${run.id}/download`);assert.equal(bundle.customers.length,count);
  const report=await api(studio,`/api/runs/${run.id}/test`,{});assert.equal(report.passed,true,JSON.stringify(report));
  evidence.push({runId:run.id,mode,count,status,scenario,checks:report.checks.length,report});console.log(`PASS ${mode} ${scenario}: ${count} customers, ${report.checks.length} HTTP assertions`);
}
await api(studio,'/api/plans',{mode:'MASK',count:31,status:'ACTIVE',scenario:'STANDARD',seed:1},409);
await api(studio,'/api/plans',{mode:'GENERATE',count:101,status:'ACTIVE',scenario:'STANDARD',seed:1},400);
const denied=await fetch(bank+'/api/test-support/reset',{method:'POST',headers:{Origin:'https://untrusted.example','Content-Type':'application/json'},body:'{}'});assert.equal(denied.status,403);
assert.deepEqual(await api(bank,'/api/data?environment=SOURCE&count=100'),sourceBefore);
await mkdir('evidence',{recursive:true});await writeFile('evidence/api-regression.json',JSON.stringify({testedAt:new Date().toISOString(),evidence,sourceUnchanged:true,invalidRequestsRejected:true},null,2));
console.log('PASS source unchanged, shortfall validation, request bounds and cross-site write protection. Evidence saved.');
