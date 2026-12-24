import { useEffect, useState } from 'react';
import { Layers, Play, RefreshCw, Save, Search, Trash2 } from 'lucide-react';
import { api } from '../lib/api';
import { useWorkspaceStore } from '../store/useWorkspaceStore';
import type { NoSqlKeyEntry, WorkspaceTab } from '../types/linkhub';

export function NoSqlWorkbench({ tab }: { tab: WorkspaceTab }) {
  const { notify } = useWorkspaceStore();
  const [pattern, setPattern] = useState('*');
  const [keys, setKeys] = useState<NoSqlKeyEntry[]>([]);
  const [selected, setSelected] = useState<NoSqlKeyEntry | null>(null);
  const [draftVal, setDraftVal] = useState('');
  const [command, setCommand] = useState('PING');
  const [cmdOutput, setCmdOutput] = useState('');
  const [loading, setLoading] = useState(false);

  const scan = async () => {
    setLoading(true);
    try {
      const list = await api.scanNoSqlKeys(tab.connectionId, pattern, 200);
      setKeys(list);
    } catch (e) {
      notify('error', e instanceof Error ? e.message : 'Redis SCAN failed');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    scan();
  }, [tab.connectionId]);

  const inspectKey = async (key: string) => {
    const detail = await api.getNoSqlKey(tab.connectionId, key);
    setSelected(detail);
    setDraftVal(typeof detail.value === 'string' ? detail.value : JSON.stringify(detail.value, null, 2));
  };

  const handleSaveKey = async () => {
    if (!selected) return;
    await api.setNoSqlKey(tab.connectionId, selected.key, draftVal, selected.ttlSeconds > 0 ? selected.ttlSeconds : null);
    notify('success', `Updated key "${selected.key}"`);
  };

  const handleDeleteKey = async (key: string) => {
    await api.deleteNoSqlKey(tab.connectionId, key);
    setSelected(null);
    scan();
    notify('info', `Deleted key "${key}"`);
  };

  const runCmd = async () => {
    try {
      const res = await api.execNoSqlCommand(tab.connectionId, command);
      setCmdOutput(res.output);
    } catch (e) {
      setCmdOutput(`ERR: ${e instanceof Error ? e.message : 'Command failed'}`);
    }
  };

  return (
    <div className="flex flex-col h-full min-h-0" style={{ backgroundColor: 'var(--bg-surface)' }}>
      <div
        className="h-[40px] px-3 border-b flex items-center justify-between gap-2"
        style={{ backgroundColor: 'var(--bg-elevated)', borderColor: 'var(--border-subtle)' }}
      >
        <div className="flex items-center gap-2">
          <Layers size={14} className="text-amber-400" />
          <div className="relative flex items-center">
            <Search size={12} className="absolute left-2.5" style={{ color: 'var(--text-muted)' }} />
            <input
              value={pattern}
              onChange={(e) => setPattern(e.target.value)}
              onKeyDown={(e) => e.key === 'Enter' && scan()}
              placeholder="SCAN pattern (e.g. session:*)"
              className="lh-input !h-[26px] !pl-7 !w-[240px] font-mono"
            />
          </div>
          <button onClick={scan} className="lh-btn lh-btn-subtle !h-[26px]">
            <RefreshCw size={12} className={loading ? 'animate-spin' : ''} />
            SCAN
          </button>
        </div>

        <div className="flex items-center gap-2">
          <input
            value={command}
            onChange={(e) => setCommand(e.target.value)}
            onKeyDown={(e) => e.key === 'Enter' && runCmd()}
            placeholder="Redis CLI command..."
            className="lh-input !h-[26px] !w-[240px] font-mono"
          />
          <button onClick={runCmd} className="lh-btn lh-btn-primary !h-[26px]">
            <Play size={11} />
            Exec
          </button>
        </div>
      </div>

      <div className="flex-1 min-h-0 flex">
        <div className="w-[300px] border-r overflow-y-auto p-2 space-y-1" style={{ borderColor: 'var(--border-subtle)' }}>
          {keys.map((k) => (
            <div
              key={k.key}
              onClick={() => inspectKey(k.key)}
              className={`px-2.5 py-1.5 rounded-md cursor-pointer flex items-center justify-between gap-2 ${
                selected?.key === k.key ? 'bg-sky-500/15 text-sky-300' : 'hover:bg-white/[0.04]'
              }`}
            >
              <span className="font-mono text-[12px] truncate">{k.key}</span>
              <span className="text-[10px] font-mono uppercase px-1.5 py-0.5 rounded bg-amber-500/15 text-amber-400">
                {k.type}
              </span>
            </div>
          ))}
        </div>

        <div className="flex-1 flex flex-col p-4 gap-3 min-w-0">
          {selected ? (
            <>
              <div className="flex items-center justify-between">
                <div>
                  <div className="font-mono text-[13px] font-semibold">{selected.key}</div>
                  <div className="text-[11px] font-mono mt-0.5" style={{ color: 'var(--text-muted)' }}>
                    Type: {selected.type} · TTL: {selected.ttlSeconds === -1 ? 'Persistent' : `${selected.ttlSeconds}s`}
                    {selected.memoryBytes !== null && ` · Memory: ${selected.memoryBytes} B`}
                  </div>
                </div>
                <div className="flex items-center gap-2">
                  {selected.type === 'string' && (
                    <button onClick={handleSaveKey} className="lh-btn lh-btn-primary">
                      <Save size={12} /> Save Value
                    </button>
                  )}
                  <button onClick={() => handleDeleteKey(selected.key)} className="lh-btn lh-btn-danger">
                    <Trash2 size={12} /> Delete
                  </button>
                </div>
              </div>
              <textarea
                value={draftVal}
                onChange={(e) => setDraftVal(e.target.value)}
                className="lh-textarea flex-1 font-mono text-[12px]"
              />
            </>
          ) : (
            <div className="flex-1 flex items-center justify-center text-[12.5px]" style={{ color: 'var(--text-muted)' }}>
              Select a Redis key to inspect value, TTL, and memory footprint.
            </div>
          )}

          {cmdOutput && (
            <pre
              className="p-3 rounded-lg border font-mono text-[11.5px] max-h-[120px] overflow-auto"
              style={{ backgroundColor: 'var(--bg-canvas)', borderColor: 'var(--border-subtle)' }}
            >
              {cmdOutput}
            </pre>
          )}
        </div>
      </div>
    </div>
  );
}
