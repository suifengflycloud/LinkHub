import { useState } from 'react';
import { AlertTriangle, CheckCircle2, Cpu, FileText, GitBranch, Zap } from 'lucide-react';
import type { ExplainPlanNode, ExplainPlanTree } from '../types/linkhub';

export function ExplainPlanVisualizer({ plan }: { plan: ExplainPlanTree }) {
  const [view, setView] = useState<'tree' | 'raw'>('tree');

  return (
    <div className="flex flex-col h-full min-h-0" style={{ backgroundColor: 'var(--bg-surface)' }}>
      {/* Diagnostic Header */}
      <div
        className="px-3 py-2 border-b flex items-center justify-between gap-3 shrink-0"
        style={{ backgroundColor: 'var(--bg-elevated)', borderColor: 'var(--border-subtle)' }}
      >
        <div className="flex items-center gap-2.5 text-[12px]">
          {plan.hasFullTableScan ? (
            <span className="inline-flex items-center gap-1.5 px-2 py-0.5 rounded bg-amber-500/15 text-amber-400 font-medium">
              <AlertTriangle size={12} />
              Full Table Scan Detected
            </span>
          ) : (
            <span className="inline-flex items-center gap-1.5 px-2 py-0.5 rounded bg-emerald-500/15 text-emerald-400 font-medium">
              <CheckCircle2 size={12} />
              Index-Optimized Plan
            </span>
          )}
          <span className="font-mono text-[11px]" style={{ color: 'var(--text-muted)' }}>
            Dialect: {plan.dialect}
          </span>
        </div>

        <div className="flex items-center gap-1">
          <button
            onClick={() => setView('tree')}
            className={`lh-btn !h-[24px] ${view === 'tree' ? '!bg-sky-500/15 !text-sky-400' : ''}`}
          >
            <GitBranch size={12} />
            Visual Tree
          </button>
          <button
            onClick={() => setView('raw')}
            className={`lh-btn !h-[24px] ${view === 'raw' ? '!bg-sky-500/15 !text-sky-400' : ''}`}
          >
            <FileText size={12} />
            Raw Output
          </button>
        </div>
      </div>

      <div className="flex-1 overflow-auto p-3.5 space-y-3">
        {/* Optimization Hints */}
        <div
          className="p-2.5 rounded-lg border text-[11.5px] space-y-1"
          style={{ backgroundColor: 'var(--bg-rail)', borderColor: 'var(--border-subtle)' }}
        >
          <div className="font-semibold flex items-center gap-1.5 text-sky-400">
            <Zap size={12} />
            Query Planner Diagnostics
          </div>
          {plan.recommendations.map((rec, i) => (
            <div key={i} style={{ color: 'var(--text-secondary)' }}>
              • {rec}
            </div>
          ))}
        </div>

        {view === 'tree' ? (
          <div className="space-y-2">
            {plan.roots.map((node) => (
              <PlanNodeCard key={node.id} node={node} depth={0} />
            ))}
          </div>
        ) : (
          <pre
            className="p-3 rounded-lg border font-mono text-[11.5px] whitespace-pre-wrap"
            style={{ backgroundColor: 'var(--bg-canvas)', borderColor: 'var(--border-subtle)' }}
          >
            {plan.rawOutput}
          </pre>
        )}
      </div>
    </div>
  );
}

function PlanNodeCard({ node, depth }: { node: ExplainPlanNode; depth: number }) {
  const badgeColor =
    node.accessType === 'FULL_SCAN'
      ? 'bg-red-500/15 text-red-400'
      : node.accessType === 'INDEX'
      ? 'bg-emerald-500/15 text-emerald-400'
      : node.accessType === 'SORT'
      ? 'bg-amber-500/15 text-amber-400'
      : 'bg-sky-500/15 text-sky-400';

  return (
    <div style={{ marginLeft: `${depth * 22}px` }} className="space-y-2">
      <div
        className="p-2.5 rounded-lg border space-y-1.5"
        style={{
          backgroundColor: 'var(--bg-elevated)',
          borderColor: node.accessType === 'FULL_SCAN' ? 'rgba(239,68,68,0.32)' : 'var(--border-subtle)',
        }}
      >
        <div className="flex items-center justify-between gap-2 flex-wrap">
          <div className="flex items-center gap-2">
            <Cpu size={13} className="text-sky-400 shrink-0" />
            <span className="font-medium text-[12.5px]">{node.operation}</span>
            {node.relation && (
              <span className="font-mono text-[11.5px] text-sky-400">on {node.relation}</span>
            )}
            {node.indexName && (
              <span className="font-mono text-[10.5px] px-1.5 py-0.5 rounded bg-emerald-500/12 text-emerald-400">
                IDX: {node.indexName}
              </span>
            )}
          </div>

          <div className="flex items-center gap-2 font-mono text-[10.5px]">
            {node.estimatedRows !== null && (
              <span style={{ color: 'var(--text-muted)' }}>~{node.estimatedRows.toLocaleString()} rows</span>
            )}
            {node.estimatedCost !== null && (
              <span style={{ color: 'var(--text-muted)' }}>cost {node.estimatedCost.toFixed(1)}</span>
            )}
            <span className={`px-1.5 py-0.5 rounded font-semibold ${badgeColor}`}>
              {node.accessType}
            </span>
          </div>
        </div>

        <div className="font-mono text-[11px]" style={{ color: 'var(--text-secondary)' }}>
          {node.detail}
        </div>

        {node.warning && (
          <div className="text-[11px] text-amber-400 flex items-center gap-1.5 pt-0.5">
            <AlertTriangle size={11} />
            {node.warning}
          </div>
        )}
      </div>

      {node.children.map((child) => (
        <PlanNodeCard key={child.id} node={child} depth={depth + 1} />
      ))}
    </div>
  );
}
