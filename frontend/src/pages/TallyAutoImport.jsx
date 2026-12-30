import React, { useState, useEffect, useMemo, useContext } from 'react';
import { Link } from 'react-router-dom';
import api from '../services/api';
import { AuthContext } from '../context/AuthContext';
import Navbar from '../components/Navbar';
import Sidebar from '../components/Sidebar';
import BridgeBackground from '../components/BridgeBackground';
import {
  Upload, UploadCloud, Download, RefreshCw, CheckCircle2,
  AlertTriangle, ExternalLink, Info, Wand2, Search, Zap, History, X
} from 'lucide-react';

export default function TallyAutoImport() {
  const { user } = useContext(AuthContext);
  const currentUserKey = user?.userId || user?.email || '';

  const [companyName, setCompanyName] = useState('');
  const [companies, setCompanies] = useState([]);
  const [companyLedgersMap, setCompanyLedgersMap] = useState({});
  const [bankLedgerName, setBankLedgerName] = useState('');
  const [tallyUrl, setTallyUrl] = useState('http://localhost:9000');
  const [ledgers, setLedgers] = useState([]);
  const [loadingLedgers, setLoadingLedgers] = useState(false);

  const [bankFile, setBankFile] = useState(null);
  const [pdfPassword, setPdfPassword] = useState('');
  const [bankFormat, setBankFormat] = useState('AUTO');
  const [parsing, setParsing] = useState(false);
  const [actionLoading, setActionLoading] = useState(false);

  const [fileName, setFileName] = useState('');
  const [drafts, setDrafts] = useState([]);
  const [selectedIds, setSelectedIds] = useState(new Set());
  const [rowStatus, setRowStatus] = useState({}); // txId -> { status, message }
  const [searchQuery, setSearchQuery] = useState('');
  const [bulkLedger, setBulkLedger] = useState('');
  const [bulkVoucherType, setBulkVoucherType] = useState('');

  const [error, setError] = useState('');
  const [result, setResult] = useState(null);

  const [activeSection, setActiveSection] = useState('REVIEW'); // REVIEW | PUSHED | HISTORY
  const [pushedEntries, setPushedEntries] = useState([]);
  const [historyJobs, setHistoryJobs] = useState([]);
  const [popupModal, setPopupModal] = useState({ isOpen: false, status: 'SUCCESS', title: '', message: '' });

  const loadHistory = () => {
    api.get('/integrations/tally/jobs')
      .then((res) => setHistoryJobs(res.data || []))
      .catch(() => {});
  };

  useEffect(() => {
    setCompanyName('');
    setCompanies([]);
    setCompanyLedgersMap({});
    setBankLedgerName('');
    setLedgers([]);
    setDrafts([]);
    setPushedEntries([]);
    setHistoryJobs([]);
    setSelectedIds(new Set());
    setRowStatus({});
    setResult(null);
    setError('');
    if (!currentUserKey) return;

    api.get('/integrations/tally/config')
      .then((res) => {
        const cfg = res.data?.config || res.data;
        if (cfg) {
          setCompanyName(cfg.companyName || '');
          setBankLedgerName(cfg.bankLedgerName || '');
          if (Array.isArray(cfg.cachedCompanies)) setCompanies(cfg.cachedCompanies);
          const map = {};
          if (Array.isArray(cfg.companyLedgersList)) {
            cfg.companyLedgersList.forEach(entry => {
              if (entry?.companyName) {
                map[entry.companyName.trim().toLowerCase()] = entry.ledgers || [];
              }
            });
          }
          setCompanyLedgersMap(map);
          const activeKey = (cfg.companyName || '').trim().toLowerCase();
          if (activeKey && map[activeKey]) {
            setLedgers(map[activeKey]);
          } else if (Array.isArray(cfg.cachedLedgers)) {
            setLedgers(cfg.cachedLedgers);
          }
          const host = (cfg.tallyHost || 'http://localhost').replace(/\/+$/, '');
          const port = cfg.tallyPort || 9000;
          const withoutScheme = host.includes('://') ? host.split('://')[1] : host;
          setTallyUrl(withoutScheme.includes(':') ? host : `${host}:${port}`);
        }
      })
      .catch(() => {});
    loadHistory();
  }, [currentUserKey]);

  const handleCompanyChange = async (newCompany) => {
    const trimmed = (newCompany || '').trim();
    const key = trimmed.toLowerCase();
    setCompanyName(trimmed);
    setBankLedgerName('');
    setError('');

    const cached = key ? (companyLedgersMap[key] || null) : null;
    if (cached) {
      setLedgers(cached);
      return;
    }
    setLedgers([]);
    if (!trimmed) return;
    setLoadingLedgers(true);
    try {
      const res = await api.post('/integrations/tally/ledgers', { companyName: trimmed });
      const list = res.data || [];
      setLedgers(list);
      setCompanyLedgersMap(prev => ({ ...prev, [key]: list }));
    } catch (err) {
      setError(err.response?.data?.message || `No ledgers available yet for '${trimmed}'.`);
    } finally {
      setLoadingLedgers(false);
    }
  };

  const handleFetchLedgers = async () => {
    setLoadingLedgers(true);
    setError('');
    try {
      const res = await api.post('/integrations/tally/ledgers', { companyName });
      setLedgers(res.data || []);
    } catch (err) {
      setError(err.response?.data?.message || 'Could not fetch ledgers from TallyPrime.');
    } finally {
      setLoadingLedgers(false);
    }
  };

  const handleParseStatement = async (e) => {
    e.preventDefault();
    if (!bankFile) {
      setError('Please select a Bank Statement file (.xlsx, .xls, .csv, or .pdf).');
      return;
    }
    setError('');
    setResult(null);
    setRowStatus({});
    setParsing(true);
    try {
      const fd = new FormData();
      fd.append('file', bankFile);
      fd.append('bankFormat', bankFormat);
      if (pdfPassword) fd.append('password', pdfPassword);
      if (companyName) fd.append('companyName', companyName.trim());
      if (bankLedgerName) fd.append('bankLedgerName', bankLedgerName.trim());

      const res = await api.post('/integrations/tally/direct/parse', fd);
      const data = res.data || {};
      const list = data.drafts || [];
      setFileName(data.fileName || bankFile.name);
      setDrafts(list);
      setSelectedIds(new Set(list.map(d => d.transactionId)));
      if (data.companyName && !companyName) setCompanyName(data.companyName);
      if (data.bankLedgerName && !bankLedgerName) setBankLedgerName(data.bankLedgerName);
      if (data.tallyUrl) setTallyUrl(data.tallyUrl);

      // Silently try loading Tally ledger suggestions for autocomplete
      api.post('/integrations/tally/ledgers', { companyName: data.companyName || companyName })
        .then(r => Array.isArray(r.data) && setLedgers(r.data))
        .catch(() => {});
    } catch (err) {
      setError(err.response?.data?.message || err.message || 'Failed to parse bank statement.');
    } finally {
      setParsing(false);
    }
  };

  const filteredDrafts = useMemo(() => {
    const q = searchQuery.toLowerCase().trim();
    if (!q) return drafts;
    return drafts.filter(d =>
      (d.narration || '').toLowerCase().includes(q) ||
      (d.counterpartLedgerName || '').toLowerCase().includes(q) ||
      (d.referenceNumber || '').toLowerCase().includes(q) ||
      String(d.amount || '').includes(q) ||
      (d.date || '').includes(q)
    );
  }, [drafts, searchQuery]);

  const toggleSelect = (txId) => {
    setSelectedIds(prev => {
      const next = new Set(prev);
      if (next.has(txId)) next.delete(txId);
      else next.add(txId);
      return next;
    });
  };

  const toggleSelectAllVisible = () => {
    const allVisibleSelected = filteredDrafts.length > 0 && filteredDrafts.every(d => selectedIds.has(d.transactionId));
    setSelectedIds(prev => {
      const next = new Set(prev);
      if (allVisibleSelected) {
        filteredDrafts.forEach(d => next.delete(d.transactionId));
      } else {
        filteredDrafts.forEach(d => next.add(d.transactionId));
      }
      return next;
    });
  };

  const updateDraftField = (txId, field, value) => {
    setDrafts(prev => prev.map(d => d.transactionId === txId ? { ...d, [field]: value } : d));
  };

  const handleBulkApply = () => {
    if (selectedIds.size === 0) return;
    if (!bulkLedger.trim() && !bulkVoucherType) return;
    setDrafts(prev => prev.map(d => {
      if (!selectedIds.has(d.transactionId)) return d;
      return {
        ...d,
        ...(bulkLedger.trim() ? { counterpartLedgerName: bulkLedger.trim(), matchedRule: 'Bulk Edit' } : {}),
        ...(bulkVoucherType ? { voucherType: bulkVoucherType } : {})
      };
    }));
  };

  const selectedDrafts = drafts
    .filter(d => selectedIds.has(d.transactionId))
    .map(d => ({ ...d, bankLedgerName: bankLedgerName.trim() }));

  const totals = useMemo(() => {
    let debit = 0;
    let credit = 0;
    for (const d of drafts) {
      if (d.bankTransactionType === 'DEBIT') debit += Number(d.amount || 0);
      else credit += Number(d.amount || 0);
    }
    return { debit, credit };
  }, [drafts]);

  const handleDownloadXml = async () => {
    if (selectedDrafts.length === 0) {
      setError('Please select at least one entry to export.');
      return;
    }
    if (!bankLedgerName.trim()) {
      setError('Please enter your exact Tally Bank Ledger Name first.');
      return;
    }
    setError('');
    setActionLoading(true);
    try {
      const response = await api.post(
        '/integrations/tally/direct/export-xml',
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
      link.setAttribute('download', `tally-bank-entries-${(fileName || 'statement').replace(/\.[^.]+$/, '')}.xml`);
      document.body.appendChild(link);
      link.click();
      link.remove();
      window.URL.revokeObjectURL(url);
      setResult({
        status: 'SUCCESS',
        message: `Downloaded TallyPrime XML with ${selectedDrafts.length} entry(ies). Import via TallyPrime → Import → Transactions.`,
        errors: []
      });
    } catch (err) {
      setError(err.response?.data?.message || err.message || 'Failed to generate Tally XML.');
    } finally {
      setActionLoading(false);
    }
  };

  const handlePushLive = async () => {
    if (selectedDrafts.length === 0) {
      setError('Please select at least one entry to push.');
      return;
    }
    if (!bankLedgerName.trim()) {
      setError('Please enter your exact Tally Bank Ledger Name first.');
      return;
    }
    setError('');
    setResult(null);
    setActionLoading(true);
    try {
      const res = await api.post('/integrations/tally/direct/push-vouchers', {
        companyName: companyName.trim(),
        bankLedgerName: bankLedgerName.trim(),
        drafts: selectedDrafts
      });
      setResult(res.data);
      const statusMap = {};
      (res.data?.results || []).forEach(r => {
        if (r.transactionId) {
          statusMap[r.transactionId] = { status: r.status, message: r.message };
        }
      });
      setRowStatus(prev => ({ ...prev, ...statusMap }));

      const pushStatus = res.data?.status;
      const nowStr = new Date().toLocaleString();
      if (pushStatus === 'QUEUED') {
        setPushedEntries(prev => [
          ...selectedDrafts.map(d => ({ ...d, pushStatus: 'QUEUED (Agent)', pushedAt: nowStr })),
          ...prev
        ]);
      } else {
        const syncedIds = new Set(
          (res.data?.results || []).filter(r => r.status === 'SYNCED').map(r => r.transactionId)
        );
        const newlyPushed = selectedDrafts
          .filter(d => syncedIds.has(d.transactionId))
          .map(d => ({ ...d, pushStatus: 'PUSHED', pushedAt: nowStr }));
        if (newlyPushed.length > 0) {
          setPushedEntries(prev => [...newlyPushed, ...prev]);
        }
      }

      loadHistory();
      setPopupModal({
        isOpen: true,
        status: pushStatus,
        title: pushStatus === 'QUEUED'
          ? 'Entries Queued for TallyPrime!'
          : pushStatus === 'SUCCESS'
            ? 'Entries Successfully Pushed to TallyPrime!'
            : pushStatus === 'PARTIAL'
              ? 'Partially Pushed to TallyPrime'
              : 'Push to TallyPrime Failed',
        message: res.data?.message || 'Push completed.'
      });

      // If queued for Desktop Sync Agent, poll until the agent reports the final TallyPrime result/error
      if (pushStatus === 'QUEUED' && res.data?.jobId) {
        const queuedJobId = res.data.jobId;
        let attempts = 0;
        const pollTimer = setInterval(async () => {
          attempts += 1;
          try {
            const jobsRes = await api.get('/integrations/tally/jobs');
            const list = jobsRes.data || [];
            setHistoryJobs(list);
            const matchedJob = list.find(j => j.id === queuedJobId);
            if (matchedJob && matchedJob.status !== 'QUEUED' && matchedJob.status !== 'IN_PROGRESS') {
              clearInterval(pollTimer);
              setResult({
                status: matchedJob.status,
                message: matchedJob.message,
                errors: matchedJob.errors || []
              });
              if (matchedJob.status === 'FAILED' || matchedJob.status === 'PARTIAL') {
                setError(matchedJob.errors?.[0] || matchedJob.message || 'TallyPrime reported an error.');
              }
              setPopupModal({
                isOpen: true,
                status: matchedJob.status,
                title: matchedJob.status === 'SUCCESS'
                  ? 'Desktop Agent Synced to TallyPrime!'
                  : matchedJob.status === 'PARTIAL'
                    ? 'Partially Synced to TallyPrime'
                    : 'TallyPrime Rejected Entries',
                message: matchedJob.errors?.[0] || matchedJob.message
              });
            }
          } catch {
            // ignore transient poll error
          }
          if (attempts >= 10) clearInterval(pollTimer);
        }, 3000);
      }
    } catch (err) {
      setError(err.response?.data?.message || err.message || 'Failed to push entries to TallyPrime.');
    } finally {
      setActionLoading(false);
    }
  };

  return (
    <div className="app-container" style={{ background: '#070d18', minHeight: '100vh', position: 'relative', overflowX: 'hidden' }}>
      <BridgeBackground />
      <Sidebar />
      <div className="main-content" style={{ position: 'relative', zIndex: 1 }}>
        <Navbar title="Bank Statement → TallyPrime Auto-Import" />

        <div className="content-body" style={{ maxWidth: '1280px' }}>
          {/* Header */}
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', flexWrap: 'wrap', gap: '1rem', marginBottom: '1.75rem' }}>
            <div>
              <span style={{ fontSize: '0.72rem', letterSpacing: '0.14em', textTransform: 'uppercase', color: 'var(--primary)', fontWeight: 600 }}>
                Zero-Manual Accounting Automation
              </span>
              <h1 style={{ fontSize: '1.85rem', fontWeight: 800, marginTop: '0.3rem', marginBottom: '0.4rem', color: '#f1f5f9', letterSpacing: '-0.02em' }}>
                Direct Bank Statement → TallyPrime
              </h1>
              <p style={{ color: 'rgba(148, 163, 184, 0.9)', fontSize: '0.9rem', margin: 0 }}>
                Sirf apna Bank Statement upload karein — koi reconciliation ki zaroorat nahi. Saari entries auto-map hokar seedha TallyPrime mein fill hongi.
              </p>
            </div>
            <Link to="/integrations" className="btn btn-secondary" style={{ borderColor: 'rgba(200, 155, 60, 0.4)', fontSize: '0.82rem' }}>
              <ExternalLink size={14} /> Tally Settings & Rules
            </Link>
          </div>

          {error && (
            <div style={{ background: 'rgba(239, 68, 68, 0.14)', border: '1px solid rgba(239, 68, 68, 0.4)', color: '#fca5a5', padding: '0.85rem 1rem', borderRadius: '10px', marginBottom: '1.25rem', display: 'flex', alignItems: 'flex-start', gap: '0.5rem', fontSize: '0.85rem' }}>
              <AlertTriangle size={17} style={{ flexShrink: 0, marginTop: '2px' }} />
              <span>{error}</span>
            </div>
          )}

          {result && (
            <div style={{
              background: result.status === 'FAILED' ? 'rgba(239, 68, 68, 0.14)' : result.status === 'PARTIAL' ? 'rgba(245, 158, 11, 0.14)' : 'rgba(34, 197, 94, 0.14)',
              border: `1px solid ${result.status === 'FAILED' ? 'rgba(239, 68, 68, 0.4)' : result.status === 'PARTIAL' ? 'rgba(245, 158, 11, 0.4)' : 'rgba(34, 197, 94, 0.4)'}`,
              color: result.status === 'FAILED' ? '#fca5a5' : result.status === 'PARTIAL' ? '#fde68a' : '#86efac',
              padding: '0.9rem 1.15rem',
              borderRadius: '10px',
              marginBottom: '1.25rem',
              fontSize: '0.85rem'
            }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem', fontWeight: 700 }}>
                {result.status === 'SUCCESS' ? <CheckCircle2 size={17} /> : <AlertTriangle size={17} />}
                <span>{result.message}</span>
              </div>
              {result.errors?.length > 0 && (
                <ul style={{ margin: '0.5rem 0 0 1.25rem', padding: 0, fontSize: '0.78rem' }}>
                  {result.errors.slice(0, 8).map((e, i) => <li key={i}>{e}</li>)}
                </ul>
              )}
            </div>
          )}

          {/* Step 1 & 2 Card */}
          <form onSubmit={handleParseStatement} className="card gold-frame" style={{ marginBottom: '1.5rem', background: 'rgba(15, 26, 48, 0.78)', backdropFilter: 'blur(16px)' }}>
            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: '1.5rem', alignItems: 'start' }}>
              {/* Left: Tally Target Details */}
              <div>
                <div style={{ display: 'flex', alignItems: 'center', gap: '0.6rem', marginBottom: '1rem' }}>
                  <span style={{ display: 'inline-flex', alignItems: 'center', justifyContent: 'center', width: '24px', height: '24px', borderRadius: '50%', background: 'rgba(200, 155, 60, 0.15)', color: 'var(--primary)', fontSize: '0.8rem', fontWeight: 700, border: '1px solid rgba(200, 155, 60, 0.4)' }}>
                    1
                  </span>
                  <h3 style={{ fontSize: '1.05rem', fontWeight: 700, color: '#f8fafc', margin: 0 }}>Tally Target Account</h3>
                </div>

                <div className="form-group">
                  <label style={{ fontSize: '0.78rem', color: '#94a3b8' }}>Select Tally Company / Firm</label>
                  {companies.length > 0 ? (
                    <select
                      value={companyName}
                      onChange={(e) => handleCompanyChange(e.target.value)}
                      style={{
                        width: '100%',
                        padding: '0.58rem 0.7rem',
                        fontSize: '0.86rem',
                        borderRadius: '8px',
                        background: 'rgba(7, 13, 24, 0.85)',
                        color: '#f8fafc',
                        border: '1px solid rgba(200, 155, 60, 0.4)'
                      }}
                    >
                      <option value="">-- Select Firm --</option>
                      {companies.map((c, i) => (
                        <option key={i} value={c}>{c}</option>
                      ))}
                      {companyName && !companies.some(c => c.toLowerCase() === companyName.trim().toLowerCase()) && (
                        <option value={companyName}>{companyName} (Not currently open)</option>
                      )}
                    </select>
                  ) : (
                    <input
                      type="text"
                      value={companyName}
                      onChange={(e) => setCompanyName(e.target.value)}
                      placeholder="e.g. Vijay Traders"
                    />
                  )}
                  {companyName && (
                    <div style={{ fontSize: '0.72rem', color: ledgers.length > 0 ? '#34d399' : '#94a3b8', marginTop: '0.25rem' }}>
                      {ledgers.length > 0 ? `✓ ${ledgers.length} ledger(s) loaded for '${companyName}'` : 'Click Fetch from Tally to load ledgers for this firm'}
                    </div>
                  )}
                </div>

                <div className="form-group" style={{ marginBottom: '0.5rem' }}>
                  <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '0.25rem' }}>
                    <label style={{ fontSize: '0.78rem', color: '#94a3b8', margin: 0 }}>Tally Bank Ledger Name *</label>
                    <button
                      type="button"
                      onClick={handleFetchLedgers}
                      disabled={loadingLedgers}
                      style={{ background: 'transparent', border: 'none', color: 'var(--primary)', fontSize: '0.75rem', fontWeight: 600, cursor: 'pointer', display: 'inline-flex', alignItems: 'center', gap: '0.25rem' }}
                    >
                      <RefreshCw size={12} className={loadingLedgers ? 'spinner' : ''} />
                      {loadingLedgers ? 'Loading...' : 'Fetch from Tally'}
                    </button>
                  </div>
                  <input
                    type="text"
                    list="direct-bank-ledgers"
                    value={bankLedgerName}
                    onChange={(e) => setBankLedgerName(e.target.value)}
                    placeholder="e.g. HDFC Bank Current A/c"
                    required
                  />
                  <datalist id="direct-bank-ledgers">
                    {ledgers.filter(l => l.bankAccount).map((l, i) => (
                      <option key={i} value={l.name} />
                    ))}
                  </datalist>
                </div>

                <div style={{ fontSize: '0.75rem', color: '#94a3b8', display: 'flex', alignItems: 'center', gap: '0.35rem' }}>
                  <Info size={13} color="var(--primary)" />
                  <span>Target server: <strong style={{ color: '#e2e8f0' }}>{tallyUrl}</strong> (or use XML Download offline)</span>
                </div>
              </div>

              {/* Right: Upload Bank Statement Only */}
              <div>
                <div style={{ display: 'flex', alignItems: 'center', gap: '0.6rem', marginBottom: '1rem' }}>
                  <span style={{ display: 'inline-flex', alignItems: 'center', justifyContent: 'center', width: '24px', height: '24px', borderRadius: '50%', background: 'rgba(200, 155, 60, 0.15)', color: 'var(--primary)', fontSize: '0.8rem', fontWeight: 700, border: '1px solid rgba(200, 155, 60, 0.4)' }}>
                    2
                  </span>
                  <h3 style={{ fontSize: '1.05rem', fontWeight: 700, color: '#f8fafc', margin: 0 }}>Upload Bank Statement</h3>
                </div>

                <div className="form-group" style={{ marginBottom: '0.75rem' }}>
                  <label style={{ fontSize: '0.75rem', color: '#94a3b8' }}>Select Bank Statement Format</label>
                  <select
                    value={bankFormat}
                    onChange={(e) => setBankFormat(e.target.value)}
                    style={{
                      width: '100%',
                      padding: '0.5rem 0.65rem',
                      fontSize: '0.82rem',
                      borderRadius: '8px',
                      background: 'rgba(7, 13, 24, 0.85)',
                      color: '#f8fafc',
                      border: '1px solid rgba(200, 155, 60, 0.4)'
                    }}
                  >
                    <option value="AUTO">Auto Detect Format</option>
                    <option value="ICICI">ICICI Bank</option>
                    <option value="HDFC">HDFC Bank</option>
                    <option value="OTHER">Other / Generic Bank</option>
                  </select>
                </div>

                <div style={{ border: '1.5px dashed rgba(200, 155, 60, 0.45)', borderRadius: '12px', padding: '1.5rem 1rem', textAlign: 'center', backgroundColor: 'rgba(7, 13, 24, 0.65)', marginBottom: '0.75rem' }}>
                  <Upload size={28} style={{ color: 'var(--primary)', marginBottom: '0.4rem' }} />
                  <div style={{ fontSize: '0.84rem', marginBottom: '0.55rem', color: '#e2e8f0' }}>
                    {bankFile ? <strong style={{ color: 'var(--primary)' }}>{bankFile.name}</strong> : 'PDF, Excel (.xlsx/.xls), or CSV Bank Statement'}
                  </div>
                  <input
                    type="file"
                    accept=".xlsx,.xls,.csv,.pdf"
                    onChange={(e) => e.target.files?.[0] && setBankFile(e.target.files[0])}
                    style={{ display: 'none' }}
                    id="direct-bank-file-input"
                  />
                  <label htmlFor="direct-bank-file-input" className="btn btn-secondary" style={{ cursor: 'pointer', padding: '0.4rem 0.9rem', fontSize: '0.8rem', borderColor: 'rgba(200, 155, 60, 0.4)' }}>
                    Select Bank Statement
                  </label>
                </div>

                {bankFile && bankFile.name.toLowerCase().endsWith('.pdf') && (
                  <div className="form-group" style={{ marginBottom: '0.75rem' }}>
                    <label style={{ fontSize: '0.75rem', color: '#94a3b8' }}>PDF Password (if protected)</label>
                    <input
                      type="password"
                      placeholder="Enter PDF password if locked"
                      value={pdfPassword}
                      onChange={(e) => setPdfPassword(e.target.value)}
                      style={{ padding: '0.45rem 0.65rem', fontSize: '0.82rem' }}
                    />
                  </div>
                )}

                <button type="submit" className="btn btn-primary" style={{ width: '100%', justifyContent: 'center', padding: '0.75rem', fontWeight: 700 }} disabled={parsing}>
                  <Zap size={17} /> {parsing ? 'Reading Statement Entries...' : 'Read Bank Statement Entries'}
                </button>
              </div>
            </div>
          </form>

          {/* Section Switcher Tabs: Review | Pushed Entries | Push History */}
          <div style={{ display: 'flex', gap: '0.65rem', marginBottom: '1.25rem', flexWrap: 'wrap' }}>
            <button
              type="button"
              className="btn"
              onClick={() => setActiveSection('REVIEW')}
              style={{
                backgroundColor: activeSection === 'REVIEW' ? 'var(--primary)' : 'rgba(15, 26, 48, 0.78)',
                color: activeSection === 'REVIEW' ? '#070d18' : '#cbd5e1',
                border: activeSection === 'REVIEW' ? '1px solid var(--primary)' : '1px solid rgba(200, 155, 60, 0.3)',
                fontWeight: activeSection === 'REVIEW' ? 700 : 500
              }}
            >
              <Zap size={15} /> Statement Entries ({drafts.length})
            </button>
            <button
              type="button"
              className="btn"
              onClick={() => setActiveSection('PUSHED')}
              style={{
                backgroundColor: activeSection === 'PUSHED' ? 'var(--primary)' : 'rgba(15, 26, 48, 0.78)',
                color: activeSection === 'PUSHED' ? '#070d18' : '#cbd5e1',
                border: activeSection === 'PUSHED' ? '1px solid var(--primary)' : '1px solid rgba(200, 155, 60, 0.3)',
                fontWeight: activeSection === 'PUSHED' ? 700 : 500
              }}
            >
              <CheckCircle2 size={15} /> Pushed Entries ({pushedEntries.length})
            </button>
            <button
              type="button"
              className="btn"
              onClick={() => { setActiveSection('HISTORY'); loadHistory(); }}
              style={{
                backgroundColor: activeSection === 'HISTORY' ? 'var(--primary)' : 'rgba(15, 26, 48, 0.78)',
                color: activeSection === 'HISTORY' ? '#070d18' : '#cbd5e1',
                border: activeSection === 'HISTORY' ? '1px solid var(--primary)' : '1px solid rgba(200, 155, 60, 0.3)',
                fontWeight: activeSection === 'HISTORY' ? 700 : 500
              }}
            >
              <History size={15} /> Push History ({historyJobs.length})
            </button>
          </div>

          {/* Step 3: Parsed Entries Preview & Push */}
          {activeSection === 'REVIEW' && drafts.length > 0 && (
            <>
              <datalist id="direct-all-ledgers">
                {ledgers.map((l, i) => <option key={i} value={l.name} />)}
              </datalist>

              {/* KPI Summary Row */}
              <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(200px, 1fr))', gap: '1rem', marginBottom: '1.25rem' }}>
                <div className="card gold-frame" style={{ background: 'rgba(15, 26, 48, 0.78)', padding: '1.1rem 1.25rem' }}>
                  <div className="stat-label">Total Parsed Entries</div>
                  <div className="stat-value" style={{ fontSize: '1.6rem', color: '#f8fafc' }}>{drafts.length}</div>
                  <div style={{ fontSize: '0.74rem', color: '#94a3b8' }}>{fileName}</div>
                </div>
                <div className="card gold-frame" style={{ background: 'rgba(239, 68, 68, 0.08)', padding: '1.1rem 1.25rem' }}>
                  <div className="stat-label" style={{ color: '#f87171' }}>Payments (Dr / Outflow)</div>
                  <div className="stat-value" style={{ fontSize: '1.6rem', color: '#f8fafc' }}>₹{totals.debit.toLocaleString()}</div>
                </div>
                <div className="card gold-frame" style={{ background: 'rgba(52, 211, 153, 0.08)', padding: '1.1rem 1.25rem' }}>
                  <div className="stat-label" style={{ color: '#34d399' }}>Receipts (Cr / Inflow)</div>
                  <div className="stat-value" style={{ fontSize: '1.6rem', color: '#f8fafc' }}>₹{totals.credit.toLocaleString()}</div>
                </div>
                <div className="card gold-frame" style={{ background: 'rgba(200, 155, 60, 0.1)', padding: '1.1rem 1.25rem' }}>
                  <div className="stat-label" style={{ color: 'var(--primary)' }}>Selected for Tally</div>
                  <div className="stat-value" style={{ fontSize: '1.6rem', color: 'var(--primary)' }}>{selectedDrafts.length}</div>
                </div>
              </div>

              {/* Bulk Edit & Search Toolbar */}
              <div className="card gold-frame" style={{ padding: '1rem 1.25rem', marginBottom: '1rem', background: 'rgba(15, 26, 48, 0.78)', display: 'flex', flexWrap: 'wrap', gap: '0.75rem', alignItems: 'center', justifyContent: 'space-between' }}>
                <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem', flex: '1 1 240px' }}>
                  <Search size={16} color="#94a3b8" />
                  <input
                    type="text"
                    placeholder="Filter narration, UTR, date, or amount..."
                    value={searchQuery}
                    onChange={(e) => setSearchQuery(e.target.value)}
                    style={{ width: '100%', padding: '0.45rem 0.65rem', fontSize: '0.82rem', background: 'rgba(7, 13, 24, 0.7)', border: '1px solid rgba(200, 155, 60, 0.3)', borderRadius: '6px', color: '#f8fafc' }}
                  />
                </div>

                <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem', flexWrap: 'wrap' }}>
                  <input
                    type="text"
                    list="direct-all-ledgers"
                    placeholder="Bulk Ledger Name"
                    value={bulkLedger}
                    onChange={(e) => setBulkLedger(e.target.value)}
                    style={{ padding: '0.42rem 0.65rem', fontSize: '0.8rem', background: 'rgba(7, 13, 24, 0.7)', border: '1px solid rgba(200, 155, 60, 0.3)', borderRadius: '6px', color: '#f8fafc', minWidth: '170px' }}
                  />
                  <select
                    value={bulkVoucherType}
                    onChange={(e) => setBulkVoucherType(e.target.value)}
                    style={{ padding: '0.42rem 0.55rem', fontSize: '0.8rem', background: 'rgba(7, 13, 24, 0.7)', border: '1px solid rgba(200, 155, 60, 0.3)', borderRadius: '6px', color: '#f8fafc' }}
                  >
                    <option value="">Keep Voucher Type</option>
                    <option value="Payment">Payment</option>
                    <option value="Receipt">Receipt</option>
                    <option value="Contra">Contra</option>
                  </select>
                  <button type="button" className="btn btn-secondary" style={{ padding: '0.42rem 0.75rem', fontSize: '0.78rem', borderColor: 'rgba(200, 155, 60, 0.45)' }} onClick={handleBulkApply}>
                    <Wand2 size={14} /> Apply to Selected ({selectedIds.size})
                  </button>
                </div>
              </div>

              {/* Entries Table */}
              <div className="card gold-frame" style={{ padding: 0, background: 'rgba(15, 26, 48, 0.78)', overflow: 'hidden', marginBottom: '1.25rem' }}>
                <div style={{ padding: '1rem 1.25rem', borderBottom: '1px solid rgba(200, 155, 60, 0.25)', display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: '0.75rem' }}>
                  <h3 style={{ fontSize: '1rem', fontWeight: 700, color: '#f8fafc', margin: 0 }}>
                    Step 3 — Review & Edit Vouchers ({filteredDrafts.length} shown)
                  </h3>
                  <div style={{ display: 'flex', gap: '0.65rem' }}>
                    <button
                      type="button"
                      className="btn btn-secondary"
                      style={{ borderColor: 'rgba(200, 155, 60, 0.5)', color: '#f8fafc', fontSize: '0.82rem' }}
                      onClick={handleDownloadXml}
                      disabled={actionLoading || selectedDrafts.length === 0}
                    >
                      <Download size={15} /> Download Tally XML
                    </button>
                    <button
                      type="button"
                      className="btn btn-primary"
                      style={{ fontSize: '0.82rem' }}
                      onClick={handlePushLive}
                      disabled={actionLoading || selectedDrafts.length === 0}
                    >
                      <UploadCloud size={15} /> {actionLoading ? 'Pushing to Tally...' : `Push ${selectedDrafts.length} Entries to TallyPrime`}
                    </button>
                  </div>
                </div>

                <div className="table-container" style={{ margin: 0, border: 'none', maxHeight: '520px', overflowY: 'auto' }}>
                  <table>
                    <thead>
                      <tr>
                        <th style={{ width: '36px' }}>
                          <input
                            type="checkbox"
                            checked={filteredDrafts.length > 0 && filteredDrafts.every(d => selectedIds.has(d.transactionId))}
                            onChange={toggleSelectAllVisible}
                          />
                        </th>
                        <th>Date</th>
                        <th>Narration</th>
                        <th>Amount (₹)</th>
                        <th>Voucher Type</th>
                        <th>Tally Ledger (Editable)</th>
                        <th>Mapping / Status</th>
                      </tr>
                    </thead>
                    <tbody>
                      {filteredDrafts.map((d) => {
                        const st = rowStatus[d.transactionId];
                        return (
                          <tr key={d.transactionId} style={{ opacity: selectedIds.has(d.transactionId) ? 1 : 0.55 }}>
                            <td>
                              <input
                                type="checkbox"
                                checked={selectedIds.has(d.transactionId)}
                                onChange={() => toggleSelect(d.transactionId)}
                              />
                            </td>
                            <td style={{ color: '#94a3b8', fontSize: '0.8rem', whiteSpace: 'nowrap' }}>{d.date}</td>
                            <td style={{ minWidth: '240px', maxWidth: '380px', fontSize: '0.8rem', color: '#e2e8f0', whiteSpace: 'normal', wordBreak: 'break-word', lineHeight: '1.35' }} title={d.narration}>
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
                                style={{ background: 'rgba(7, 13, 24, 0.85)', color: '#f8fafc', border: '1px solid rgba(200, 155, 60, 0.35)', borderRadius: '6px', padding: '0.3rem 0.5rem', fontSize: '0.78rem' }}
                              >
                                <option value="Payment">Payment</option>
                                <option value="Receipt">Receipt</option>
                                <option value="Contra">Contra</option>
                              </select>
                            </td>
                            <td>
                              <input
                                type="text"
                                list="direct-all-ledgers"
                                value={d.counterpartLedgerName}
                                onChange={(e) => updateDraftField(d.transactionId, 'counterpartLedgerName', e.target.value)}
                                style={{ background: 'rgba(7, 13, 24, 0.85)', color: '#f8fafc', border: '1px solid rgba(200, 155, 60, 0.35)', borderRadius: '6px', padding: '0.3rem 0.55rem', fontSize: '0.78rem', minWidth: '185px' }}
                              />
                            </td>
                            <td style={{ fontSize: '0.72rem', whiteSpace: 'nowrap' }}>
                              <div style={{ color: '#94a3b8' }}>{d.matchedRule}</div>
                              {st && (
                                <span
                                  title={st.message}
                                  style={{
                                    display: 'inline-block',
                                    marginTop: '0.2rem',
                                    padding: '0.1rem 0.45rem',
                                    borderRadius: '10px',
                                    fontWeight: 700,
                                    fontSize: '0.68rem',
                                    background: st.status === 'SYNCED' ? 'rgba(34, 197, 94, 0.15)' : 'rgba(239, 68, 68, 0.15)',
                                    color: st.status === 'SYNCED' ? '#34d399' : '#f87171',
                                    border: `1px solid ${st.status === 'SYNCED' ? 'rgba(34, 197, 94, 0.35)' : 'rgba(239, 68, 68, 0.35)'}`
                                  }}
                                >
                                  {st.status}
                                </span>
                              )}
                            </td>
                          </tr>
                        );
                      })}
                    </tbody>
                  </table>
                </div>
              </div>
            </>
          )}

          {/* Pushed Entries Section */}
          {activeSection === 'PUSHED' && (
            <div className="card gold-frame" style={{ padding: 0, background: 'rgba(15, 26, 48, 0.78)', overflow: 'hidden', marginBottom: '1.25rem' }}>
              <div style={{ padding: '1rem 1.25rem', borderBottom: '1px solid rgba(200, 155, 60, 0.25)', display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                <h3 style={{ fontSize: '1rem', fontWeight: 700, color: '#f8fafc', margin: 0 }}>
                  Pushed Entries to TallyPrime ({pushedEntries.length})
                </h3>
              </div>
              {pushedEntries.length === 0 ? (
                <div style={{ textAlign: 'center', padding: '3rem', color: '#94a3b8', fontSize: '0.88rem' }}>
                  Abhi tak koi entry push nahi hui hai. Statement upload karke <strong>Push Entries to TallyPrime</strong> dabayein.
                </div>
              ) : (
                <div className="table-container" style={{ margin: 0, border: 'none' }}>
                  <table>
                    <thead>
                      <tr>
                        <th>Date</th>
                        <th>Narration</th>
                        <th>Amount (₹)</th>
                        <th>Voucher Type</th>
                        <th>Tally Ledger</th>
                        <th>Status</th>
                        <th>Pushed Time</th>
                      </tr>
                    </thead>
                    <tbody>
                      {pushedEntries.map((p, idx) => (
                        <tr key={`${p.transactionId}-${idx}`}>
                          <td style={{ color: '#94a3b8', fontSize: '0.8rem', whiteSpace: 'nowrap' }}>{p.date}</td>
                          <td style={{ minWidth: '240px', maxWidth: '380px', fontSize: '0.8rem', color: '#e2e8f0', whiteSpace: 'normal', wordBreak: 'break-word', lineHeight: '1.35' }} title={p.narration}>{p.narration}</td>
                          <td style={{ whiteSpace: 'nowrap' }}>
                            <strong style={{ color: p.bankTransactionType === 'DEBIT' ? '#f87171' : '#34d399', fontSize: '0.82rem' }}>
                              {p.bankTransactionType === 'DEBIT' ? 'Dr ' : 'Cr '}₹{Number(p.amount || 0).toLocaleString()}
                            </strong>
                          </td>
                          <td><span className="badge badge-matched">{p.voucherType}</span></td>
                          <td style={{ color: '#f8fafc', fontSize: '0.82rem' }}>{p.counterpartLedgerName}</td>
                          <td><span className="badge badge-matched">{p.pushStatus}</span></td>
                          <td style={{ color: '#94a3b8', fontSize: '0.78rem', whiteSpace: 'nowrap' }}>{p.pushedAt}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </div>
          )}

          {/* Push History Section */}
          {activeSection === 'HISTORY' && (
            <div className="card gold-frame" style={{ padding: 0, background: 'rgba(15, 26, 48, 0.78)', overflow: 'hidden', marginBottom: '1.25rem' }}>
              <div style={{ padding: '1rem 1.25rem', borderBottom: '1px solid rgba(200, 155, 60, 0.25)', display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                <h3 style={{ fontSize: '1rem', fontWeight: 700, color: '#f8fafc', margin: 0 }}>
                  Tally Push & Export History ({historyJobs.length})
                </h3>
                <button type="button" className="btn btn-secondary" style={{ padding: '0.35rem 0.7rem', fontSize: '0.78rem' }} onClick={loadHistory}>
                  <RefreshCw size={13} /> Refresh
                </button>
              </div>
              {historyJobs.length === 0 ? (
                <div style={{ textAlign: 'center', padding: '3rem', color: '#94a3b8', fontSize: '0.88rem' }}>
                  No Tally push history found yet.
                </div>
              ) : (
                <div className="table-container" style={{ margin: 0, border: 'none' }}>
                  <table>
                    <thead>
                      <tr>
                        <th>Date & Time</th>
                        <th>Action</th>
                        <th>Status</th>
                        <th>Total</th>
                        <th>Created</th>
                        <th>Summary</th>
                      </tr>
                    </thead>
                    <tbody>
                      {historyJobs.map((j) => (
                        <tr key={j.id}>
                          <td style={{ color: '#94a3b8', fontSize: '0.8rem', whiteSpace: 'nowrap' }}>
                            {j.createdAt ? new Date(j.createdAt).toLocaleString() : '-'}
                          </td>
                          <td style={{ color: '#f8fafc', fontSize: '0.82rem', fontWeight: 600 }}>{j.jobType}</td>
                          <td>
                            <span className={`badge ${j.status === 'SUCCESS' || j.status === 'QUEUED' ? 'badge-matched' : j.status === 'PARTIAL' ? 'badge-possible' : 'badge-unmatched'}`}>
                              {j.status}
                            </span>
                          </td>
                          <td style={{ color: '#cbd5e1', fontSize: '0.82rem' }}>{j.totalCount}</td>
                          <td style={{ color: '#34d399', fontSize: '0.82rem', fontWeight: 700 }}>{j.createdCount}</td>
                          <td style={{ color: '#cbd5e1', fontSize: '0.8rem' }}>
                            <div>{j.message}</div>
                            {j.errors && j.errors.length > 0 && (
                              <div style={{ color: '#f87171', fontSize: '0.75rem', marginTop: '0.25rem' }}>
                                {j.errors.map((errMsg, idx) => (
                                  <div key={idx}>• {errMsg}</div>
                                ))}
                              </div>
                            )}
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </div>
          )}
        </div>
      </div>

      {/* Push Result Pop-up Modal */}
      {popupModal.isOpen && (
        <div className="modal-overlay">
          <div className="modal-content gold-frame" style={{ maxWidth: '460px', width: '92%', background: '#0a1220', border: '1.5px solid rgba(200, 155, 60, 0.6)', textAlign: 'center', padding: '1.75rem' }}>
            <div style={{ display: 'flex', justifyContent: 'flex-end', marginBottom: '-0.5rem' }}>
              <button className="close-btn" onClick={() => setPopupModal({ ...popupModal, isOpen: false })}>
                <X size={18} />
              </button>
            </div>
            <div style={{ marginBottom: '0.85rem' }}>
              {popupModal.status === 'FAILED'
                ? <AlertTriangle size={44} color="#f87171" />
                : <CheckCircle2 size={44} color="#34d399" />}
            </div>
            <h3 style={{ color: '#f8fafc', fontSize: '1.15rem', fontWeight: 700, margin: '0 0 0.5rem 0' }}>
              {popupModal.title}
            </h3>
            <p style={{ color: '#cbd5e1', fontSize: '0.88rem', lineHeight: 1.5, marginBottom: '1.35rem' }}>
              {popupModal.message}
            </p>
            <div style={{ display: 'flex', gap: '0.65rem', justifyContent: 'center' }}>
              <button
                type="button"
                className="btn btn-secondary"
                onClick={() => { setPopupModal({ ...popupModal, isOpen: false }); setActiveSection('PUSHED'); }}
              >
                View Pushed Entries
              </button>
              <button
                type="button"
                className="btn btn-primary"
                onClick={() => setPopupModal({ ...popupModal, isOpen: false })}
              >
                OK
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
