export function LogoMark({ size = 20 }: { size?: number }) {
  return (
    <img
      src="/logo-64.webp"
      srcSet="/logo-64.webp 1x, /logo-128.webp 2x"
      width={size}
      height={size}
      alt=""
      aria-hidden="true"
      decoding="async"
      className="logomark"
    />
  );
}