import assert from 'node:assert/strict';import {randomUUID} from 'node:crypto';import {mkdir,writeFile} from 'node:fs/promises';
const studio='http://127.0.0.1:19092',bank='http://127.0.0.1:19091';
async function api(base,path,body,status=200){const r=await fetch(base+path,{method:body===undefined?'GET':'POST',headers:{'Content-Type':'application/json'},body:body===undefined?undefined:JSON.stringify(body)});const value=await r.json();assert.equal(r.status,status,JSON.stringify(value));return value;}
const evidence=[];
const before=await api(bank,'/api/summary');const draft=await api(studio,'/api/fixtures',{requestId:randomUUID(),operation:'transfer',scenario:'STANDARD',delivery:'PAYLOAD_ONLY'});assert.equal(draft.qaReady,false);assert.deepEqual(await api(bank,'/api/summary'),before);await api(studio,`/api/fixtures/${draft.requestId}/execute`,{},409);
for(const scenario of ['STANDARD','BOUNDARY','ZERO_BALANCE','BLOCKED_ACCOUNT'])for(const operation of ['transfer','withdraw']){
 const request={requestId:randomUUID(),operation,scenario,delivery:'HYDRATE_QA'};
 // Fresh fixture is created immediately before this API test. No saved customer ID or payload file.
 const f=await api(studio,'/api/fixtures',request);assert.equal(f.qaReady,true);assert.equal(f.data.customers.length,1);
 const again=await api(studio,'/api/fixtures',request);assert.equal(again.runId,f.runId);assert.deepEqual(again.payload,f.payload);
 await api(studio,'/api/fixtures',{...request,scenario:scenario==='STANDARD'?'BOUNDARY':'STANDARD'},409);
 // Feed the generated body directly to the real banking API under test.
 const response=await api(bank,f.path,f.payload,f.expectedStatus);
 const report=await api(studio,`/api/fixtures/${f.requestId}/execute`,{});assert.equal(report.execution.passed,true,JSON.stringify(report));
 if(f.expectedStatus===200)assert.equal(report.execution.response.replayed,true);
 evidence.push({scenario,operation,fixture:f,response,checks:report.execution});console.log(`PASS just-in-time ${operation}: ${scenario}`);
}
const request={requestId:randomUUID(),operation:'transfer',scenario:'STANDARD',seed:42,delivery:'HYDRATE_QA'};
const simultaneous=await Promise.all([api(studio,'/api/fixtures',request),api(studio,'/api/fixtures',request)]);assert.equal(simultaneous[0].runId,simultaneous[1].runId);
assert.equal(new Set(evidence.map(x=>x.fixture.payload.accountId)).size,8);await api(studio,'/api/fixtures',{requestId:'bad'},400);
await mkdir('evidence',{recursive:true});await writeFile('evidence/on-demand-api.json',JSON.stringify(evidence,null,2));console.log('PASS payload-only isolation, conflicting retry, concurrent retry, fresh IDs and validation');
