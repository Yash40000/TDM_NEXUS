/**
 * TDM Nexus mark: a central hub joined to six nodes (sources and targets around one platform).
 * Decorative; the product name is always shown as text next to it.
 */
export function BrandMark({ className }: { className?: string }) {
  return (
    <span className={className ? `forge-brand-mark ${className}` : 'forge-brand-mark'} aria-hidden="true">
      <svg viewBox="0 0 120 120" width="24" height="24" focusable="false">
        <g stroke="#FFFFFF" strokeWidth="7" strokeLinecap="round">
          <line x1="60" y1="60" x2="98.1" y2="82" />
          <line x1="60" y1="60" x2="60" y2="104" />
          <line x1="60" y1="60" x2="21.9" y2="82" />
          <line x1="60" y1="60" x2="21.9" y2="38" />
          <line x1="60" y1="60" x2="60" y2="16" />
          <line x1="60" y1="60" x2="98.1" y2="38" />
        </g>
        <g fill="#FFFFFF">
          <circle cx="98.1" cy="82" r="10" />
          <circle cx="60" cy="104" r="10" />
          <circle cx="21.9" cy="82" r="10" />
          <circle cx="21.9" cy="38" r="10" />
          <circle cx="60" cy="16" r="10" />
          <circle cx="98.1" cy="38" r="10" />
        </g>
        <polygon points="60,38 79,49 79,71 60,82 41,71 41,49" fill="#14B8A6" />
      </svg>
    </span>
  );
}
