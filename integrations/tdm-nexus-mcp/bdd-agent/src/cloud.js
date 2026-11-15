import { readFile } from 'node:fs/promises';
import { join } from 'node:path';
import { WorkflowError } from './utils.js';

/** Optional AWS integration. In production use IAM roles, Secrets Manager, SSE-S3/SSE-KMS and bucket policies. */
export async function loadGenRocketSecrets() {
  if (!process.env.DATACONNECT_SECRET_ID) return;
  const {SecretsManagerClient,GetSecretValueCommand}=await import('@aws-sdk/client-secrets-manager');
  const aws=new SecretsManagerClient({region:process.env.AWS_REGION||'us-east-1'});
  let secret;
  try {
    const reply=await aws.send(new GetSecretValueCommand({SecretId:process.env.DATACONNECT_SECRET_ID}));
    secret=JSON.parse(reply.SecretString||'{}');
  } catch {
    throw new WorkflowError('GENROCKET_AUTH_FAILED','Unable to load GenRocket credentials from Secrets Manager');
  }
  for (const name of ['DATACONNECT_ORG_EXTERNAL_ID','DATACONNECT_CLIENT_EXTERNAL_ID','DATACONNECT_USER_EXTERNAL_ID','DATACONNECT_ORG_API_KEY']) {
    if (!process.env[name] && typeof secret[name]==='string') process.env[name]=secret[name];
  }
}

export async function uploadToS3(outputPath,files,jobId) {
  if (!process.env.S3_BUCKET) return null;
  const {S3Client,PutObjectCommand}=await import('@aws-sdk/client-s3');
  const aws=new S3Client({region:process.env.AWS_REGION||'us-east-1'});
  const prefix=(process.env.S3_PREFIX||'test-data').replace(/^\/+|\/+$/g,'');
  const keys=[];
  for (const file of files) {
    const key=`${prefix}/${jobId}/${file}`;
    const body=await readFile(join(outputPath,file));
    const contentType=file.endsWith('.json')?'application/json':file.endsWith('.csv')?'text/csv':file.endsWith('.xml')?'application/xml':file.endsWith('.xlsx')?'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet':'application/octet-stream';
    try {await aws.send(new PutObjectCommand({Bucket:process.env.S3_BUCKET,Key:key,Body:body,ContentType:contentType,ServerSideEncryption:'AES256'}));}
    catch {throw new WorkflowError('DELIVERY_FAILED',`Failed uploading ${file} to S3; local files are retained`);}
    keys.push(key);
  }
  return {bucket:process.env.S3_BUCKET,keys};
}
