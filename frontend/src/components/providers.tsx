'use client';

import { useState } from 'react';
import type { ReactNode } from 'react';
import { MantineProvider, Popover, Tooltip, createTheme } from '@mantine/core';
import { Notifications } from '@mantine/notifications';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { ApiError } from '@/lib/api';

/* IMPORTANT: every var() needs a fallback — if a custom property is missing, CSS drops
 * the WHOLE font-family declaration (serif Times everywhere), not just that one entry. */
const uiFont = "var(--font-inter, 'Segoe UI'), 'Segoe UI', system-ui, -apple-system, sans-serif";

/* Several modals and drawers use zIndex 300-700 so they sit above the app shell. Mantine puts
 * Select/MultiSelect/Menu dropdowns and tooltips at 300 by default, so inside those modals the
 * dropdown opened behind the modal and looked empty. Keep floating layers above every modal. */
const FLOATING_LAYER_Z_INDEX = 1000;

const theme = createTheme({
  primaryColor: 'blue',
  defaultRadius: 8,
  fontFamily: uiFont,
  fontFamilyMonospace: "var(--font-mono, Consolas), 'JetBrains Mono', Consolas, monospace",
  fontSizes: {
    xs: '12.5px',
    sm: '14px',
    md: '15px',
    lg: '17px',
    xl: '19px'
  },
  headings: {
    fontFamily: uiFont,
    fontWeight: '650'
  },
  components: {
    Popover: Popover.extend({ defaultProps: { zIndex: FLOATING_LAYER_Z_INDEX } }),
    Tooltip: Tooltip.extend({ defaultProps: { zIndex: FLOATING_LAYER_Z_INDEX } })
  }
});

export function Providers({ children }: { children: ReactNode }) {
  const [queryClient] = useState(
    () =>
      new QueryClient({
        defaultOptions: {
          queries: {
            staleTime: 20_000,
            refetchOnWindowFocus: false,
            retry: (failureCount, error) => {
              if (error instanceof ApiError && error.status >= 400 && error.status < 500) return false;
              return failureCount < 2;
            }
          },
          mutations: {
            retry: false
          }
        }
      })
  );

  return (
    <QueryClientProvider client={queryClient}>
      <MantineProvider theme={theme} defaultColorScheme="light">
        <Notifications position="top-right" />
        {children}
      </MantineProvider>
    </QueryClientProvider>
  );
}
