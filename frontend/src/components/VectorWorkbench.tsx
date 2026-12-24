import { useEffect, useState } from 'react';
import { Cpu, Play, RefreshCw } from 'lucide-react';
import { api } from '../lib/api';
import { useWorkspaceStore } from '../store/useWorkspaceStore';
import type { VectorCollectionInfo, VectorSearchHit, WorkspaceTab } from '../types/linkhub';

export function VectorWorkbench({ tab }: { tab: WorkspaceTab }) {
  const { notify, connections } = useWorkspaceStore();
  const conn = connections.find((c) => c.id === tab.connectionId);
  const [collections, setCollections] = useState<VectorCollectionInfo[]>([]);
  const [selected, setSelected] = useState<string>('');
  const [vectorInput, setVectorInput] = useState('[0.12, -0.45, 0.88, 0.03]');
  const [topK, setTopK] = useState(10);
  const [hits, setHits] = useState<VectorSearchHit[]>([]);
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
        withVector: false,
      });
      setHits(res);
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
            {conn?.type || 'Vector'} ANN Search Workbench
          </span>
        </div>
        <button onClick={loadCollections} className="lh-btn lh-btn-subtle !h-[26px]">
          <RefreshCw size={12} /> Refresh Collections
        </button>
      </div>

      <div className="flex-1 min-h-0 flex">
        {/* Collections List */}
        <div className="w-[270px] border-r p-3 space-y-2 overflow-y-auto" style={{ borderColor: 'var(--border-subtle)' }}>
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
              <div className="font-mono text-[12.5px] font-semibold">{c.name}</div>
              <div className="text-[11px] font-mono mt-1 flex items-center justify-between" style={{ color: 'var(--text-muted)' }}>
                <span>{c.vectorDimension}d · {c.distanceMetric}</span>
                <span>{c.pointsCount.toLocaleString()} pts</span>
              </div>
            </div>
          ))}
        </div>

        {/* ANN Query & Similarity Hits */}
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
                  {searching ? 'Searching...' : 'ANN Search'}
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

          <div className="space-y-2 flex-1">
            {hits.map((hit, idx) => (
              <div
                key={hit.id}
                className="p-3 rounded-lg border space-y-2"
                style={{ backgroundColor: 'var(--bg-elevated)', borderColor: 'var(--border-subtle)' }}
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
