import { useEffect, useState } from 'react';
import { Cpu, Play, RefreshCw, Sparkles } from 'lucide-react';
import { api } from '../lib/api';
import { useWorkspaceStore } from '../store/useWorkspaceStore';
import type {
  VectorCollectionInfo,
  VectorProjectionResult,
  VectorSearchHit,
  WorkspaceTab,
} from '../types/linkhub';

export function VectorWorkbench({ tab }: { tab: WorkspaceTab }) {
  const { notify, connections } = useWorkspaceStore();
  const conn = connections.find((c) => c.id === tab.connectionId);

  const [collections, setCollections] = useState<VectorCollectionInfo[]>([]);
  const [selected, setSelected] = useState<string>('');
  const [vectorInput, setVectorInput] = useState('[0.12, -0.45, 0.88, 0.03]');
  const [topK, setTopK] = useState(10);
  const [hits, setHits] = useState<VectorSearchHit[]>([]);
  const [projection, setProjection] = useState<VectorProjectionResult | null>(null);
  const [hoveredId, setHoveredId] = useState<string | null>(null);
  const [searching, setSearching] = useState(false);

  const loadCollections = async () => {
    try {
      const list = await api.listVectorCollections(tab.connectionId);
      setCollections(list);
      if (list.length > 0 && !selected) setSelected(list[0].name);
    } catch (e) {
      notify('error', e instanceof Error ? e.message : 'Failed to list vector collections');
    }
  };

  useEffect(() => {
    loadCollections();
  }, [tab.connectionId]);

  const runSearch = async () => {
    if (!selected) return;
    let parsed: number[];
    try {
      parsed = JSON.parse(vectorInput);
      if (!Array.isArray(parsed)) throw new Error('Must be JSON number array');
    } catch {
      notify('error', 'Vector query must be a valid JSON array of numbers, e.g. [0.1, 0.2, ...]');
      return;
    }
    setSearching(true);
    try {
      const res = await api.searchVectors({
        connectionId: tab.connectionId,
        collectionName: selected,
        vector: parsed,
        topK,
        withPayload: true,
        withVector: true,
      });
      setHits(res);
      const proj = await api.projectVectors(parsed, res);
      setProjection(proj);
    } catch (e) {
      notify('error', e instanceof Error ? e.message : 'Vector ANN search failed');
    } finally {
      setSearching(false);
    }
  };

  return (
    <div className="flex flex-col h-full min-h-0" style={{ backgroundColor: 'var(--bg-surface)' }}>
      <div
        className="h-[40px] px-3 border-b flex items-center justify-between"
        style={{ backgroundColor: 'var(--bg-elevated)', borderColor: 'var(--border-subtle)' }}
      >
        <div className="flex items-center gap-2">
          <Cpu size={14} className="text-sky-400" />
          <span className="font-medium text-[12.5px]">
            {conn?.type || 'Vector'} ANN Search & 2D PCA Workbench
          </span>
        </div>
        <button onClick={loadCollections} className="lh-btn lh-btn-subtle !h-[26px]">
          <RefreshCw size={12} /> Refresh Collections
        </button>
      </div>

      <div className="flex-1 min-h-0 flex">
        {/* Collections List */}
        <div className="w-[260px] border-r p-3 space-y-2 overflow-y-auto" style={{ borderColor: 'var(--border-subtle)' }}>
          <div className="text-[10.5px] font-semibold uppercase tracking-wider" style={{ color: 'var(--text-muted)' }}>
            Collections ({collections.length})
          </div>
          {collections.map((c) => (
            <div
              key={c.name}
              onClick={() => setSelected(c.name)}
              className={`p-2.5 rounded-lg border cursor-pointer transition-colors ${
                selected === c.name ? 'border-sky-400 bg-sky-500/10' : 'hover:bg-white/[0.03]'
              }`}
              style={selected !== c.name ? { borderColor: 'var(--border-subtle)' } : undefined}
            >
              <div className="font-mono text-[12.5px] font-semibold truncate">{c.name}</div>
              <div className="text-[11px] font-mono mt-1 flex items-center justify-between" style={{ color: 'var(--text-muted)' }}>
                <span>{c.vectorDimension}d · {c.distanceMetric}</span>
                <span>{c.pointsCount.toLocaleString()} pts</span>
              </div>
            </div>
          ))}
        </div>

        {/* ANN Query + 2D Scatter Map + Hits */}
        <div className="flex-1 p-4 flex flex-col gap-3 min-w-0 overflow-y-auto">
          <div className="space-y-2">
            <div className="flex items-center justify-between">
              <label className="text-[11.5px] font-medium" style={{ color: 'var(--text-secondary)' }}>
                Query Embedding Vector (JSON Float Array)
              </label>
              <div className="flex items-center gap-2">
                <span className="text-[11px]" style={{ color: 'var(--text-muted)' }}>Top-K:</span>
                <input
                  type="number"
                  min={1}
                  max={200}
                  value={topK}
                  onChange={(e) => setTopK(Number(e.target.value))}
                  className="lh-input !h-[26px] !w-[68px] font-mono"
                />
                <button onClick={runSearch} disabled={searching || !selected} className="lh-btn lh-btn-primary !h-[26px]">
                  <Play size={11} />
                  {searching ? 'Searching...' : 'ANN Search + 2D PCA'}
                </button>
              </div>
            </div>
            <textarea
              rows={3}
              value={vectorInput}
              onChange={(e) => setVectorInput(e.target.value)}
              className="lh-textarea font-mono text-[11.5px]"
            />
          </div>

          {/* Interactive 2D Vector Space PCA Scatter Map */}
          {projection && projection.points.length > 0 && (
            <VectorScatterMap
              projection={projection}
              hoveredId={hoveredId}
              onHover={setHoveredId}
            />
          )}

          <div className="space-y-2 flex-1">
            {hits.map((hit, idx) => (
              <div
                key={hit.id}
                onMouseEnter={() => setHoveredId(hit.id)}
                onMouseLeave={() => setHoveredId(null)}
                className={`p-3 rounded-lg border space-y-2 transition-colors ${
                  hoveredId === hit.id ? 'border-sky-400 bg-sky-500/[0.08]' : ''
                }`}
                style={
                  hoveredId !== hit.id
                    ? { backgroundColor: 'var(--bg-elevated)', borderColor: 'var(--border-subtle)' }
                    : undefined
                }
              >
                <div className="flex items-center justify-between font-mono text-[12px]">
                  <span>
                    #{idx + 1} · ID <strong className="text-sky-400">{hit.id}</strong>
                  </span>
                  <span className="text-emerald-400 font-semibold">
                    Score: {hit.score.toFixed(5)}
                  </span>
                </div>
                <div className="h-1.5 rounded-full overflow-hidden bg-slate-700/40">
                  <div
                    className="h-full bg-sky-400 rounded-full"
                    style={{ width: `${Math.max(4, Math.min(100, Math.abs(hit.score) * 100))}%` }}
                  />
                </div>
                <pre
                  className="p-2 rounded font-mono text-[11px] overflow-auto"
                  style={{ backgroundColor: 'var(--bg-canvas)', color: 'var(--text-secondary)' }}
                >
                  {JSON.stringify(hit.payload, null, 2)}
                </pre>
              </div>
            ))}
          </div>
        </div>
      </div>
    </div>
  );
}

