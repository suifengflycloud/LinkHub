import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  Background,
  Controls,
  Handle,
  MarkerType,
  MiniMap,
  Position,
  ReactFlow,
  useEdgesState,
  useNodesState,
  type Edge,
  type Node,
  type NodeProps,
} from '@xyflow/react';
import '@xyflow/react/dist/style.css';
import { Check, Copy, Download, KeyRound, Link2, RefreshCw, Search, Table2 } from 'lucide-react';
import { api } from '../lib/api';
import { useWorkspaceStore } from '../store/useWorkspaceStore';
import type { ErDiagramModel, ErTableNode, WorkspaceTab } from '../types/linkhub';

type TableFlowData = {
  table: ErTableNode;
  fkCols: Set<string>;
  highlighted: boolean;
  onInspect: (tableName: string) => void;
};

function ErTableCard({ data }: NodeProps<Node<TableFlowData>>) {
  const { table, fkCols, highlighted, onInspect } = data;
  return (
    <div
      className={`w-[265px] rounded-lg border overflow-hidden shadow-lg transition-all ${
        highlighted ? 'ring-2 ring-sky-400' : ''
      }`}
      style={{
        backgroundColor: 'var(--bg-surface)',
        borderColor: highlighted ? '#38bdf8' : 'var(--border-strong)',
      }}
    >
      <Handle type="target" position={Position.Left} className="!w-2 !h-2 !bg-sky-400 !border-0" />
      <Handle type="source" position={Position.Right} className="!w-2 !h-2 !bg-emerald-400 !border-0" />

      <div
        onDoubleClick={() => onInspect(table.tableName)}
        className="px-3 py-2 border-b flex items-center justify-between gap-2 cursor-pointer"
        style={{ backgroundColor: 'var(--bg-elevated)', borderColor: 'var(--border-subtle)' }}
        title="Double-click to preview table data"
      >
        <div className="flex items-center gap-1.5 min-w-0">
          <Table2 size={13} className="text-sky-400 shrink-0" />
          <span className="font-mono text-[12px] font-semibold truncate" style={{ color: 'var(--text-primary)' }}>
            {table.tableName}
          </span>
        </div>
        {table.estimatedRows !== null && (
          <span
            className="text-[10px] font-mono tabular-nums px-1.5 py-0.5 rounded shrink-0"
            style={{ backgroundColor: 'var(--bg-canvas)', color: 'var(--text-muted)' }}
          >
            {table.estimatedRows.toLocaleString()}
          </span>
        )}
      </div>

      <div className="divide-y max-h-[240px] overflow-y-auto" style={{ borderColor: 'var(--border-subtle)' }}>
        {table.columns.map((col) => {
          const isFk = fkCols.has(col.name);
          return (
            <div
              key={col.name}
              className="px-3 py-1 flex items-center justify-between gap-2 text-[11px] font-mono"
              style={{ borderColor: 'var(--border-subtle)' }}
            >
              <span className="flex items-center gap-1.5 min-w-0">
                {col.primaryKey ? (
                  <KeyRound size={10} className="text-amber-400 shrink-0" />
                ) : isFk ? (
                  <Link2 size={10} className="text-sky-400 shrink-0" />
                ) : (
                  <span className="w-[10px] shrink-0" />
                )}
                <span
                  className={`truncate ${col.primaryKey ? 'font-semibold' : ''}`}
                  style={{ color: 'var(--text-primary)' }}
                >
                  {col.name}
                </span>
              </span>
              <span className="text-[10px] shrink-0 uppercase" style={{ color: 'var(--text-muted)' }}>
                {col.typeName}
              </span>
            </div>
          );
        })}
      </div>
    </div>
  );
}

const nodeTypes = { erTable: ErTableCard };

