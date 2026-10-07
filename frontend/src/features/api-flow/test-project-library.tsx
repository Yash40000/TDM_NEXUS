'use client';
import {useState} from 'react';
import Link from 'next/link';
import {Alert,Badge,Button,Card,Group,SimpleGrid,Stack,Text,TextInput,Title} from '@mantine/core';
import {IconArrowLeft,IconDownload,IconSearch,IconTestPipe} from '@tabler/icons-react';
import {useQuery} from '@tanstack/react-query';
import {apiFetch} from '@/lib/api';
import {usePermissions} from '@/lib/use-permissions';
type Project={id:string;name:string;category:string;description:string;version:number;execution:string};
export function TestProjectLibrary(){
  const {can}=usePermissions();const allowed=can('datascope.read');
  const [search,setSearch]=useState('');const [error,setError]=useState('');const [busy,setBusy]=useState('');
  const projects=useQuery({queryKey:['api-flows','test-projects'],enabled:allowed,queryFn:()=>apiFetch<Project[]>('/api/api-flows/test-projects')});
  const download=async(project:Project)=>{setBusy(project.id);setError('');try{
    const response=await fetch(`/api/api-flows/test-projects/${encodeURIComponent(project.id)}/download`,{credentials:'include',cache:'no-store'});
    if(!response.ok)throw new Error('Could not download this project. Check your access and backend availability.');
    const url=URL.createObjectURL(await response.blob());const link=document.createElement('a');link.href=url;link.download=`forge-tests-${project.id}-v${project.version}.zip`;link.click();setTimeout(()=>URL.revokeObjectURL(url),1000);
  }catch(issue){setError(issue instanceof Error?issue.message:'Download failed');}finally{setBusy('');}};
  if(!allowed)return <Alert color="yellow">Data scope read access is required.</Alert>;
  const visible=(projects.data||[]).filter(item=>`${item.name} ${item.category} ${item.description}`.toLowerCase().includes(search.toLowerCase()));
  return <Stack p="lg" gap="lg" style={{maxWidth:1200,margin:'0 auto'}}>
    <Group justify="space-between"><Group gap="sm"><IconTestPipe size={25}/><Title order={2}>Test project library</Title></Group><Button component={Link} href="/agent-studio" variant="subtle" leftSection={<IconArrowLeft size={15}/>}>Agent Studio</Button></Group>
    <Text c="dimmed">Start a reusable test repository. Keep your scenarios, fixtures and assertions under version control.</Text>
    <Alert color="blue" title="Downloadable projects · managed execution not connected yet">These are starter projects, not completed business test suites. Configure your authorized target and expected results before running. Nothing is installed or executed by downloading.</Alert>
    <TextInput aria-label="Search test projects" placeholder="Search UI, API, performance or framework" leftSection={<IconSearch size={17}/>} value={search} onChange={event=>setSearch(event.currentTarget.value)}/>
    {error?<Alert color="red" withCloseButton onClose={()=>setError('')}>{error}</Alert>:null}
    {projects.isError?<Alert color="red" title="Library unavailable">The project catalog could not load.<Button variant="subtle" onClick={()=>void projects.refetch()}>Retry</Button></Alert>:projects.isPending?<Text>Loading test projects…</Text>:<SimpleGrid cols={{base:1,sm:2}}>{visible.map(project=><Card key={project.id} withBorder radius="md" p="lg"><Stack h="100%" gap="md"><Group justify="space-between"><Title order={3}>{project.name}</Title><Badge variant="light">v{project.version}</Badge></Group><Text size="xs" fw={700} c="blue">{project.category}</Text><Text size="sm" style={{flex:1}}>{project.description}</Text><Group justify="space-between"><Text size="xs" c="dimmed">Source project · run externally</Text><Button variant="light" leftSection={<IconDownload size={15}/>} loading={busy===project.id} disabled={!!busy} onClick={()=>void download(project)}>Download project</Button></Group></Stack></Card>)}</SimpleGrid>}
    {!projects.isPending&&!projects.isError&&!visible.length?<Text c="dimmed">No projects match this search.</Text>:null}
    <Card withBorder radius="md"><Text fw={650}>Next: governed test execution</Text><Text size="sm" c="dimmed">Runner workers, database assertions, TDM Nexus entity-release fixtures and consolidated reports still need integration. Application-specific selectors and expected outcomes must be reviewed; AI must not invent them.</Text></Card>
  </Stack>;
}
