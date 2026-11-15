#!/usr/bin/env node
import { readFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { generateJob, generateFromFile } from './orchestrator.js';
import { redactError } from './utils.js';

try { process.loadEnvFile('.env'); } catch {}
const args = process.argv.slice(2);
const flag = x => args.includes(x);
const opt = (x,def) => { const i=args.indexOf(x); return i===-1?def:args[i+1]; };
if (flag('--help') || (!flag('--plan') && !flag('--file'))) {
  console.log(`Usage:
  npm run cli -- --plan examples/banking-age.plan.json --mock --format csv,json
  npm run cli -- --plan examples/nexus-failed-accounts.plan.json --dry-run --spec-map nexus-spec-map.json
  npm run cli -- --plan examples/nexus-failed-accounts.plan.json --spec-map nexus-spec-map.json --request-key-prefix failed-run-001 --format csv,xlsx
  npm run cli -- --file examples/banking-age.feature --spec-map nexus-spec-map.json --request-key-prefix age-run-001 --format csv,xlsx
  npm run cli -- --file testcases.docx --dry-run
Options: --provider nexus|genrocket (default nexus) --spec-map PATH --request-key-prefix KEY
  --mock --dry-run --upload-s3 --file PATH --plan PATH --format csv,json,xml,sql,xlsx,fixedwidth,api --profile PROFILE.json --out DIR --industry Banking`);
  process.exit(0);
}
const formats=(opt('--format','json')).split(',').map(s=>s.trim());
const options={mock:flag('--mock'),dryRun:flag('--dry-run'),uploadS3:flag('--upload-s3'),formats, outputRoot:opt('--out',null),industry:opt('--industry',undefined),provider:opt('--provider','nexus'),requestKeyPrefix:opt('--request-key-prefix','')};
try {
  if (flag('--profile')) options.profile=JSON.parse(await readFile(resolve(opt('--profile')),'utf8'));
  if (flag('--spec-map')) options.specMap=JSON.parse(await readFile(resolve(opt('--spec-map')),'utf8'));
  let result;
  if (flag('--plan')) {
    const plans=JSON.parse(await readFile(resolve(opt('--plan')),'utf8'));
    result=await generateJob({...options,plans});
  } else result=await generateFromFile(resolve(opt('--file')),{...options});
  console.log(JSON.stringify({jobId:result.jobId,status:result.status,engine:result.engine??'none',totalRecords:result.totalRecords??0,outputPath:result.outputPath??null,files:result.files??[],bindings:result.bindings??[],plans:result.status==='PLANNED'?result.plans:undefined},null,2));
} catch(err) {
  console.error(JSON.stringify(redactError(err),null,2));
  process.exitCode=1;
}
