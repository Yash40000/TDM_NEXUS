import type { NextConfig } from 'next';

const apiBase = process.env.FORGETDM_API_BASE || 'http://localhost:8088';
const distDir = process.env.FORGETDM_NEXT_DIST_DIR?.trim();

const nextConfig: NextConfig = {
  output: 'standalone',
  // Customer runtime distributions must not expose original source through browser maps.
  productionBrowserSourceMaps: false,
  turbopack: {
    // Keep module discovery and the persistent task graph inside this package.
    root: process.cwd()
  },
  ...(distDir ? { distDir } : {}),
  async rewrites() {
    return [
      {
        source: '/api/:path*',
        destination: `${apiBase}/api/:path*`
      }
    ];
  }
};

export default nextConfig;
