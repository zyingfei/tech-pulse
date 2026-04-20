type Point = { ts: string; value: number };

export function Sparkline({ points, width = 200, height = 48 }: { points: Point[]; width?: number; height?: number }) {
  if (points.length < 2) return <p style={{ color: '#888', fontSize: 12 }}>Not enough data</p>;
  const values = points.map(p => p.value);
  const min = Math.min(...values);
  const max = Math.max(...values);
  const range = max - min || 1;
  const pad = 4;
  const w = width - pad * 2;
  const h = height - pad * 2;
  const pts = points.map((p, i) => {
    const x = pad + (i / (points.length - 1)) * w;
    const y = pad + (1 - (p.value - min) / range) * h;
    return `${x},${y}`;
  });
  return (
    <svg width={width} height={height} style={{ display: 'block' }}>
      <polyline points={pts.join(' ')} fill="none" stroke="#1a6fa8" strokeWidth={1.5} />
    </svg>
  );
}
