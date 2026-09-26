import { Suspense } from 'react';
import { MaskingWorkspace } from '@/features/masking/masking-workspace';
export default function Page() { return <Suspense fallback={<p>Loading Masking workspace…</p>}><MaskingWorkspace /></Suspense>; }
