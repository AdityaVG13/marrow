import { useEffect, useRef } from "react";

export function HeroDots() {
  const canvasRef = useRef<HTMLCanvasElement | null>(null);

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    if (window.matchMedia("(prefers-reduced-motion: reduce)").matches) return;
    const ctx = canvas.getContext("2d");
    if (!ctx) return;

    let visible = true;
    let raf = 0;
    let pointerX = -9999;
    let pointerY = -9999;
    let pulseStart = 0;
    let width = 0;
    let height = 0;
    let dpr = 1;

    const resize = () => {
      const rect = canvas.getBoundingClientRect();
      dpr = Math.min(window.devicePixelRatio || 1, 2);
      width = rect.width;
      height = rect.height;
      canvas.width = Math.max(1, Math.floor(width * dpr));
      canvas.height = Math.max(1, Math.floor(height * dpr));
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    };
    resize();

    const onMove = (e: PointerEvent) => {
      const rect = canvas.getBoundingClientRect();
      pointerX = e.clientX - rect.left;
      pointerY = e.clientY - rect.top;
    };
    const onLeave = () => {
      pointerX = -9999;
      pointerY = -9999;
    };
    const onPulse = () => {
      pulseStart = performance.now();
    };

    const io = new IntersectionObserver(
      (entries) => {
        visible = entries[0]?.isIntersecting ?? false;
      },
      { threshold: 0 }
    );
    io.observe(canvas);

    window.addEventListener("resize", resize);
    window.addEventListener("pointermove", onMove, { passive: true });
    window.addEventListener("pointerleave", onLeave);
    window.addEventListener("marrow:pulse", onPulse);

    const pitch = 20;
    const draw = (now: number) => {
      raf = requestAnimationFrame(draw);
      if (!visible || width === 0) return;
      ctx.clearRect(0, 0, width, height);

      const pulseAge = pulseStart ? (now - pulseStart) / 1000 : 99;
      const pulseR = pulseAge * 520;
      const ink = getComputedStyle(document.documentElement).getPropertyValue("--ink").trim() || "#dc1f3a";

      for (let y = 10; y < height; y += pitch) {
        for (let x = 10; x < width; x += pitch) {
          const dx = x - pointerX;
          const dy = y - pointerY;
          const dist = Math.hypot(dx, dy);
          const prox = Math.max(0, 1 - dist / 140);

          let wave = 0;
          if (pulseAge < 1.3) {
            const pd = Math.hypot(x - 120, y - 24);
            const diff = Math.abs(pd - pulseR);
            if (diff < 46) wave = (1 - diff / 46) * (1 - pulseAge / 1.3);
          }

          const energy = Math.max(prox * 0.85, wave);
          const r = 1.0 + energy * 1.35;
          if (energy > 0.14) {
            ctx.fillStyle = ink;
            ctx.globalAlpha = 0.25 + energy * 0.55;
          } else {
            ctx.fillStyle = "#f2f2ef";
            ctx.globalAlpha = 0.08 + prox * 0.18;
          }
          ctx.fillRect(x - r * 0.5, y - r * 0.5, r, r);
        }
      }
      ctx.globalAlpha = 1;
    };

    raf = requestAnimationFrame(draw);
    return () => {
      cancelAnimationFrame(raf);
      io.disconnect();
      window.removeEventListener("resize", resize);
      window.removeEventListener("pointermove", onMove);
      window.removeEventListener("pointerleave", onLeave);
      window.removeEventListener("marrow:pulse", onPulse);
    };
  }, []);

  return <canvas ref={canvasRef} className="hero-dots" aria-hidden="true" />;
}
