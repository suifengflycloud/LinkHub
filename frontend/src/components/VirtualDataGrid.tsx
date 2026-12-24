import { useEffect, useMemo, useRef, useState } from 'react';
import { useVirtualizer } from '@tanstack/react-virtual';
import { Check, Copy, Download, Filter, Shield, X } from 'lucide-react';
import type { QueryResult } from '../types/linkhub';

interface VirtualDataGridProps {
  result: QueryResult;
  editable?: boolean;
  onCellEdit?: (rowIndex: number, colIndex: number, newValue: string) => Promise<void>;
}

export function VirtualDataGrid({ result, editable, onCellEdit }: VirtualDataGridProps) {
  const parentRef = useRef<HTMLDivElement>(null);
  const committingRef = useRef(false);
  const [filterText, setFilterText] = useState('');
  const [selectedCell, setSelectedCell] = useState<{ row: number; col: number } | null>(null);
  const [editingCell, setEditingCell] = useState<{ row: number; col: number; draft: string } | null>(null);
  const [copiedCell, setCopiedCell] = useState(false);

  useEffect(() => {
    setSelectedCell(null);
    setEditingCell(null);
    committingRef.current = false;
  }, [result.executionId]);

  const filteredRows = useMemo(() => {
    const q = filterText.trim().toLowerCase();
    if (!q) return result.rows.map((r, idx) => ({ row: r, originalIndex: idx }));
    return result.rows
      .map((r, idx) => ({ row: r, originalIndex: idx }))
      .filter(({ row }) => row.some((cell) => cell !== null && String(cell).toLowerCase().includes(q)));
  }, [result.rows, filterText]);

  const rowVirtualizer = useVirtualizer({
    count: filteredRows.length,
    getScrollElement: () => parentRef.current,
    estimateSize: () => 30,
    overscan: 18,
  });

  const colWidths = useMemo(() => {
    return result.columns.map((col, idx) => {
      const headerChars = col.label.length + (col.typeName || 'ANY').length + (col.masked ? 8 : 5);
      let maxLen = headerChars;
      const sampleCount = Math.min(40, result.rows.length);
      for (let i = 0; i < sampleCount; i++) {
        const v = result.rows[i]?.[idx];
        if (v !== null && v !== undefined) {
          maxLen = Math.max(maxLen, Math.min(44, String(v).length + 3));
        }
      }
      return Math.max(125, Math.min(340, Math.round(maxLen * 8.1)));
    });
  }, [result.columns, result.rows]);

  const totalWidth = useMemo(() => colWidths.reduce((a, b) => a + b, 56), [colWidths]);

  const selectedValue =
    selectedCell !== null ? filteredRows[selectedCell.row]?.row[selectedCell.col] : undefined;
  const selectedCol = selectedCell !== null ? result.columns[selectedCell.col] : null;

  const exportCsv = () => {
    const escape = (v: unknown) => {
      if (v === null || v === undefined) return '';
      const s = String(v);
      return /[",\r\n]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s;
    };
    const header = result.columns.map((c) => escape(c.label)).join(',');
    const body = filteredRows.map(({ row }) => row.map(escape).join(',')).join('\n');
    downloadText(`${header}\n${body}`, 'linkhub-export.csv', 'text/csv');
  };

  const exportJson = () => {
    const objects = filteredRows.map(({ row }) => {
      const obj: Record<string, unknown> = {};
      result.columns.forEach((c, idx) => {
        obj[c.label] = row[idx];
      });
      return obj;
    });
    downloadText(JSON.stringify(objects, null, 2), 'linkhub-export.json', 'application/json');
  };

  const copySelected = async () => {
    if (selectedValue === undefined) return;
    await navigator.clipboard.writeText(selectedValue === null ? 'NULL' : String(selectedValue));
    setCopiedCell(true);
    setTimeout(() => setCopiedCell(false), 1200);
  };

  const commitEdit = async () => {
    if (!editingCell || !onCellEdit || committingRef.current) return;
    committingRef.current = true;
    const current = editingCell;
    setEditingCell(null);
    try {
      const target = filteredRows[current.row];
      if (target) {
        await onCellEdit(target.originalIndex, current.col, current.draft);
      }
    } finally {
      committingRef.current = false;
    }
  };

  return (
    <div className="flex flex-col h-full min-h-0" style={{ backgroundColor: 'var(--bg-surface)' }}>
      {/* Grid Utility Bar */}
      <div
        className="h-[34px] shrink-0 flex items-center justify-between px-3 border-b text-[11.5px]"
        style={{ backgroundColor: 'var(--bg-elevated)', borderColor: 'var(--border-subtle)' }}
      >
        <div className="flex items-center gap-3 tabular-nums">
          <span className="font-medium" style={{ color: 'var(--text-primary)' }}>
            {filteredRows.length.toLocaleString()} rows
            {result.hasMoreRows && <span className="text-amber-400 ml-1">(capped)</span>}
          </span>
          <span style={{ color: 'var(--text-muted)' }}>
            Exec {result.executionTimeMs}ms · Fetch {result.fetchTimeMs}ms
          </span>
          {result.masked && (
            <span className="inline-flex items-center gap-1 px-1.5 py-0.5 rounded bg-sky-500/12 text-sky-400 text-[10.5px]">
              <Shield size={11} />
              PII Masked
            </span>
          )}
        </div>

        <div className="flex items-center gap-2">
          <div className="relative flex items-center">
            <Filter size={12} className="absolute left-2 pointer-events-none" style={{ color: 'var(--text-muted)' }} />
            <input
              value={filterText}
              onChange={(e) => setFilterText(e.target.value)}
              placeholder="Filter rows..."
              className="lh-input !h-[24px] !pl-6 !pr-6 !w-[180px] !text-[11.5px]"
            />
            {filterText && (
              <button
                onClick={() => setFilterText('')}
                className="absolute right-1.5 cursor-pointer"
                style={{ color: 'var(--text-muted)' }}
              >
                <X size={11} />
              </button>
            )}
          </div>
          <button onClick={exportCsv} className="lh-btn !h-[24px] !px-2 !text-[11px]" title="Export CSV">
            <Download size={12} />
            CSV
          </button>
          <button onClick={exportJson} className="lh-btn !h-[24px] !px-2 !text-[11px]" title="Export JSON">
            <Download size={12} />
            JSON
          </button>
        </div>
      </div>

      {/* Virtualized Table Viewport */}
      <div className="flex flex-1 min-h-0">
        <div ref={parentRef} className="flex-1 overflow-auto relative">
          <div style={{ width: `${totalWidth}px`, minWidth: '100%' }}>
            {/* Sticky Header */}
            <div
              className="sticky top-0 z-10 flex border-b select-none"
              style={{
                backgroundColor: 'var(--bg-rail)',
                borderColor: 'var(--border-strong)',
                height: '34px',
              }}
            >
              <div
                className="w-[56px] shrink-0 flex items-center justify-center border-r font-mono text-[10.5px]"
                style={{ color: 'var(--text-muted)', borderColor: 'var(--border-subtle)' }}
              >
                #
              </div>
              {result.columns.map((col, idx) => (
                <div
                  key={`${col.label}-${idx}`}
                  style={{ width: `${colWidths[idx]}px`, borderColor: 'var(--border-subtle)' }}
                  className="shrink-0 px-2.5 flex items-center justify-between gap-1.5 border-r overflow-hidden"
                >
                  <span className="font-medium text-[11.5px] truncate flex items-center gap-1" style={{ color: 'var(--text-primary)' }}>
                    {col.masked && <Shield size={11} className="text-sky-400 shrink-0" />}
                    {col.label}
                  </span>
                  <span
                    className="font-mono text-[9.5px] uppercase truncate shrink-0"
                    style={{ color: 'var(--text-muted)' }}
                  >
                    {col.typeName || 'ANY'}
                  </span>
                </div>
              ))}
            </div>

            {/* Virtual Rows */}
            <div
              style={{
                height: `${rowVirtualizer.getTotalSize()}px`,
                width: '100%',
                position: 'relative',
              }}
            >
              {rowVirtualizer.getVirtualItems().map((vRow) => {
                const item = filteredRows[vRow.index];
                const isEven = vRow.index % 2 === 0;
                return (
                  <div
                    key={vRow.key}
                    style={{
                      position: 'absolute',
                      top: 0,
                      left: 0,
                      width: '100%',
                      height: `${vRow.size}px`,
                      transform: `translateY(${vRow.start}px)`,
                      backgroundColor: isEven ? 'transparent' : 'rgba(148, 163, 184, 0.028)',
                      borderColor: 'var(--border-subtle)',
                    }}
                    className="flex border-b hover:bg-sky-500/[0.06] transition-colors"
                  >
                    <div
                      className="w-[56px] shrink-0 flex items-center justify-center border-r font-mono text-[11px] tabular-nums select-none"
                      style={{ color: 'var(--text-muted)', borderColor: 'var(--border-subtle)' }}
                    >
                      {item.originalIndex + 1}
                    </div>
                    {item.row.map((val, colIdx) => {
                      const isSelected = selectedCell?.row === vRow.index && selectedCell?.col === colIdx;
                      const isEditing = editingCell?.row === vRow.index && editingCell?.col === colIdx;
                      const isNumeric = typeof val === 'number';
                      return (
                        <div
                          key={colIdx}
                          onClick={() => setSelectedCell({ row: vRow.index, col: colIdx })}
                          onDoubleClick={() => {
                            if (editable && onCellEdit) {
                              setEditingCell({
                                row: vRow.index,
                                col: colIdx,
                                draft: val === null ? '' : String(val),
                              });
                            }
                          }}
                          style={{
                            width: `${colWidths[colIdx]}px`,
                            borderColor: 'var(--border-subtle)',
                            boxShadow: isSelected ? 'inset 0 0 0 1.5px var(--accent)' : undefined,
                          }}
                          className={`shrink-0 px-2.5 flex items-center border-r font-mono text-[12px] overflow-hidden cursor-default ${
                            isNumeric ? 'justify-end tabular-nums' : 'justify-start'
                          }`}
                        >
                          {isEditing ? (
                            <input
                              autoFocus
                              value={editingCell.draft}
                              onChange={(e) => setEditingCell({ ...editingCell, draft: e.target.value })}
                              onKeyDown={(e) => {
                                if (e.key === 'Enter') commitEdit();
                                if (e.key === 'Escape') setEditingCell(null);
                              }}
                              onBlur={commitEdit}
                              className="w-full h-[22px] px-1 rounded bg-sky-500/15 text-[12px] font-mono outline-none"
                              style={{ color: 'var(--text-primary)' }}
                            />
                          ) : val === null || val === undefined ? (
                            <span
                              className="text-[10.5px] italic px-1.5 py-0.2 rounded"
                              style={{
                                backgroundColor: 'var(--bg-elevated)',
                                color: 'var(--text-muted)',
                              }}
                            >
                              NULL
                            </span>
                          ) : (
                            <span className="truncate" style={{ color: 'var(--text-primary)' }}>
                              {String(val)}
                            </span>
                          )}
                        </div>
                      );
                    })}
                  </div>
                );
              })}
            </div>
          </div>
        </div>

        {/* Cell Value Inspector Side Drawer */}
        {selectedCell !== null && selectedCol && (
          <div
            className="w-[260px] shrink-0 border-l flex flex-col"
            style={{ backgroundColor: 'var(--bg-rail)', borderColor: 'var(--border-subtle)' }}
          >
            <div
              className="h-[34px] px-3 flex items-center justify-between border-b"
              style={{ borderColor: 'var(--border-subtle)' }}
            >
              <div className="truncate">
                <span className="font-mono text-[11.5px] font-medium" style={{ color: 'var(--text-primary)' }}>
                  {selectedCol.label}
                </span>
              </div>
              <div className="flex items-center gap-1">
                <button onClick={copySelected} className="lh-btn !h-[22px] !px-1.5" title="Copy Value">
                  {copiedCell ? <Check size={12} className="text-emerald-400" /> : <Copy size={12} />}
                </button>
                <button onClick={() => setSelectedCell(null)} className="lh-btn !h-[22px] !px-1.5">
                  <X size={12} />
                </button>
              </div>
            </div>
            <div className="p-3 flex-1 overflow-auto">
              <div className="text-[10.5px] font-mono mb-2 uppercase" style={{ color: 'var(--text-muted)' }}>
                Type: {selectedCol.typeName || 'TEXT'} · Row #{(filteredRows[selectedCell.row]?.originalIndex ?? 0) + 1}
              </div>
              <pre
                className="font-mono text-[11.5px] whitespace-pre-wrap break-all p-2.5 rounded-md border"
                style={{
                  backgroundColor: 'var(--bg-canvas)',
                  borderColor: 'var(--border-subtle)',
                  color: 'var(--text-primary)',
                }}
              >
                {selectedValue === null || selectedValue === undefined ? 'NULL' : String(selectedValue)}
              </pre>
            </div>
          </div>
        )}
      </div>
    </div>
  );
}

function downloadText(content: string, filename: string, mime: string) {
  const blob = new Blob([content], { type: mime });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  a.click();
  URL.revokeObjectURL(url);
}
