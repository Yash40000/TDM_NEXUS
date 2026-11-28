'use client';
import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Alert, Badge, Button, Checkbox, Group, Modal, MultiSelect, NumberInput, Paper, ScrollArea, Select, SimpleGrid, Stack, Table, Text, TextInput } from '@mantine/core';
import { apiFetch, apiPost } from '@/lib/api';
import type { DataSource } from '@/lib/types';

type Job = { id: string; name: string; status: string; checkpoint: number; rows_loaded: number; last_error?: string; last_run_at?: string; target_id: number };
type Run = { id: number; status: string; checkpoint: number; upserts: number; deletes: number; detail?: string; created_at: string };
type Preview = { unmaskedColumns: Record<string,string[]>; message: string; plan: { tables: Array<{ source: string; target: string; rules: Array<{ column: string; function: string }> }> } };
const BASE='/api/cdc/masked-syncs';
function useSchemas(id: number | null) { return useQuery({ queryKey:['masked-sync','schemas',id],enabled:!!id,queryFn:()=>apiFetch<Array<{schema:string}>>(`/api/datasources/${id}/schemas`) }); }
function useTables(id: number | null,schema: string | null) { return useQuery({ queryKey:['masked-sync','tables',id,schema],enabled:!!id&&!!schema,queryFn:()=>apiFetch<Array<{table:string}>>(`/api/datasources/${id}/tables?schema=${encodeURIComponent(schema || '')}`) }); }
export function MaskedSyncPanel({sourceId,sources,canManage,active}:{sourceId:number;sources:DataSource[];canManage:boolean;active:boolean}) {
  const qc=useQueryClient();const [opened,setOpened]=useState(false);const [name,setName]=useState('Continuous masked copy');
  const [sourceSchema,setSourceSchema]=useState<string|null>(null);const [target,setTarget]=useState<string|null>(null);const [targetSchema,setTargetSchema]=useState<string|null>(null);
  const [selected,setSelected]=useState<string[]>([]);const [mapped,setMapped]=useState<Record<string,string>>({});const [policy,setPolicy]=useState<string|null>(null);
  const [interval,setInterval]=useState(30);const [batch,setBatch]=useState(500);const [limit,setLimit]=useState(100000);
  const [preview,setPreview]=useState<Preview|null>(null);const [previewSignature,setPreviewSignature]=useState('');const [ack,setAck]=useState(false);
  const [busy,setBusy]=useState(false);const [error,setError]=useState('');const [history,setHistory]=useState<Job|null>(null);
  const srcSchemas=useSchemas(opened?sourceId:null),dstSchemas=useSchemas(opened&&target?Number(target):null);
  const srcTables=useTables(opened?sourceId:null,sourceSchema),dstTables=useTables(opened&&target?Number(target):null,targetSchema);
  const policies=useQuery({queryKey:['masked-sync','policies',sourceId,sourceSchema],enabled:opened&&!!sourceSchema,queryFn:()=>apiFetch<Array<{id:number;name:string}>>(`/api/policies?dataSourceId=${sourceId}&schema=${encodeURIComponent(sourceSchema || '')}`)});
  const jobs=useQuery({queryKey:['masked-sync','jobs',sourceId],queryFn:()=>apiFetch<Job[]>(`${BASE}?sourceId=${sourceId}`),refetchInterval:5000});
  const runs=useQuery({queryKey:['masked-sync','runs',history?.id],enabled:!!history,queryFn:()=>apiFetch<Run[]>(`${BASE}/${history?.id}/runs`),refetchInterval:history?5000:false});
  const details=useQuery({queryKey:['masked-sync','detail',history?.id],enabled:!!history,queryFn:()=>apiFetch<{plan:Preview['plan']}>(`${BASE}/${history?.id}`)});
  const request={name,sourceId,targetId:Number(target),policyId:Number(policy),sourceSchema,targetSchema,tables:selected.map(source=>({source,target:mapped[source] || source})),intervalSeconds:interval,batchSize:batch,initialRowLimit:limit};
  const signature=JSON.stringify(request);const validPreview=preview&&previewSignature===signature;
  const reload=()=>qc.invalidateQueries({queryKey:['masked-sync']});
  async function operation(work:()=>Promise<unknown>) {setBusy(true);setError('');try{await work();await reload();}catch(e){setError(e instanceof Error?e.message:'Operation failed');}finally{setBusy(false);}}
  const source=sources.find(s=>s.id===sourceId);const family=(kind?:string)=>(kind || '').toLowerCase().includes('oracle')?'oracle':(kind || '').toLowerCase().includes('postgres')?'postgres':null;const supported=!!family(source?.kind);
  return <Paper withBorder p="md" radius="md">
    <Group justify="space-between" wrap="wrap"><div><Text fw={750}>Continuous masked sync</Text><Text size="sm" c="dimmed">Initial masked load, then automatic refresh of changed records. PostgreSQL source → PostgreSQL target.</Text></div>
      {canManage&&<Button disabled={!active||!supported||busy} onClick={()=>{setOpened(true);setError('');}}>New masked sync</Button>}</Group>
    {!active&&<Text size="xs" c="dimmed" mt="xs">Enable CDC capture below before creating a sync.</Text>}
    {error&&!opened&&<Alert color="red" mt="sm" withCloseButton onClose={()=>setError('')}>{error}</Alert>}
    {jobs.isError&&<Alert color="red" mt="sm">Could not load saved syncs. {jobs.error.message}</Alert>}
    {!!jobs.data?.length&&<ScrollArea mt="sm"><Table><Table.Thead><Table.Tr><Table.Th>Sync / target</Table.Th><Table.Th>Status</Table.Th><Table.Th>Progress</Table.Th><Table.Th>Controls</Table.Th></Table.Tr></Table.Thead><Table.Tbody>
      {jobs.data.map(job=><Table.Tr key={job.id}><Table.Td><Text fw={600}>{job.name}</Text><Text size="xs">{sources.find(s=>s.id===job.target_id)?.name || job.target_id}</Text></Table.Td><Table.Td><Badge color={job.status==='ERROR'?'red':job.status==='ACTIVE'?'teal':'gray'}>{job.status}</Badge>{job.last_error&&<Text size="xs" c="red" maw={360}>{job.last_error}</Text>}</Table.Td><Table.Td><Text size="sm">Checkpoint {job.checkpoint} · {job.rows_loaded} row writes</Text><Text size="xs" c="dimmed">{job.last_run_at?new Date(job.last_run_at).toLocaleString():'Initial load not started'}</Text></Table.Td><Table.Td><Group gap="xs" wrap="wrap"><Button size="xs" variant="default" onClick={()=>setHistory(job)}>Runs & mapping</Button>{canManage&&<Button size="xs" disabled={busy} variant="light" onClick={()=>void operation(()=>apiPost(`${BASE}/${job.id}/${job.status==='ACTIVE'?'pause':job.status==='ERROR'?'retry':'start'}`,{}))}>{job.status==='ACTIVE'?'Pause':job.status==='ERROR'?'Retry':'Start'}</Button>}</Group></Table.Td></Table.Tr>)}
    </Table.Tbody></Table></ScrollArea>}
    <Modal opened={opened} onClose={()=>{if(!busy)setOpened(false);}} title="Create continuous masked sync" size="xl">
      <Stack gap="sm">
        <Text size="sm">Start creates a full masked baseline in empty, existing target tables, then keeps them updated. Primary/foreign keys stay unchanged. Changes are reconciled to the latest source state; this is not historical transaction replay.</Text>
        {family(source?.kind)==='oracle'&&<Alert color="blue">Oracle requires ARCHIVELOG, primary-key supplemental logging and LogMiner privileges. Use a dedicated target schema-owner connection. Retain redo from capture creation; CDB/PDB and RAC sources, LOB/XML columns and cross-engine sync are not supported.</Alert>}
        {error&&<Alert color="red" withCloseButton onClose={()=>setError('')}>{error}</Alert>}
        <TextInput label="Sync name" value={name} onChange={e=>setName(e.currentTarget.value)} />
        <SimpleGrid cols={{base:1,sm:2}}><Select label="Source schema" searchable data={(srcSchemas.data || []).map(x=>x.schema)} value={sourceSchema} onChange={v=>{setSourceSchema(v);setSelected([]);setPolicy(null);}} error={srcSchemas.isError?srcSchemas.error.message:undefined}/>
          <Select label="Target database" searchable data={sources.filter(s=>family(s.kind)===family(source?.kind)&&s.role!=='SOURCE').map(s=>({value:String(s.id),label:s.name}))} value={target} onChange={v=>{setTarget(v);setTargetSchema(null);}} />
          <Select label="Target schema" searchable data={(dstSchemas.data || []).map(x=>x.schema).filter(x=>x!=='scenara_cdc')} value={targetSchema} onChange={setTargetSchema} disabled={!target} error={dstSchemas.isError?dstSchemas.error.message:undefined}/>
          <Select label="Masking policy" searchable data={(policies.data || []).map(p=>({value:String(p.id),label:p.name}))} value={policy} onChange={setPolicy} description="Rules are frozen when this sync is saved." error={policies.isError?policies.error.message:undefined}/></SimpleGrid>
        <MultiSelect label="Source tables" description="Include all referenced parent tables. Matching column names and primary keys are required." searchable data={(srcTables.data || []).map(t=>t.table)} value={selected} onChange={setSelected} error={srcTables.isError?srcTables.error.message:undefined}/>
        {selected.map(table=><Select key={table} label={`${table} → target table`} searchable data={(dstTables.data || []).map(t=>t.table)} value={mapped[table] || ((dstTables.data || []).some(t=>t.table===table)?table:null)} onChange={v=>setMapped({...mapped,[table]:v || ''})} placeholder="Choose existing target table" />)}
        <SimpleGrid cols={{base:1,sm:3}}><NumberInput label="Refresh interval (seconds)" min={10} max={3600} value={interval} onChange={v=>setInterval(Number(v))}/><NumberInput label="Events per batch" min={1} max={5000} value={batch} onChange={v=>setBatch(Number(v))}/><NumberInput label="Initial load row limit" min={1} max={1000000} value={limit} onChange={v=>setLimit(Number(v))}/></SimpleGrid>
        <Button variant="light" disabled={busy||!selected.length||!sourceSchema||!targetSchema||!policy} onClick={()=>void operation(async()=>{const result=await apiPost<Preview>(`${BASE}/preview`,request);setPreview(result);setPreviewSignature(signature);setAck(false);})}>Validate & preview mapping</Button>
        {validPreview&&<><Alert color="blue">{preview.message}</Alert><ScrollArea mah={240}><Table><Table.Thead><Table.Tr><Table.Th>Table</Table.Th><Table.Th>Masked columns</Table.Th><Table.Th>Copied unchanged</Table.Th></Table.Tr></Table.Thead><Table.Tbody>{preview.plan.tables.map(t=><Table.Tr key={t.source}><Table.Td>{t.source} → {t.target}</Table.Td><Table.Td>{t.rules.map(r=>`${r.column}: ${r.function}`).join(', ') || 'None'}</Table.Td><Table.Td>{preview.unmaskedColumns[t.source]?.join(', ')}</Table.Td></Table.Tr>)}</Table.Tbody></Table></ScrollArea>
          <Checkbox label="I reviewed the unchanged columns and authorize this saved mapping. Starting will load data and create checkpoint tables in the target." checked={ack} onChange={e=>setAck(e.currentTarget.checked)}/></>}
        <Group justify="flex-end"><Button variant="default" disabled={busy} onClick={()=>setOpened(false)}>Cancel</Button><Button disabled={busy||!validPreview||!ack} loading={busy} onClick={()=>void operation(async()=>{await apiPost(BASE,{...request,acknowledgeUnmaskedColumns:ack});setOpened(false);setPreview(null);})}>Save paused sync</Button></Group>
      </Stack>
    </Modal>
    <Modal opened={!!history} onClose={()=>setHistory(null)} title={`${history?.name || 'Sync'} · runs & mapping`} size="xl"><Stack gap="sm">
      <Text size="sm">Pause takes effect at a safe rollback point; a batch already committed remains saved. After a failure, fix the cause and Retry. The target checkpoint prevents replay of a committed batch.</Text>
      {details.data?.plan.tables.map(t=><Text size="sm" key={t.source}>{t.source} → {t.target} · {t.rules.map(r=>`${r.column}: ${r.function}`).join(', ')}</Text>)}
      {runs.isError&&<Alert color="red">{runs.error.message}</Alert>}
      <ScrollArea mah={380}><Table><Table.Thead><Table.Tr><Table.Th>Time / status</Table.Th><Table.Th>Writes / deletes</Table.Th><Table.Th>Evidence</Table.Th></Table.Tr></Table.Thead><Table.Tbody>{runs.data?.map(r=><Table.Tr key={r.id}><Table.Td>{new Date(r.created_at).toLocaleString()}<br/>{r.status}</Table.Td><Table.Td>{r.upserts} / {r.deletes}</Table.Td><Table.Td>Checkpoint {r.checkpoint}<br/>{r.detail}</Table.Td></Table.Tr>)}</Table.Tbody></Table></ScrollArea>
    </Stack></Modal>
  </Paper>;
}
