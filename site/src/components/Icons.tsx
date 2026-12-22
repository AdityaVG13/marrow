import type { SVGProps } from "react";

type P = SVGProps<SVGSVGElement> & { size?: number };

const base = (size = 14) => ({
  width: size,
  height: size,
  viewBox: "0 0 16 16",
  fill: "none",
  stroke: "currentColor",
  strokeWidth: 1.5,
  strokeLinecap: "round" as const,
  strokeLinejoin: "round" as const,
  "aria-hidden": true as const,
});

export function IconCopy({ size = 13, ...p }: P) {
  return (
    <svg {...base(size)} {...p}>
      <rect x="5.5" y="5.5" width="8" height="8" rx="1.5" />
      <path d="M10.5 5.5V3.8A1.3 1.3 0 0 0 9.2 2.5H3.8A1.3 1.3 0 0 0 2.5 3.8v5.4a1.3 1.3 0 0 0 1.3 1.3h1.7" />
    </svg>
  );
}

export function IconCheck({ size = 13, ...p }: P) {
  return (
    <svg {...base(size)} {...p}>
      <path d="M3.2 8.4L6.4 11.6L12.8 4.8" />
    </svg>
  );
}

export function IconChevron({ size = 13, ...p }: P) {
  return (
    <svg {...base(size)} {...p}>
      <path d="M6 3.5L10.5 8L6 12.5" />
    </svg>
  );
}

export function IconSearch({ size = 13, ...p }: P) {
  return (
    <svg {...base(size)} {...p}>
      <circle cx="7" cy="7" r="4.5" />
      <path d="M10.5 10.5L13.5 13.5" />
    </svg>
  );
}

export function IconPlay({ size = 12, ...p }: P) {
  return (
    <svg {...base(size)} {...p} fill="currentColor" stroke="none">
      <path d="M4.2 2.8L12.8 8L4.2 13.2V2.8Z" />
    </svg>
  );
}

export function IconPause({ size = 12, ...p }: P) {
  return (
    <svg {...base(size)} {...p} fill="currentColor" stroke="none">
      <rect x="3.5" y="3" width="3" height="10" rx="0.8" />
      <rect x="9.5" y="3" width="3" height="10" rx="0.8" />
    </svg>
  );
}

export function IconVolume({ size = 13, ...p }: P) {
  return (
    <svg {...base(size)} {...p}>
      <path d="M2.5 6.2H5.2L8.5 3.4V12.6L5.2 9.8H2.5V6.2Z" />
      <path d="M11 5.6C11.9 6.3 12.4 7.1 12.4 8C12.4 8.9 11.9 9.7 11 10.4" />
    </svg>
  );
}

export function IconVolumeOff({ size = 13, ...p }: P) {
  return (
    <svg {...base(size)} {...p}>
      <path d="M2.5 6.2H5.2L8.5 3.4V12.6L5.2 9.8H2.5V6.2Z" />
      <path d="M11 6L14 10M14 6L11 10" />
    </svg>
  );
}

export function IconGrab({ size = 12, ...p }: P) {
  return (
    <svg {...base(size)} {...p}>
      <path d="M5.5 3.5v9M10.5 3.5v9" />
    </svg>
  );
}

export function IconArrowRight({ size = 13, ...p }: P) {
  return (
    <svg {...base(size)} {...p}>
      <path d="M3 8h10M9 4l4 4-4 4" />
    </svg>
  );
}
