import {performance} from 'node:perf_hooks';import assert from 'node:assert/strict';import {mkdir,writeFile} from 'node:fs/promises';
// Intentionally fixed to the fictional local bank. Not a general load generator.
const timings=[];let completed=0;const started=performance.now();
await Promise.all(Array.from({length:4},async()=>{for(let i=0;i<25;i++){const t=performance.now();const r=await fetch('http://127.0.0.1:19091/api/summary',{signal:AbortSignal.timeout(5000)});assert.equal(r.status,200);const data=await r.json();assert.ok(data.QA);timings.push(performance.now()-t);completed++;}}));
timings.sort((a,b)=>a-b);const report={requests:completed,concurrency:4,durationMs:performance.now()-started,p50Ms:timings[49],p95Ms:timings[94],maxMs:timings[99],scope:'Local H2 smoke benchmark: 100 read-only summary calls. No production SLA claim.'};
await mkdir('evidence',{recursive:true});await writeFile('evidence/performance.json',JSON.stringify(report,null,2));console.log(report);