function VectorScatterMap({
  projection,
  hoveredId,
  onHover,
}: {
  projection: VectorProjectionResult;
  hoveredId: string | null;
  onHover: (id: string | null) => void;
}) {
  const xs = projection.points.map((p) => p.x);
  const ys = projection.points.map((p) => p.y);
  const minX = Math.min(...xs, -0.1);
  const maxX = Math.max(...xs, 0.1);
  const minY = Math.min(...ys, -0.1);
  const maxY = Math.max(...ys, 0.1);
  const spanX = Math.max(1e-6, maxX - minX);
  const spanY = Math.max(1e-6, maxY - minY);

  const mapX = (x: number) => 44 + ((x - minX) / spanX) * 432;
  const mapY = (y: number) => 186 - ((y - minY) / spanY) * 152;
  const queryPt = projection.points.find((p) => p.isQuery);
  const hoveredPt = projection.points.find((p) => p.id === hoveredId);

  return (
    <div
      className="p-3 rounded-lg border space-y-2"
      style={{ backgroundColor: 'var(--bg-elevated)', borderColor: 'var(--border-subtle)' }}
    >
      <div className="flex items-center justify-between text-[11.5px]">
        <span className="font-semibold flex items-center gap-1.5 text-sky-400">
          <Sparkles size={13} />
          2D Embedding Space ({projection.method})
        </span>
        <span className="font-mono text-[10.5px]" style={{ color: 'var(--text-muted)' }}>
          {projection.originalDimension > 0 ? `${projection.originalDimension}D → 2D · ` : ''}
          Variance {projection.varianceExplainedPct.toFixed(1)}%
        </span>
      </div>

      <svg viewBox="0 0 520 220" className="w-full h-[210px] rounded-md" style={{ backgroundColor: 'var(--bg-canvas)' }}>
        <line x1="44" y1="110" x2="476" y2="110" stroke="rgba(148,163,184,0.14)" strokeDasharray="3 3" />
        <line x1="260" y1="24" x2="260" y2="196" stroke="rgba(148,163,184,0.14)" strokeDasharray="3 3" />

        {queryPt &&
          projection.points
            .filter((p) => !p.isQuery)
            .map((p) => (
              <line
                key={`line-${p.id}`}
                x1={mapX(queryPt.x)}
                y1={mapY(queryPt.y)}
                x2={mapX(p.x)}
                y2={mapY(p.y)}
                stroke={hoveredId === p.id ? '#38bdf8' : 'rgba(56,189,248,0.16)'}
                strokeWidth={hoveredId === p.id ? 1.5 : 1}
              />
            ))}

        {projection.points.map((pt) => {
          const cx = mapX(pt.x);
          const cy = mapY(pt.y);
          const isHov = hoveredId === pt.id;
          return (
            <g
              key={pt.id}
              onMouseEnter={() => onHover(pt.id)}
              onMouseLeave={() => onHover(null)}
              className="cursor-pointer"
            >
              <circle
                cx={cx}
                cy={cy}
                r={pt.isQuery ? 7 : isHov ? 7 : 5}
                fill={pt.isQuery ? '#f59e0b' : '#38bdf8'}
                fillOpacity={pt.isQuery ? 1 : Math.max(0.45, Math.min(1, Math.abs(pt.score)))}
                stroke={isHov || pt.isQuery ? '#ffffff' : 'none'}
                strokeWidth={1.5}
              />
              <text
                x={cx + 8}
                y={cy + 3}
                fill={pt.isQuery ? '#fbbf24' : '#94a3b8'}
                fontSize="9.5"
                fontFamily="JetBrains Mono, monospace"
              >
                {pt.isQuery ? 'QUERY' : pt.id.slice(0, 10)}
              </text>
            </g>
          );
        })}
      </svg>

      {hoveredPt && (
        <div className="text-[11px] font-mono flex items-center justify-between" style={{ color: 'var(--text-secondary)' }}>
          <span>
            Point <strong>{hoveredPt.id}</strong> ({hoveredPt.x.toFixed(3)}, {hoveredPt.y.toFixed(3)})
          </span>
          <span className="text-emerald-400">Score: {hoveredPt.score.toFixed(5)}</span>
        </div>
      )}
    </div>
  );
}
