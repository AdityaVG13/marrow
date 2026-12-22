export function LogoMark({ size = 18 }: { size?: number }) {
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 24 24"
      fill="none"
      aria-hidden="true"
      className="logomark"
    >
      <path
        fillRule="evenodd"
        clipRule="evenodd"
        d="M3.5 2H20.5C21.3284 2 22 2.67157 22 3.5V20.5C22 21.3284 21.3284 22 20.5 22H3.5C2.67157 22 2 21.3284 2 20.5V3.5C2 2.67157 2.67157 2 3.5 2ZM6 6V18H18V6H6Z"
        fill="#f2f2ef"
      />
      <rect x="9" y="9" width="6" height="6" fill="#dc1f3a" />
    </svg>
  );
}
