import { useEffect, useState } from "react";
import { useStore } from "../lib/store";

export function LogoMark({ size = 22 }: { size?: number }) {
  const { pulseLogo } = useStore();
  const [pulsing, setPulsing] = useState(false);

  useEffect(() => {
    if (!pulsing) return;
    const t = window.setTimeout(() => setPulsing(false), 390);
    return () => window.clearTimeout(t);
  }, [pulsing]);

  const handleClick = () => {
    setPulsing(false);
    requestAnimationFrame(() => setPulsing(true));
    pulseLogo();
  };

  return (
    <button
      type="button"
      className="logomark-btn"
      data-pulsing={pulsing}
      onClick={handleClick}
      aria-label="Marrow mark — click for a heartbeat pulse"
      title="Tap to check Marrow's pulse"
    >
      <svg width={size} height={size} viewBox="0 0 28 28" fill="none" aria-hidden="true">
        <path d="M14 2.5L24.2 8.2L14 13.9L3.8 8.2L14 2.5Z" fill="#f2f2ef" />
        <path d="M3.8 9.8L12.9 15V25L3.8 19.8V9.8Z" fill="#b4b5ae" />
        <path d="M24.2 9.8L15.1 15V25L24.2 19.8V9.8Z" fill="#70716c" />
        <path d="M14 7.7L16.1 11.2C16.6 12.1 16 13.2 14.9 13.2H13.1C12 13.2 11.4 12.1 11.9 11.2L14 7.7Z" fill="var(--ink)" />
        <path d="M14 14.6V25.5" stroke="var(--ink)" strokeWidth="1.8" strokeLinecap="round" />
      </svg>
    </button>
  );
}
