import { useState } from 'react';
import { KeyRound, Lock, ShieldCheck, Unlock, X } from 'lucide-react';
import { api } from '../lib/api';
import { useWorkspaceStore } from '../store/useWorkspaceStore';

export function VaultModal() {
  const { vaultModalOpen, setVaultModalOpen, vaultStatus, refreshVault, notify } = useWorkspaceStore();
  const [passphrase, setPassphrase] = useState('');
  const [newPassphrase, setNewPassphrase] = useState('');
  const [autoLock, setAutoLock] = useState(30);
  const [busy, setBusy] = useState(false);

  if (!vaultModalOpen || !vaultStatus) return null;

  const handleLock = async () => {
    setBusy(true);
    try {
      await api.lockVault();
      await refreshVault();
      notify('info', 'Vault locked. All 256-bit key material wiped from JVM memory.');
    } finally {
      setBusy(false);
    }
  };

  const handleUnlock = async () => {
    setBusy(true);
    try {
      await api.unlockVault(passphrase);
      await refreshVault();
      setPassphrase('');
      notify('success', 'Credential vault unlocked');
    } catch (e) {
      notify('error', e instanceof Error ? e.message : 'Failed to unlock vault');
    } finally {
      setBusy(false);
    }
  };

  const handleSetPassphrase = async () => {
    if (newPassphrase.length < 6) {
      notify('error', 'Master passphrase must be at least 6 characters');
      return;
    }
    setBusy(true);
    try {
      await api.setVaultPassphrase(newPassphrase, autoLock);
      await refreshVault();
      setNewPassphrase('');
      notify('success', 'Master passphrase activated & all secrets re-encrypted with Argon2id + AES-256-GCM');
    } catch (e) {
      notify('error', e instanceof Error ? e.message : 'Failed to set passphrase');
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/60 backdrop-blur-[3px] p-4">
      <div
        className="w-full max-w-[460px] rounded-xl border overflow-hidden lh-elevated animate-fade-in"
        style={{ borderColor: 'var(--border-strong)' }}
      >
        <div className="px-5 py-3.5 border-b flex items-center justify-between" style={{ borderColor: 'var(--border-subtle)' }}>
          <div className="flex items-center gap-2">
            <ShieldCheck size={16} className="text-emerald-400" />
            <h2 className="text-[14px] font-semibold">LinkHub Security Vault</h2>
          </div>
          <button onClick={() => setVaultModalOpen(false)} className="lh-btn !px-1.5">
            <X size={15} />
          </button>
        </div>

        <div className="p-5 space-y-4">
          <div
            className="p-3 rounded-lg border grid grid-cols-2 gap-2.5 text-[11.5px]"
            style={{ backgroundColor: 'var(--bg-surface)', borderColor: 'var(--border-subtle)' }}
          >
            <div>
              <div style={{ color: 'var(--text-muted)' }}>State</div>
              <div className={`font-semibold mt-0.5 ${vaultStatus.unlocked ? 'text-emerald-400' : 'text-red-400'}`}>
                {vaultStatus.unlocked ? 'Unlocked (In Memory)' : 'Locked (Keys Wiped)'}
              </div>
            </div>
            <div>
              <div style={{ color: 'var(--text-muted)' }}>Cipher Suite</div>
              <div className="font-mono mt-0.5">{vaultStatus.cipherSuite}</div>
            </div>
            <div>
              <div style={{ color: 'var(--text-muted)' }}>Key Derivation</div>
              <div className="font-mono mt-0.5">{vaultStatus.kdfAlgorithm} (64 MiB)</div>
            </div>
            <div>
              <div style={{ color: 'var(--text-muted)' }}>Auto-Lock</div>
              <div className="font-mono mt-0.5">{vaultStatus.autoLockMinutes} min idle</div>
            </div>
          </div>

          {!vaultStatus.unlocked ? (
            <div className="space-y-2.5">
              {vaultStatus.customPassphraseSet && (
                <input
                  type="password"
                  value={passphrase}
                  onChange={(e) => setPassphrase(e.target.value)}
                  placeholder="Enter Master Passphrase..."
                  className="lh-input font-mono"
                />
              )}
              <button onClick={handleUnlock} disabled={busy} className="lh-btn lh-btn-primary w-full !h-[34px]">
                <Unlock size={14} />
                Unlock Credential Vault
              </button>
            </div>
          ) : (
            <>
              <div className="space-y-2 pt-1 border-t" style={{ borderColor: 'var(--border-subtle)' }}>
                <div className="text-[12px] font-medium flex items-center gap-1.5">
                  <KeyRound size={13} className="text-sky-400" />
                  {vaultStatus.customPassphraseSet ? 'Rotate Master Passphrase' : 'Upgrade to Argon2id Master Passphrase'}
                </div>
                <p className="text-[11.5px]" style={{ color: 'var(--text-muted)' }}>
                  Atomically re-encrypts all stored DB passwords, SSH private keys, and API tokens under your passphrase.
                </p>
                <div className="flex gap-2">
                  <input
                    type="password"
                    value={newPassphrase}
                    onChange={(e) => setNewPassphrase(e.target.value)}
                    placeholder="New master passphrase (6+ chars)"
                    className="lh-input font-mono flex-1"
                  />
                  <input
                    type="number"
                    min={1}
                    max={240}
                    value={autoLock}
                    onChange={(e) => setAutoLock(Number(e.target.value))}
                    className="lh-input font-mono !w-[74px]"
                    title="Auto-lock idle minutes"
                  />
                </div>
                <button onClick={handleSetPassphrase} disabled={busy} className="lh-btn lh-btn-subtle w-full !h-[32px]">
                  Activate Master Passphrase
                </button>
              </div>

              <button onClick={handleLock} disabled={busy} className="lh-btn lh-btn-danger w-full !h-[32px]">
                <Lock size={13} />
                Lock Vault Immediately
              </button>
            </>
          )}
        </div>
      </div>
    </div>
  );
}
