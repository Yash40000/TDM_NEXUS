import { redirectMasking } from '@/features/masking/legacy-workspace-redirect';

export default function Page({ searchParams }: { searchParams: Promise<Record<string, string | string[] | undefined>> }) {
  return redirectMasking('functions', searchParams);
}
