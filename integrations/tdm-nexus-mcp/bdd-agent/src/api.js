import { readFile } from 'node:fs/promises';
import { resolve, join, basename } from 'node:path';
import { timingSafeEqual } from 'node:crypto';
import { generateJob } from './orchestrator.js';
import { readDocument } from './documents.js';
import { redactError, WorkflowError } from './utils.js';

try { process.loadEnvFile('.env'); } catch {}
const { default: express } = await import('express');
const { default: multer } = await import('multer');
const app=express();
app.disable('x-powered-by');
app.use(express.json({limit:'1mb'}));
const upload=multer({storage:multer.memoryStorage(),limits:{fileSize:10_000_000}});

const HOST=process.env.HOST || '127.0.0.1';
if (HOST !== '127.0.0.1' && HOST !== 'localhost' && !process.env.SERVICE_API_KEY) {
  throw new Error('SERVICE_API_KEY is mandatory when exposing HTTP beyond localhost');
}
function auth(req,res,next) {
  if (!process.env.SERVICE_API_KEY) return next(); // local development only
  const got=Buffer.from(req.get('x-api-key') || '');
  const expected=Buffer.from(process.env.SERVICE_API_KEY);
  if (got.length !== expected.length || !timingSafeEqual(got,expected)) return res.status(401).json({error:'Unauthorized'});
  next();
}
app.get('/health',(_req,res)=>res.json({status:'ok',service:'tdm-nexus-bdd-orchestrator'}));
app.use('/api',auth);
const optionsFrom = body => ({
  mock: body.mock === true,
  dryRun: body.dryRun === true,
  industry: body.industry,
  domain: body.domain,
  formats: typeof body.format==='string' ? body.format.split(',').map(s=>s.trim()) : Array.isArray(body.formats) ? body.formats : ['json'],
  profile: body.profile || {},
  provider: body.provider || 'nexus',
  specMap: body.specMap || {},
  requestKeyPrefix: body.requestKeyPrefix || '',
  uploadS3: body.uploadS3 === true
});
function status(err) {return ['VALIDATION_ERROR','DOCUMENT_ERROR','FORMAT_ERROR','NEEDS_REVIEW','GENERATOR_UNAVAILABLE','LIMIT_EXCEEDED','DEPENDENCY_ERROR'].includes(err.code)?422:502;}
function handler(fn) {return async(req,res)=>{try{res.json(await fn(req));}catch(err){console.error('Generation error:',err.code||err.name);res.status(status(err)).json({status:err.code==='NEEDS_REVIEW'?'NEEDS_REVIEW':'FAILED',error:redactError(err)});}};}

app.post('/api/generate',handler(async req=> {
  const body=req.body || {};
  return generateJob({...optionsFrom(body),plans:body.plans??body.plan,documentText:body.documentText,filename:body.filename||'input.feature'});
}));
app.post('/api/analyze',handler(async req=> {
  const body=req.body || {};
  return generateJob({...optionsFrom(body),plans:body.plans??body.plan,documentText:body.documentText,filename:body.filename||'input.feature',dryRun:true});
}));
app.post('/api/upload',upload.single('file'),handler(async req=> {
  if (!req.file) throw new WorkflowError('DOCUMENT_ERROR','Upload multipart field name must be file');
  const documentText=await readDocument(req.file.originalname,req.file.buffer);
  let body={...req.body};
  if (body.profile) body.profile=JSON.parse(body.profile);
  return generateJob({...optionsFrom(body),documentText,filename:req.file.originalname});
}));
app.get('/api/jobs/:id/manifest',handler(async req=> {
  const id=req.params.id;
  if (!/^\d{14}_[0-9a-f]{8}$/.test(id)) throw new WorkflowError('DOCUMENT_ERROR','Invalid job ID');
  return JSON.parse(await readFile(join(resolve(process.env.OUTPUT_DIR||'./outputs'),id,'manifest.json'),'utf8'));
}));
app.get('/api/jobs/:id/files/:name',async(req,res)=> {
  const {id,name}=req.params;
  if (!/^\d{14}_[0-9a-f]{8}$/.test(id) || basename(name)!==name || !/^[a-zA-Z0-9_.-]+$/.test(name)) return res.sendStatus(400);
  try {
    const folder=join(resolve(process.env.OUTPUT_DIR||'./outputs'),id);
    const manifest=JSON.parse(await readFile(join(folder,'manifest.json'),'utf8'));
    if (!manifest.files.includes(name)) return res.sendStatus(404);
    res.download(join(folder,name));
  } catch { res.sendStatus(404); }
});
app.use((err,_req,res,_next)=>res.status(400).json({status:'FAILED',error:{code:'DOCUMENT_ERROR',message:err.code==='LIMIT_FILE_SIZE'?'Maximum uploaded file size is 10 MB':'Invalid request'}}));
app.listen(Number(process.env.PORT)||8095,HOST,()=>console.log(`TDM Nexus BDD orchestrator listening on http://${HOST}:${process.env.PORT||8095}`));
