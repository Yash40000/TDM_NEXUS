import { Suspense } from 'react';
import { InsuranceSimulationPage } from '@/features/guidewire/insurance-simulation-page';

export default function Page() {
  return <Suspense fallback={null}><InsuranceSimulationPage /></Suspense>;
}
