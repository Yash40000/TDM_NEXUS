/* Read-only pre-publication checks. Output locations/pattern categories, never values.
   Not a substitute for independent secret scanning or security review. */
const cp=require('child_process'),fs=require('fs'),path=require('path');
const root=path.resolve(__dirname,'../..');
const git=process.env.SCENARA_GIT_BIN || (process.platform==='win32'?'C:/Program Files/Git/cmd/git.exe':'git');
const names=[...new Set(cp.execFileSync(git,['-c','core.quotepath=false','ls-files','-z','--cached','--others','--exclude-standard'],{cwd:root}).toString().split('\0').filter(Boolean))];
const patterns=[
 ['private-key',/-----BEGIN (?:RSA |EC |OPENSSH |DSA )?PRIVATE KEY-----/g],
 ['github-token',/\b(?:gh[pousr]_[A-Za-z0-9]{30,}|github_pat_[A-Za-z0-9_]{40,})\b/g],
 ['groq-token',/\bgsk_[A-Za-z0-9]{35,}\b/g],
 ['openai-token',/\bsk-(?:proj-)?[A-Za-z0-9_-]{40,}\b/g],
 ['aws-access-key',/\bAKIA[A-Z0-9]{16}\b/g]
];
let bytes=0;const findings=[],large=[],unexpected=[];
for(const name of names){
 const full=path.join(root,name);if(!fs.existsSync(full)||!fs.statSync(full).isFile())continue;
 const size=fs.statSync(full).size;bytes+=size;if(size>40*1024*1024)large.push({file:name,bytes:size});
 if(/(?:^|\/)(?:node_modules|\.next|_backups)(?:\/|$)|(?:^|\/)local\.env\.ps1$|\.(?:pfx|p12|dump|mv\.db|trace\.db)$/.test(name))unexpected.push(name);
 if(size>15*1024*1024||/\.(?:png|jpg|jpeg|gif|ico|woff2?|pptx|pdf|zip|gz)$/i.test(name))continue;
 const body=fs.readFileSync(full,'utf8');
 for(const [category,re] of patterns){re.lastIndex=0;for(const match of body.matchAll(re)){findings.push({file:name,line:body.slice(0,match.index).split('\n').length,category});}}
}
console.log(JSON.stringify({files:names.length,megabytes:+(bytes/1024/1024).toFixed(2),large,unexpected,findings},null,2));
process.exitCode=findings.length||large.length||unexpected.length?1:0;
