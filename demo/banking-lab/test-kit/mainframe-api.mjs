import assert from 'node:assert/strict';import {randomUUID,createHash} from 'node:crypto';import {mkdir,writeFile} from 'node:fs/promises';
const studio='http://127.0.0.1:19092',bank='http://127.0.0.1:19091';
async function api(base,path,body,status=200){const r=await fetch(base+path,{method:body===undefined?'GET':'POST',headers:{'Content-Type':'application/json'},body:body===undefined?undefined:JSON.stringify(body),signal:AbortSignal.timeout(60000)});const value=await r.json();assert.equal(r.status,status,JSON.stringify(value));return value;}
const evidence=[];const source=await api(bank,'/api/data?environment=SOURCE&count=100');
for(const [mode,count,scenario] of [['GENERATE',2,'STANDARD'],['MASK',2,'MIXED_REJECTS'],['HYBRID',35,'STANDARD'],['GENERATE',2,'TRUNCATED_FILE']]){
 const run=await api(studio,'/api/plans',{mode,count,status:'ACTIVE',scenario:'STANDARD',seed:122,requirement:'File-based legacy banking integration'});assert.equal((await api(studio,`/api/runs/${run.id}/launch`,{reviewed:true})).status,'COMPLETED');
 const request={requestId:randomUUID(),scenario};const prepared=await api(studio,`/api/runs/${run.id}/mainframe`,request);const batch=prepared.batch;
 assert.equal(batch.status,'PREPARED');assert.equal((await api(studio,`/api/runs/${run.id}/mainframe`,request)).batch.batchId,batch.batchId);
 const bundle=await api(studio,`/api/runs/${run.id}/download`);for(const row of batch.masterPreview){const c=bundle.customers.find(x=>x.id===row['CUSTOMER-ID']);assert.equal(row['FULL-NAME'],c.fullName);assert.equal(row.EMAIL,c.email);assert.equal(row.ADDRESS,c.address);}
 const raw=Buffer.from(await(await fetch(bank+`/api/mainframe/batches/${batch.batchId}/files/transactions.dat`)).arrayBuffer());assert.equal(createHash('sha256').update(raw).digest('hex'),batch.inputSha256);
 await api(bank,`/api/mainframe/batches/${batch.batchId}/process`,{confirmed:false},400);
 const before=await api(bank,'/api/data?environment=QA&count=500');const done=await api(bank,`/api/mainframe/batches/${batch.batchId}/process`,{confirmed:true});
 if(scenario==='TRUNCATED_FILE'){assert.equal(done.status,'REJECTED_FILE');assert.deepEqual(await api(bank,'/api/data?environment=QA&count=500'),before);assert.ok(!done.files.includes('ack.dat'));}
 else{assert.equal(done.status,scenario==='MIXED_REJECTS'?'COMPLETED_WITH_REJECTS':'COMPLETED');assert.equal(done.report.applied,count);assert.equal(done.report.rejected,scenario==='MIXED_REJECTS'?count:0);assert.equal(done.report.reconciled,true);const ack=await fetch(bank+`/api/mainframe/batches/${batch.batchId}/files/ack.dat`);assert.equal((await ack.arrayBuffer()).byteLength,batch.recordCount*110);}
 const after=await api(bank,'/api/data?environment=QA&count=500');await api(bank,`/api/mainframe/batches/${batch.batchId}/process`,{confirmed:true});assert.deepEqual(await api(bank,'/api/data?environment=QA&count=500'),after);
 evidence.push(done);console.log(`PASS ${mode} → EBCDIC batch ${scenario}: ${done.status}`);
}
assert.deepEqual(await api(bank,'/api/data?environment=SOURCE&count=100'),source);await mkdir('evidence',{recursive:true});await writeFile('evidence/mainframe-api.json',JSON.stringify(evidence,null,2));console.log('PASS file identity consistency, SHA-256, acknowledgement sizes, explicit processing, source preservation and replay');
