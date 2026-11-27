'use client';
import { useState } from 'react';
import { Button, Group, Modal, Select, Stack, Text, Autocomplete } from '@mantine/core';
import { IndianAddressOptionsControl, IndianAddressPreview, indianAddressParts, suggestIndianAddressPart } from './components';

export type AddressGroupMapping = { options:string; columns:Record<string,string> };
/** Shared guided multi-output configuration. Hosts decide whether to update a draft or persist atomically. */
export function AddressGroupBuilder({columns, disabled, onApply, saveLabel='Apply to draft', context, allowCustom=false}: {
 columns:string[]; disabled?:boolean; onApply:(mapping:AddressGroupMapping)=>void|Promise<void>; saveLabel?:string; context:string; allowCustom?:boolean;
}) {
 const [opened,setOpened]=useState(false),[busy,setBusy]=useState(false),[error,setError]=useState('');
 const [options,setOptions]=useState(''),[mapping,setMapping]=useState<Record<string,string>>({});
 const names=[...new Set(columns)];
 const selected=Object.values(mapping).filter(Boolean);
 const duplicate=new Set(selected.map(v=>v.toLowerCase())).size!==selected.length;
 const validOptions=/(?:^|;)(?:SOURCE|KEY|PARTS)=[^;]+/.test(options);
 const open=()=>{
  const suggested:Record<string,string>={};
  for(const name of names){const part=suggestIndianAddressPart(name);if((part!=='FULL'||/full.*addr|addr.*full|^address$/i.test(name))&&!suggested[part])suggested[part]=name;}
  setMapping(suggested);setOptions(suggested.LINE1||suggested.FULL?`SOURCE=${suggested.LINE1||suggested.FULL}`:'');setError('');setOpened(true);
 };
 return <><Button size="sm" variant="light" disabled={disabled} onClick={open}>Address multi-column lookup…</Button>
  <Modal opened={opened} onClose={()=>{if(!busy)setOpened(false);}} title="Address multi-column lookup" size="lg" zIndex={540}>
   <Stack gap="sm"><Text size="sm">{context}</Text><Text size="sm">One matching value selects one complete replacement address. Map its components below; no primary key or lookup table is required.</Text>
    {error&&<Text c="red" role="alert">{error}</Text>}
    <fieldset disabled={busy} style={{border:0,padding:0,margin:0}}><Stack gap="sm">
    <IndianAddressOptionsControl value={options} onChange={setOptions} columns={names} size="sm"/>
    <Text fw={700}>Replacement component → destination column</Text>
    <Text size="xs" c="dimmed">Review suggestions before applying. Blank components leave existing rules untouched. Mapped columns replace their current masking configuration.</Text>
    {indianAddressParts.map(part=>allowCustom?<Autocomplete key={part.value} label={part.label} data={names} value={mapping[part.value]||''} placeholder="Leave unmapped, or enter exact field name" onChange={column=>setMapping({...mapping,[part.value]:column})} comboboxProps={{withinPortal:true,zIndex:570}}/>:<Select key={part.value} label={part.label} searchable clearable data={names} value={mapping[part.value]||null} placeholder="Do not map" onChange={column=>setMapping({...mapping,[part.value]:column||''})} comboboxProps={{withinPortal:true,zIndex:570}}/>)}
    {duplicate&&<Text c="red">Each destination column can receive only one component.</Text>}
    <IndianAddressPreview part="FULL" options={options}/>
    </Stack></fieldset>
    <Group justify="flex-end"><Button variant="default" disabled={busy} onClick={()=>setOpened(false)}>Cancel</Button><Button loading={busy} disabled={!selected.length||duplicate||!validOptions} onClick={async()=>{
      setBusy(true);setError('');try {await onApply({options,columns:Object.fromEntries(Object.entries(mapping).filter(([,column])=>column).map(([part,column])=>[column,part]))});setOpened(false);}catch(e){setError(e instanceof Error?e.message:'Could not apply address group');}finally{setBusy(false);}
    }}>{saveLabel} ({selected.length} columns)</Button></Group>
   </Stack>
  </Modal></>;
}
