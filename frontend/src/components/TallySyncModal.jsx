import React, { useState, useEffect } from 'react';
import { Link } from 'react-router-dom';
import api from '../services/api';
import { X, Download, UploadCloud, CheckCircle2, AlertTriangle, RefreshCw, ExternalLink, Info } from 'lucide-react';

export default function TallySyncModal({ isOpen, onClose, reconciliationId, onComplete }) {
  const [loading, setLoading] = useState(false);
  const [actionLoading, setActionLoading] = useState(false);
  const [companyName, setCompanyName] = useState('');
  const [bankLedgerName, setBankLedgerName] = useState('');
  const [tallyUrl, setTallyUrl] = useState('http://localhost:9000');
  const [drafts, setDrafts] = useState([]);
  const [selectedIds, setSelectedIds] = useState(new Set());
  const [ledgerSuggestions, setLedgerSuggestions] = useState([]);
  const [forceResync, setForceResync] = useState(false);
  const [error, setError] = useState('');
  const [pushResult, setPushResult] = useState(null);

  useEffect(() => {
    if (isOpen && reconciliationId) {
      loadPreview();
    }
  }, [isOpen, reconciliationId]);

  const loadPreview = async () => {
    setLoading(true);
    setError('');
    setPushResult(null);
    try {
      const res = await api.post(`/integrations/tally/reconciliations/${reconciliationId}/preview-vouchers`, {});
      const data = res.data || {};
      setCompanyName(data.companyName || '');
      setBankLedgerName(data.bankLedgerName || '');
      setTallyUrl(data.tallyUrl || 'http://localhost:9000');
      const list = data.drafts || [];
      setDrafts(list);
      // Pre-select rows not yet SYNCED
      const preSelected = new Set(
        list.filter(d => d.currentSyncStatus !== 'SYNCED').map(d => d.transactionId)
      );
      setSelectedIds(preSelected);

      // Opportunistically fetch Tally ledger suggestions for autocomplete (silent fail if offline)
      try {
        const ledgerRes = await api.post('/integrations/tally/ledgers', { companyName: data.companyName || '' });
        if (Array.isArray(ledgerRes.data)) {
          setLedgerSuggestions(ledgerRes.data);
        }
      } catch {
        setLedgerSuggestions([]);
      }
    } catch (err) {
      setError(err.response?.data?.message || err.message || 'Failed to build voucher preview.');
    } finally {
      setLoading(false);
    }
  };

  const toggleSelect = (txId) => {
    setSelectedIds(prev => {
      const next = new Set(prev);
      if (next.has(txId)) next.delete(txId);
      else next.add(txId);
      return next;
    });
  };

  const toggleSelectAll = () => {
    if (selectedIds.size === drafts.length) {
      setSelectedIds(new Set());
    } else {
      setSelectedIds(new Set(drafts.map(d => d.transactionId)));
    }
  };

  const updateDraftField = (txId, field, value) => {
    setDrafts(prev => prev.map(d => d.transactionId === txId ? { ...d, [field]: value } : d));
  };

  const selectedDrafts = drafts
    .filter(d => selectedIds.has(d.transactionId))
    .map(d => ({ ...d, bankLedgerName }));

  const handleDownloadXml = async () => {
    if (selectedDrafts.length === 0) {
      setError('Please select at least one transaction to export.');
      return;
    }
    if (!bankLedgerName.trim()) {
      setError('Please enter your exact Tally Bank Ledger Name.');
      return;
    }
    setError('');
    setActionLoading(true);
    try {
      const response = await api.post(
        `/integrations/tally/reconciliations/${reconciliationId}/export-xml`,
        {
          companyName: companyName.trim(),
          bankLedgerName: bankLedgerName.trim(),
          drafts: selectedDrafts
        },
        { responseType: 'blob' }
      );
      const url = window.URL.createObjectURL(new Blob([response.data], { type: 'application/xml' }));
      const link = document.createElement('a');
      link.href = url;
      link.setAttribute('download', `tally-vouchers-${reconciliationId}.xml`);
      document.body.appendChild(link);
      link.click();
      link.remove();
      window.URL.revokeObjectURL(url);
      setPushResult({
        status: 'SUCCESS',
        message: `Downloaded TallyPrime XML with ${selectedDrafts.length} voucher(s). Import it via TallyPrime → Import → Transactions.`,
        errors: []
      });
      if (onComplete) onComplete();
    } catch (err) {
      let msg = err.message;
      if (err.response?.data instanceof Blob) {
        try {
          const txt = await err.response.data.text();
          const parsed = JSON.parse(txt);
          msg = parsed.message || txt;
        } catch {
          // keep fallback
        }
      } else if (err.response?.data?.message) {
        msg = err.response.data.message;
      }
      setError(msg || 'Failed to generate Tally XML.');
    } finally {
      setActionLoading(false);
    }
  };

  const handlePushLive = async () => {
    if (selectedDrafts.length === 0) {
      setError('Please select at least one transaction to push.');
      return;
    }
    if (!bankLedgerName.trim()) {
      setError('Please enter your exact Tally Bank Ledger Name.');
      return;
    }
    setError('');
    setPushResult(null);
    setActionLoading(true);
    try {
      const res = await api.post(
        `/integrations/tally/reconciliations/${reconciliationId}/push-vouchers`,
        {
          companyName: companyName.trim(),
          bankLedgerName: bankLedgerName.trim(),
          force: forceResync,
          drafts: selectedDrafts
        }
      );
      setPushResult(res.data);
      if (onComplete) onComplete();
      // Refresh preview statuses
      const prevRes = await api.post(`/integrations/tally/reconciliations/${reconciliationId}/preview-vouchers`, {});
      if (prevRes.data?.drafts) {
        setDrafts(prevRes.data.drafts);
      }
    } catch (err) {
      setError(err.response?.data?.message || err.message || 'Failed to push vouchers to TallyPrime.');
    } finally {
      setActionLoading(false);
    }
  };

  if (!isOpen) return null;

  return (
    <div className="modal-overlay">
      <div
        className="modal-content gold-frame"
        style={{
          maxWidth: '1080px',
          width: '94%',
          maxHeight: '90vh',
          display: 'flex',
          flexDirection: 'column',
          background: '#0a1220',
          border: '1.5px solid rgba(200, 155, 60, 0.6)',
          backdropFilter: 'blur(20px)'
        }}
      >
        {/* Header */}
        <div className="modal-header" style={{ borderBottom: '1px solid rgba(200, 155, 60, 0.3)', padding: '1.15rem 1.5rem' }}>
          <div>
            <h3 style={{ color: '#f8fafc', fontWeight: 700, margin: 0, fontSize: '1.15rem' }}>
              TallyPrime Sync & XML Export — Dry-Run Preview
            </h3>
            <p style={{ color: '#94a3b8', fontSize: '0.8rem', margin: '0.25rem 0 0 0' }}>
              Review exact voucher entries before pushing to <strong style={{ color: 'var(--primary)' }}>{tallyUrl}</strong> or downloading XML.
            </p>
          </div>
          <button className="close-btn" onClick={onClose} title="Close">
            <X size={18} />
          </button>
        </div>

        {/* Body */}
        <div className="modal-body" style={{ padding: '1.25rem 1.5rem', overflowY: 'auto', flex: 1 }}>
          {/* Safety Banner */}
          <div style={{
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            flexWrap: 'wrap',
            gap: '0.75rem',
            padding: '0.75rem 1rem',
            marginBottom: '1.1rem',
            borderRadius: '10px',
            background: 'rgba(200, 155, 60, 0.1)',
            border: '1px solid rgba(200, 155, 60, 0.35)',
            fontSize: '0.8rem',
            color: '#fef08a'
          }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem' }}>
              <Info size={16} color="var(--primary)" style={{ flexShrink: 0 }} />
              <span>
                <strong>Safety Tip:</strong> Ensure your Tally company is backed up. Ledger names must match TallyPrime masters exactly (case-sensitive spelling).
              </span>
            </div>
            <Link to="/integrations" style={{ color: 'var(--primary)', fontWeight: 600, display: 'inline-flex', alignItems: 'center', gap: '0.3rem', textDecoration: 'none' }}>
              Configure Rules <ExternalLink size={13} />
            </Link>
          </div>

          {/* Company & Bank Ledger Inputs */}
          <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr auto', gap: '1rem', alignItems: 'end', marginBottom: '1rem' }}>
            <div className="form-group" style={{ marginBottom: 0 }}>
              <label style={{ fontSize: '0.78rem', color: '#94a3b8' }}>Tally Company Name *</label>
              <input
                type="text"
                value={companyName}
                onChange={(e) => setCompanyName(e.target.value)}
                placeholder="Exact company name open in TallyPrime"
                style={{ background: 'rgba(15, 26, 48, 0.85)', borderColor: 'rgba(200, 155, 60, 0.35)' }}
              />
            </div>
            <div className="form-group" style={{ marginBottom: 0 }}>
              <label style={{ fontSize: '0.78rem', color: '#94a3b8' }}>Tally Bank Ledger Name *</label>
              <input
                type="text"
                list="tally-bank-ledger-list"
                value={bankLedgerName}
                onChange={(e) => setBankLedgerName(e.target.value)}
                placeholder="e.g. HDFC Bank Current A/c"
                style={{ background: 'rgba(15, 26, 48, 0.85)', borderColor: 'rgba(200, 155, 60, 0.35)' }}
              />
              <datalist id="tally-bank-ledger-list">
                {ledgerSuggestions.filter(l => l.bankAccount).map((l, idx) => (
                  <option key={idx} value={l.name} />
                ))}
              </datalist>
            </div>
            <label style={{ display: 'flex', alignItems: 'center', gap: '0.45rem', fontSize: '0.8rem', color: '#cbd5e1', cursor: 'pointer', paddingBottom: '0.55rem' }}>
              <input
                type="checkbox"
                checked={forceResync}
                onChange={(e) => setForceResync(e.target.checked)}
              />
              Re-push synced
            </label>
          </div>

          <datalist id="tally-all-ledger-list">
            {ledgerSuggestions.map((l, idx) => (
              <option key={idx} value={l.name} />
            ))}
          </datalist>

          {error && (
            <div style={{ background: 'rgba(239, 68, 68, 0.14)', border: '1px solid rgba(239, 68, 68, 0.4)', color: '#fca5a5', padding: '0.75rem 1rem', borderRadius: '8px', marginBottom: '1rem', display: 'flex', alignItems: 'flex-start', gap: '0.5rem', fontSize: '0.82rem' }}>
              <AlertTriangle size={16} style={{ flexShrink: 0, marginTop: '2px' }} />
              <span>{error}</span>
            </div>
          )}

          {pushResult && (
            <div style={{
              background: pushResult.status === 'FAILED' ? 'rgba(239, 68, 68, 0.14)' : pushResult.status === 'PARTIAL' ? 'rgba(245, 158, 11, 0.14)' : 'rgba(34, 197, 94, 0.14)',
              border: `1px solid ${pushResult.status === 'FAILED' ? 'rgba(239, 68, 68, 0.4)' : pushResult.status === 'PARTIAL' ? 'rgba(245, 158, 11, 0.4)' : 'rgba(34, 197, 94, 0.4)'}`,
              color: pushResult.status === 'FAILED' ? '#fca5a5' : pushResult.status === 'PARTIAL' ? '#fde68a' : '#86efac',
              padding: '0.85rem 1rem',
              borderRadius: '8px',
              marginBottom: '1rem',
              fontSize: '0.82rem'
            }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem', fontWeight: 700 }}>
                {pushResult.status === 'SUCCESS' ? <CheckCircle2 size={16} /> : <AlertTriangle size={16} />}
                <span>{pushResult.message}</span>
              </div>
              {pushResult.errors && pushResult.errors.length > 0 && (
                <ul style={{ margin: '0.5rem 0 0 1.25rem', padding: 0, fontSize: '0.76rem' }}>
                  {pushResult.errors.slice(0, 8).map((e, i) => (
                    <li key={i}>{e}</li>
                  ))}
                </ul>
              )}
            </div>
          )}

          {loading ? (
            <div style={{ textAlign: 'center', padding: '3rem', color: 'var(--primary)' }}>
              <RefreshCw size={24} className="spinner" style={{ marginBottom: '0.5rem' }} />
              <div>Preparing Tally voucher preview...</div>
            </div>
          ) : drafts.length === 0 ? (
            <div style={{ textAlign: 'center', padding: '3rem', color: '#94a3b8', background: 'rgba(15, 26, 48, 0.5)', borderRadius: '10px', border: '1px dashed rgba(200, 155, 60, 0.25)' }}>
              <CheckCircle2 size={36} style={{ color: '#34d399', marginBottom: '0.6rem', opacity: 0.8 }} />
              <div style={{ color: '#f8fafc', fontWeight: 600 }}>No Unmatched Bank Transactions!</div>
              <div style={{ fontSize: '0.82rem', marginTop: '0.25rem' }}>
                All bank statement entries are already matched with your accounting books.
              </div>
            </div>
          ) : (
            <div className="table-container" style={{ margin: 0, border: '1px solid rgba(200, 155, 60, 0.25)', borderRadius: '10px', overflowX: 'auto' }}>
              <table>
                <thead>
                  <tr>
                    <th style={{ width: '36px' }}>
                      <input
                        type="checkbox"
                        checked={drafts.length > 0 && selectedIds.size === drafts.length}
                        onChange={toggleSelectAll}
                      />
                    </th>
                    <th>Date</th>
                    <th>Bank Narration</th>
                    <th>Amount (₹)</th>
                    <th>Voucher Type</th>
                    <th>Counterpart Ledger (Editable)</th>
                    <th>Rule / Sync</th>
                  </tr>
                </thead>
                <tbody>
                  {drafts.map((d) => (
                    <tr key={d.transactionId} style={{ opacity: selectedIds.has(d.transactionId) ? 1 : 0.6 }}>
                      <td>
                        <input
                          type="checkbox"
                          checked={selectedIds.has(d.transactionId)}
                          onChange={() => toggleSelect(d.transactionId)}
                        />
                      </td>
                      <td style={{ color: '#94a3b8', fontSize: '0.8rem', whiteSpace: 'nowrap' }}>{d.date}</td>
                      <td style={{ maxWidth: '220px', fontSize: '0.78rem', color: '#e2e8f0', whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }} title={d.narration}>
                        {d.narration}
                      </td>
                      <td style={{ whiteSpace: 'nowrap' }}>
                        <strong style={{ color: d.bankTransactionType === 'DEBIT' ? '#f87171' : '#34d399', fontSize: '0.82rem' }}>
                          {d.bankTransactionType === 'DEBIT' ? 'Dr ' : 'Cr '}₹{Number(d.amount || 0).toLocaleString()}
                        </strong>
                      </td>
                      <td>
                        <select
                          value={d.voucherType}
                          onChange={(e) => updateDraftField(d.transactionId, 'voucherType', e.target.value)}
                          style={{
                            background: 'rgba(15, 26, 48, 0.9)',
                            color: '#f8fafc',
                            border: '1px solid rgba(200, 155, 60, 0.35)',
                            borderRadius: '6px',
                            padding: '0.3rem 0.5rem',
                            fontSize: '0.78rem'
                          }}
                        >
                          <option value="Payment">Payment</option>
                          <option value="Receipt">Receipt</option>
                          <option value="Contra">Contra</option>
                        </select>
                      </td>
                      <td>
                        <input
                          type="text"
                          list="tally-all-ledger-list"
                          value={d.counterpartLedgerName}
                          onChange={(e) => updateDraftField(d.transactionId, 'counterpartLedgerName', e.target.value)}
                          style={{
                            background: 'rgba(15, 26, 48, 0.9)',
                            color: '#f8fafc',
                            border: '1px solid rgba(200, 155, 60, 0.35)',
                            borderRadius: '6px',
                            padding: '0.3rem 0.55rem',
                            fontSize: '0.78rem',
                            minWidth: '170px'
                          }}
                        />
                      </td>
                      <td style={{ fontSize: '0.72rem', whiteSpace: 'nowrap' }}>
                        <div style={{ color: '#94a3b8' }}>{d.matchedRule}</div>
                        {d.currentSyncStatus && (
                          <span style={{
                            display: 'inline-block',
                            marginTop: '0.2rem',
                            padding: '0.1rem 0.45rem',
                            borderRadius: '10px',
                            fontWeight: 700,
                            fontSize: '0.68rem',
                            background: d.currentSyncStatus === 'SYNCED' ? 'rgba(34, 197, 94, 0.15)' : d.currentSyncStatus === 'EXPORTED' ? 'rgba(56, 189, 248, 0.15)' : 'rgba(239, 68, 68, 0.15)',
                            color: d.currentSyncStatus === 'SYNCED' ? '#34d399' : d.currentSyncStatus === 'EXPORTED' ? '#38bdf8' : '#f87171',
                            border: `1px solid ${d.currentSyncStatus === 'SYNCED' ? 'rgba(34, 197, 94, 0.35)' : d.currentSyncStatus === 'EXPORTED' ? 'rgba(56, 189, 248, 0.35)' : 'rgba(239, 68, 68, 0.35)'}`
                          }}>
                            {d.currentSyncStatus}
                          </span>
                        )}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </div>

        {/* Footer */}
        <div style={{
          display: 'flex',
          justifyContent: 'space-between',
          alignItems: 'center',
          flexWrap: 'wrap',
          gap: '0.75rem',
          padding: '1rem 1.5rem',
          borderTop: '1px solid rgba(200, 155, 60, 0.25)',
          background: 'rgba(7, 13, 24, 0.6)'
        }}>
          <div style={{ fontSize: '0.82rem', color: '#94a3b8' }}>
            Selected: <strong style={{ color: 'var(--primary)' }}>{selectedDrafts.length}</strong> / {drafts.length} voucher(s)
          </div>
          <div style={{ display: 'flex', gap: '0.65rem' }}>
            <button type="button" className="btn btn-secondary" onClick={onClose} disabled={actionLoading}>
              Close
            </button>
            <button
              type="button"
              className="btn btn-secondary"
              style={{ borderColor: 'rgba(200, 155, 60, 0.5)', color: '#f8fafc' }}
              onClick={handleDownloadXml}
              disabled={actionLoading || selectedDrafts.length === 0}
            >
              <Download size={15} /> Download Tally XML
            </button>
            <button
              type="button"
              className="btn btn-primary"
              onClick={handlePushLive}
              disabled={actionLoading || selectedDrafts.length === 0}
            >
              <UploadCloud size={15} /> {actionLoading ? 'Processing...' : 'Push Live to TallyPrime'}
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}