export function ErDiagramWorkbench({ tab }: { tab: WorkspaceTab }) {
  const { connections, openTablePreview, notify } = useWorkspaceStore();
  const conn = connections.find((c) => c.id === tab.connectionId);

  const [model, setModel] = useState<ErDiagramModel | null>(null);
  const [loading, setLoading] = useState(true);
  const [search, setSearch] = useState('');
  const [copiedMermaid, setCopiedMermaid] = useState(false);

  const [nodes, setNodes, onNodesChange] = useNodesState<Node<TableFlowData>>([]);
  const [edges, setEdges, onEdgesChange] = useEdgesState<Edge>([]);

  const handleInspect = useCallback(
    (tableName: string) => {
      if (!conn) return;
      openTablePreview(conn, tab.database || conn.databaseName || 'main', {
        name: tableName,
        type: 'TABLE',
        schema: tab.schema || null,
        rowCount: null,
        comment: null,
      });
    },
    [conn, tab.database, tab.schema, openTablePreview]
  );

  const load = async () => {
    setLoading(true);
    try {
      const data = await api.getErDiagram(tab.connectionId, tab.database, tab.schema);
      setModel(data);
    } catch (e) {
      notify('error', e instanceof Error ? e.message : 'Failed to build ER diagram');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    load();
  }, [tab.connectionId, tab.database]);

  const fkColsByTable = useMemo(() => {
    const map = new Map<string, Set<string>>();
    if (!model) return map;
    for (const rel of model.relationships) {
      if (!map.has(rel.sourceTable)) map.set(rel.sourceTable, new Set());
      map.get(rel.sourceTable)!.add(rel.sourceColumn);
    }
    return map;
  }, [model]);

  useEffect(() => {
    if (!model) return;
    const flowNodes: Node<TableFlowData>[] = model.tables.map((t) => ({
      id: t.id,
      type: 'erTable',
      position: { x: t.x, y: t.y },
      data: {
        table: t,
        fkCols: fkColsByTable.get(t.tableName) || new Set(),
        highlighted: false,
        onInspect: handleInspect,
      },
    }));

    const flowEdges: Edge[] = model.relationships.map((rel) => ({
      id: rel.id,
      source: rel.sourceTable,
      target: rel.targetTable,
      type: 'smoothstep',
      animated: true,
      label: `${rel.sourceColumn} → ${rel.targetColumn}`,
      labelStyle: { fill: '#94a3b8', fontSize: 10, fontFamily: 'JetBrains Mono, monospace' },
      labelBgStyle: { fill: '#0f131a', fillOpacity: 0.9 },
      style: { stroke: '#38bdf8', strokeWidth: 1.5 },
      markerEnd: { type: MarkerType.ArrowClosed, color: '#38bdf8' },
    }));

    setNodes(flowNodes);
    setEdges(flowEdges);
  }, [model, fkColsByTable, handleInspect, setNodes, setEdges]);

  useEffect(() => {
    const q = search.trim().toLowerCase();
    setNodes((prev) =>
      prev.map((node) => {
        const nextHighlighted = Boolean(q && node.data.table.tableName.toLowerCase().includes(q));
        if (node.data.highlighted === nextHighlighted) return node;
        return { ...node, data: { ...node.data, highlighted: nextHighlighted } };
      })
    );
  }, [search, setNodes]);

  const exportMermaid = async () => {
    if (!model) return;
    const lines = ['erDiagram'];
    for (const t of model.tables) {
      lines.push(`    ${t.tableName} {`);
      for (const c of t.columns) {
        const cleanType = (c.typeName || 'TEXT').replace(/\s+/g, '_');
        const tag = c.primaryKey ? ' PK' : '';
        lines.push(`        ${cleanType} ${c.name}${tag}`);
      }
      lines.push('    }');
    }
    for (const r of model.relationships) {
      lines.push(`    ${r.targetTable} ||--o{ ${r.sourceTable} : "${r.sourceColumn}"`);
    }
    await navigator.clipboard.writeText(lines.join('\n'));
    setCopiedMermaid(true);
    notify('success', 'Copied Mermaid ER diagram syntax to clipboard');
    setTimeout(() => setCopiedMermaid(false), 1500);
  };

  const exportJson = () => {
    if (!model) return;
    const blob = new Blob([JSON.stringify(model, null, 2)], { type: 'application/json' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `${model.database || 'schema'}-er-diagram.json`;
    a.click();
    URL.revokeObjectURL(url);
  };

  return (
    <div className="flex flex-col h-full min-h-0" style={{ backgroundColor: 'var(--bg-canvas)' }}>
      {/* Toolbar */}
      <div
        className="h-[40px] shrink-0 px-3 border-b flex items-center justify-between gap-2"
        style={{ backgroundColor: 'var(--bg-elevated)', borderColor: 'var(--border-subtle)' }}
      >
        <div className="flex items-center gap-2.5 min-w-0">
          <span className="text-[12.5px] font-semibold truncate">
            ER · {conn?.name} ({tab.database || 'main'})
          </span>
          {model && (
            <span className="text-[11px] font-mono whitespace-nowrap shrink-0" style={{ color: 'var(--text-muted)' }}>
              {model.tables.length} tables · {model.relationships.length} FKs
            </span>
          )}
        </div>

        <div className="flex items-center gap-2">
          <div className="relative flex items-center">
            <Search size={12} className="absolute left-2.5" style={{ color: 'var(--text-muted)' }} />
            <input
              value={search}
              onChange={(e) => setSearch(e.target.value)}
              placeholder="Highlight table..."
              className="lh-input !h-[26px] !pl-7 !w-[170px] !text-[11.5px]"
            />
          </div>
          <button onClick={exportMermaid} className="lh-btn lh-btn-subtle !h-[26px]">
            {copiedMermaid ? <Check size={12} className="text-emerald-400" /> : <Copy size={12} />}
            Mermaid
          </button>
          <button onClick={exportJson} className="lh-btn lh-btn-subtle !h-[26px]">
            <Download size={12} />
            JSON
          </button>
          <button onClick={load} className="lh-btn !h-[26px]" title="Refresh ER Topology">
            <RefreshCw size={12} className={loading ? 'animate-spin' : ''} />
          </button>
        </div>
      </div>

      {/* React Flow Interactive Canvas */}
      <div className="flex-1 min-h-0 relative">
        {loading ? (
          <div className="h-full flex items-center justify-center text-[12.5px]" style={{ color: 'var(--text-muted)' }}>
            Analyzing tables, columns, and foreign key relationships...
          </div>
        ) : (
          <ReactFlow
            nodes={nodes}
            edges={edges}
            nodeTypes={nodeTypes}
            onNodesChange={onNodesChange}
            onEdgesChange={onEdgesChange}
            fitView
            minZoom={0.25}
            maxZoom={1.8}
          >
            <Background color="rgba(148, 163, 184, 0.14)" gap={24} size={1} />
            <Controls />
            <MiniMap
              nodeColor={() => '#1e293b'}
              maskColor="rgba(10, 12, 16, 0.65)"
              style={{ backgroundColor: '#11151d', border: '1px solid rgba(255,255,255,0.08)' }}
            />
          </ReactFlow>
        )}
      </div>
    </div>
  );
}
