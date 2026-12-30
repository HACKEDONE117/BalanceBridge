import React, { useState, useEffect, useContext } from 'react';
import api from '../services/api';
import { AuthContext } from '../context/AuthContext';
import Navbar from '../components/Navbar';
import Sidebar from '../components/Sidebar';
import BridgeBackground from '../components/BridgeBackground';
import {
  Plug, CheckCircle2, AlertTriangle, RefreshCw, Save,
  Plus, Trash2, History, Layers, Info, Copy, KeyRound, MonitorSmartphone
} from 'lucide-react';

export default function Integrations() {
  const { user } = useContext(AuthContext);
  const currentUserKey = user?.userId || user?.email || '';

  const [config, setConfig] = useState({
    tallyHost: 'http://localhost',
    tallyPort: 9000,
    companyName: '',
    bankLedgerName: '',
    defaultExpenseLedger: 'Bank Charges',
    defaultIncomeLedger: 'Bank Interest Received',
    defaultSuspenseLedger: 'Suspense A/c',
    enabled: true
  });

  const [testResult, setTestResult] = useState(null);
  const [companies, setCompanies] = useState([]);
  const [companyLedgersMap, setCompanyLedgersMap] = useState({});
  const [ledgers, setLedgers] = useState([]);
  const [rules, setRules] = useState([]);
  const [jobs, setJobs] = useState([]);

  const [newRule, setNewRule] = useState({ keyword: '', ledgerName: '', voucherType: 'AUTO' });
  const [agentOnline, setAgentOnline] = useState(false);
  const [saving, setSaving] = useState(false);
  const [testing, setTesting] = useState(false);
  const [loadingLedgers, setLoadingLedgers] = useState(false);
  const [notice, setNotice] = useState('');
  const [error, setError] = useState('');

  useEffect(() => {
    // Reset account-specific state before fetching so previous account data never flashes
    setConfig({
      tallyHost: 'http://localhost',
      tallyPort: 9000,
      companyName: '',
      bankLedgerName: '',
      defaultExpenseLedger: 'Bank Charges',
      defaultIncomeLedger: 'Bank Interest Received',
      defaultSuspenseLedger: 'Suspense A/c',
      enabled: true
    });
    setCompanies([]);
    setCompanyLedgersMap({});
    setLedgers([]);
    setRules([]);
    setJobs([]);
    setAgentOnline(false);
    setTestResult(null);
    setNotice('');
    setError('');
    if (currentUserKey) {
      loadAll();
    }
  }, [currentUserKey]);

  const loadAll = async () => {
    try {
      const [cfgRes, rulesRes, jobsRes] = await Promise.all([
        api.get('/integrations/tally/config'),
        api.get('/integrations/tally/rules'),
        api.get('/integrations/tally/jobs')
      ]);
      const cfg = cfgRes.data?.config || cfgRes.data;
      if (cfg) {
        setConfig(prev => ({ ...prev, ...cfg }));
        const map = {};
        if (Array.isArray(cfg.companyLedgersList)) {
          cfg.companyLedgersList.forEach(entry => {
            if (entry?.companyName) {
              map[entry.companyName.trim().toLowerCase()] = entry.ledgers || [];
            }
          });
        }
        setCompanyLedgersMap(map);
        if (Array.isArray(cfg.cachedCompanies)) setCompanies(cfg.cachedCompanies);
        const activeKey = (cfg.companyName || '').trim().toLowerCase();
        if (activeKey && map[activeKey]) {
          setLedgers(map[activeKey]);
        } else if (Array.isArray(cfg.cachedLedgers)) {
          setLedgers(cfg.cachedLedgers);
        }
      }
      setAgentOnline(Boolean(cfgRes.data?.agentOnline));
      setRules(rulesRes.data || []);
      setJobs(jobsRes.data || []);
    } catch (err) {
      setError('Failed to load TallyPrime integration settings.');
    }
  };

  const handleSaveConfig = async (e) => {
    e.preventDefault();
    setSaving(true);
    setNotice('');
    setError('');
    try {
      const res = await api.put('/integrations/tally/config', {
        tallyHost: config.tallyHost,
        tallyPort: Number(config.tallyPort) || 9000,
        companyName: config.companyName,
        bankLedgerName: config.bankLedgerName,
        defaultExpenseLedger: config.defaultExpenseLedger,
        defaultIncomeLedger: config.defaultIncomeLedger,
        defaultSuspenseLedger: config.defaultSuspenseLedger,
        enabled: config.enabled
      });
      setConfig(prev => ({ ...prev, ...res.data }));
      setNotice('TallyPrime settings saved successfully.');
    } catch (err) {
      setError(err.response?.data?.message || 'Failed to save configuration.');
    } finally {
      setSaving(false);
    }
  };

  const handleTestConnection = async () => {
    setTesting(true);
    setError('');
    setNotice('');
    try {
      const res = await api.post('/integrations/tally/test', {
        tallyHost: config.tallyHost,
        tallyPort: Number(config.tallyPort) || 9000
      });
      setTestResult(res.data);
      if (Array.isArray(res.data?.companies)) {
        setCompanies(res.data.companies);
        if (!config.companyName && res.data.companies.length === 1) {
          setConfig(prev => ({ ...prev, companyName: res.data.companies[0] }));
        }
      }
      const jobsRes = await api.get('/integrations/tally/jobs');
      setJobs(jobsRes.data || []);
    } catch (err) {
      setTestResult({ connected: false, message: err.response?.data?.message || err.message });
    } finally {
      setTesting(false);
    }
  };

  const handleCompanySelectChange = async (newCompany) => {
    const trimmed = (newCompany || '').trim();
    const key = trimmed.toLowerCase();
    const cachedForCompany = key ? (companyLedgersMap[key] || null) : null;

    setError('');
    setNotice('');
    setConfig(prev => ({
      ...prev,
      companyName: trimmed,
      // Reset bank ledger if switching firms so wrong firm's bank ledger is never kept
      bankLedgerName: '',
      cachedLedgersCompany: cachedForCompany ? trimmed : ''
    }));

    if (cachedForCompany) {
      setLedgers(cachedForCompany);
      const bankCount = cachedForCompany.filter(l => l.bankAccount).length;
      setNotice(`Switched to '${trimmed}' — loaded ${cachedForCompany.length} ledger(s) (${bankCount} bank account(s)).`);
      return;
    }

    // Not cached yet -> clear old ledgers immediately and ask backend/Tally for the selected firm
    setLedgers([]);
    if (!trimmed) return;
    setLoadingLedgers(true);
    try {
      const res = await api.post('/integrations/tally/ledgers', {
        tallyHost: config.tallyHost,
        tallyPort: Number(config.tallyPort) || 9000,
        companyName: trimmed
      });
      const list = res.data || [];
      setLedgers(list);
      setCompanyLedgersMap(prev => ({ ...prev, [key]: list }));
      setConfig(prev => ({ ...prev, cachedLedgersCompany: trimmed }));
      const bankCount = list.filter(l => l.bankAccount).length;
      setNotice(`Loaded ${list.length} ledger(s) for '${trimmed}' (${bankCount} bank account(s)).`);
    } catch (err) {
      setError(err.response?.data?.message || `No ledgers synced yet for '${trimmed}'.`);
    } finally {
      setLoadingLedgers(false);
    }
  };

  const handleFetchLedgers = async () => {
    setLoadingLedgers(true);
    setError('');
    setNotice('');
    try {
      // Save target company first so Desktop Sync Agent knows which firm to fetch
      if (config.companyName && config.companyName.trim()) {
        await api.put('/integrations/tally/config', {
          tallyHost: config.tallyHost,
          tallyPort: Number(config.tallyPort) || 9000,
          companyName: config.companyName.trim(),
          bankLedgerName: config.bankLedgerName,
          defaultExpenseLedger: config.defaultExpenseLedger,
          defaultIncomeLedger: config.defaultIncomeLedger,
          defaultSuspenseLedger: config.defaultSuspenseLedger,
          enabled: config.enabled
        });
      }
      const res = await api.post('/integrations/tally/ledgers', {
        tallyHost: config.tallyHost,
        tallyPort: Number(config.tallyPort) || 9000,
        companyName: config.companyName
      });
      const list = res.data || [];
      setLedgers(list);
      const key = (config.companyName || '').trim().toLowerCase();
      if (key) {
        setCompanyLedgersMap(prev => ({ ...prev, [key]: list }));
      }
      setConfig(prev => ({ ...prev, cachedLedgersCompany: config.companyName.trim() }));
      const bankCount = list.filter(l => l.bankAccount).length;
      setNotice(`Loaded ${list.length} ledger(s) for '${config.companyName || 'default company'}' (${bankCount} bank account(s)).`);
    } catch (err) {
      setError(err.response?.data?.message || 'Failed to load ledgers from TallyPrime.');
    } finally {
      setLoadingLedgers(false);
    }
  };

  const handleAddRule = async (e) => {
    e.preventDefault();
    if (!newRule.keyword.trim() || !newRule.ledgerName.trim()) return;
    setError('');
    try {
      const res = await api.post('/integrations/tally/rules', newRule);
      setRules(prev => [res.data, ...prev]);
      setNewRule({ keyword: '', ledgerName: '', voucherType: 'AUTO' });
      setNotice('Auto-mapping rule added.');
    } catch (err) {
      setError(err.response?.data?.message || 'Failed to add mapping rule.');
    }
  };

  const handleDeleteRule = async (ruleId) => {
    try {
      await api.delete(`/integrations/tally/rules/${ruleId}`);
      setRules(prev => prev.filter(r => r.id !== ruleId));
    } catch (err) {
      setError('Failed to delete rule.');
    }
  };

  const handleRegenerateToken = async () => {
    setError('');
    try {
      const res = await api.post('/integrations/tally/agent-token/regenerate');
      setConfig(prev => ({ ...prev, agentToken: res.data.agentToken }));
      setNotice('New Desktop Sync Agent Pairing Token generated.');
    } catch {
      setError('Failed to regenerate pairing token.');
    }
  };

  const handleCopyToken = () => {
    if (!config.agentToken) return;
    navigator.clipboard?.writeText(config.agentToken);
    setNotice('Pairing Token copied to clipboard.');
  };

  return (
    <div className="app-container" style={{ background: '#070d18', minHeight: '100vh', position: 'relative', overflowX: 'hidden' }}>
      <BridgeBackground />
      <Sidebar />
      <div className="main-content" style={{ position: 'relative', zIndex: 1 }}>
        <Navbar title="TallyPrime Automation & Integrations" />

        <div className="content-body" style={{ maxWidth: '1200px' }}>
          <div style={{ marginBottom: '2rem' }}>
            <span style={{ fontSize: '0.72rem', letterSpacing: '0.14em', textTransform: 'uppercase', color: 'var(--primary)', fontWeight: 600 }}>
              ERP Connectors
            </span>
            <h1 style={{ fontSize: '1.85rem', fontWeight: 800, marginTop: '0.3rem', marginBottom: '0.4rem', color: '#f1f5f9', letterSpacing: '-0.02em' }}>
              TallyPrime Bank Automation
            </h1>
            <p style={{ color: 'rgba(148, 163, 184, 0.9)', fontSize: '0.9rem' }}>
              Pull bank ledger vouchers directly from TallyPrime (Port 9000), auto-map unmatched transactions, and push entries live or export ready-to-import XML.
            </p>
          </div>

          {/* Setup Guide Banner */}
          <div className="gold-frame" style={{ background: 'rgba(200, 155, 60, 0.08)', border: '1px solid rgba(200, 155, 60, 0.35)', borderRadius: '12px', padding: '1rem 1.25rem', marginBottom: '1.5rem', display: 'flex', gap: '0.75rem', alignItems: 'flex-start' }}>
            <Info size={18} color="var(--primary)" style={{ flexShrink: 0, marginTop: '2px' }} />
            <div style={{ fontSize: '0.84rem', color: '#e2e8f0', lineHeight: 1.55 }}>
              <strong style={{ color: 'var(--primary)' }}>One-time TallyPrime Setup:</strong>{' '}
              Open TallyPrime → press <strong>F1 (Help)</strong> → <strong>Settings</strong> → <strong>Connectivity</strong> → Enable <strong>HTTP Server</strong> (Port <strong>9000</strong>) and keep your Company open.
              If you run BalanceBridge on the cloud without direct access to Port 9000, you can still use <strong>Download Tally XML</strong> in any reconciliation session for 1-click offline import.
            </div>
          </div>

          {notice && (
            <div style={{ background: 'rgba(34, 197, 94, 0.14)', border: '1px solid rgba(34, 197, 94, 0.4)', color: '#86efac', padding: '0.85rem 1rem', borderRadius: '10px', marginBottom: '1.25rem', display: 'flex', alignItems: 'center', gap: '0.5rem', fontSize: '0.85rem' }}>
              <CheckCircle2 size={16} />
              <span>{notice}</span>
            </div>
          )}

          {error && (
            <div style={{ background: 'rgba(239, 68, 68, 0.14)', border: '1px solid rgba(239, 68, 68, 0.4)', color: '#fca5a5', padding: '0.85rem 1rem', borderRadius: '10px', marginBottom: '1.25rem', display: 'flex', alignItems: 'center', gap: '0.5rem', fontSize: '0.85rem' }}>
              <AlertTriangle size={16} />
              <span>{error}</span>
            </div>
          )}

          {/* 0. Cloud <-> Desktop Sync Agent Card */}
          <div className="card gold-frame" style={{ marginBottom: '1.5rem', background: 'rgba(15, 26, 48, 0.78)', backdropFilter: 'blur(16px)' }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: '0.75rem', marginBottom: '0.85rem' }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: '0.6rem' }}>
                <MonitorSmartphone size={20} color="var(--primary)" />
                <h3 style={{ fontSize: '1.05rem', fontWeight: 700, color: '#f8fafc', margin: 0 }}>
                  Cloud ↔ Client PC Desktop Sync Agent
                </h3>
              </div>
              <span className={`badge ${agentOnline ? 'badge-matched' : 'badge-unmatched'}`}>
                {agentOnline ? '● Agent Online' : '○ Agent Offline'}
              </span>
            </div>
            <p style={{ fontSize: '0.83rem', color: '#94a3b8', marginBottom: '1rem', lineHeight: 1.5 }}>
              Jab BalanceBridge Cloud par ho aur TallyPrime Client PC par, tab Client PC par <code>desktop-agent/start-agent.bat</code> chalayein aur yeh Pairing Token daalein. Agent automatically Tally ke ledgers sync karega aur pushed vouchers ko <code>localhost:9000</code> mein fill karega.
            </p>
            <div style={{ display: 'flex', gap: '0.65rem', alignItems: 'center', flexWrap: 'wrap' }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem', flex: '1 1 300px', background: 'rgba(7, 13, 24, 0.75)', border: '1px solid rgba(200, 155, 60, 0.35)', borderRadius: '8px', padding: '0.5rem 0.75rem' }}>
                <KeyRound size={15} color="var(--primary)" />
                <code style={{ color: '#f8fafc', fontSize: '0.82rem', wordBreak: 'break-all' }}>
                  {config.agentToken || 'Loading token...'}
                </code>
              </div>
              <button type="button" className="btn btn-secondary" style={{ fontSize: '0.8rem', borderColor: 'rgba(200, 155, 60, 0.4)' }} onClick={handleCopyToken}>
                <Copy size={14} /> Copy Token
              </button>
              <button type="button" className="btn btn-secondary" style={{ fontSize: '0.8rem', borderColor: 'rgba(200, 155, 60, 0.4)' }} onClick={handleRegenerateToken}>
                <RefreshCw size={14} /> Regenerate
              </button>
            </div>
          </div>

          {/* 1. Connection & Defaults Form */}
          <form onSubmit={handleSaveConfig} className="card gold-frame" style={{ marginBottom: '1.5rem', background: 'rgba(15, 26, 48, 0.78)', backdropFilter: 'blur(16px)' }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '1.25rem', flexWrap: 'wrap', gap: '0.75rem' }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: '0.6rem' }}>
                <Plug size={20} color="var(--primary)" />
                <h3 style={{ fontSize: '1.1rem', fontWeight: 700, color: '#f8fafc', margin: 0 }}>TallyPrime Connection Settings</h3>
              </div>
              <div style={{ display: 'flex', gap: '0.6rem' }}>
                <button
                  type="button"
                  className="btn btn-secondary"
                  style={{ borderColor: 'rgba(200, 155, 60, 0.4)', fontSize: '0.82rem' }}
                  onClick={handleTestConnection}
                  disabled={testing}
                >
                  <RefreshCw size={14} className={testing ? 'spinner' : ''} />
                  {testing ? 'Testing...' : 'Test Connection'}
                </button>
                <button
                  type="button"
                  className="btn btn-secondary"
                  style={{ borderColor: 'rgba(200, 155, 60, 0.4)', fontSize: '0.82rem' }}
                  onClick={handleFetchLedgers}
                  disabled={loadingLedgers}
                >
                  <Layers size={14} />
                  {loadingLedgers ? 'Loading...' : 'Fetch Ledgers'}
                </button>
              </div>
            </div>

            {testResult && (
              <div style={{
                padding: '0.75rem 1rem',
                borderRadius: '8px',
                marginBottom: '1.25rem',
                fontSize: '0.82rem',
                display: 'flex',
                alignItems: 'flex-start',
                gap: '0.5rem',
                background: testResult.connected ? 'rgba(34, 197, 94, 0.12)' : 'rgba(239, 68, 68, 0.12)',
                border: `1px solid ${testResult.connected ? 'rgba(34, 197, 94, 0.35)' : 'rgba(239, 68, 68, 0.35)'}`,
                color: testResult.connected ? '#86efac' : '#fca5a5'
              }}>
                {testResult.connected ? <CheckCircle2 size={16} style={{ flexShrink: 0, marginTop: '2px' }} /> : <AlertTriangle size={16} style={{ flexShrink: 0, marginTop: '2px' }} />}
                <div>
                  <strong>{testResult.connected ? 'Connected' : 'Connection Failed'}:</strong> {testResult.message}
                  {testResult.companies?.length > 0 && (
                    <div style={{ marginTop: '0.35rem', color: '#e2e8f0' }}>
                      Open Companies: {testResult.companies.join(', ')}
                    </div>
                  )}
                </div>
              </div>
            )}

            <div style={{ display: 'grid', gridTemplateColumns: '2fr 1fr', gap: '1rem', marginBottom: '1rem' }}>
              <div className="form-group">
                <label style={{ fontSize: '0.8rem', color: '#94a3b8' }}>TallyPrime Host URL</label>
                <input
                  type="text"
                  value={config.tallyHost}
                  onChange={(e) => setConfig({ ...config, tallyHost: e.target.value })}
                  placeholder="http://localhost"
                />
              </div>
              <div className="form-group">
                <label style={{ fontSize: '0.8rem', color: '#94a3b8' }}>Port</label>
                <input
                  type="number"
                  value={config.tallyPort}
                  onChange={(e) => setConfig({ ...config, tallyPort: e.target.value })}
                  placeholder="9000"
                />
              </div>
            </div>

            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: '1rem', marginBottom: '1rem' }}>
              <div className="form-group">
                <label style={{ fontSize: '0.8rem', color: '#94a3b8' }}>Select Company / Firm (from TallyPrime)</label>
                {companies.length > 0 ? (
                  <select
                    value={config.companyName}
                    onChange={(e) => handleCompanySelectChange(e.target.value)}
                    style={{
                      width: '100%',
                      padding: '0.6rem 0.75rem',
                      fontSize: '0.88rem',
                      borderRadius: '8px',
                      background: 'rgba(7, 13, 24, 0.85)',
                      color: '#f8fafc',
                      border: '1px solid rgba(200, 155, 60, 0.4)'
                    }}
                  >
                    <option value="">-- Select Tally Company --</option>
                    {companies.map((c, i) => (
                      <option key={i} value={c}>{c}</option>
                    ))}
                    {config.companyName && !companies.some(c => c.toLowerCase() === config.companyName.trim().toLowerCase()) && (
                      <option value={config.companyName}>{config.companyName} (Not currently open)</option>
                    )}
                  </select>
                ) : (
                  <input
                    type="text"
                    value={config.companyName}
                    onChange={(e) => setConfig({ ...config, companyName: e.target.value })}
                    placeholder="Click Test Connection first to load Tally firms"
                  />
                )}
                {config.companyName && (
                  <div style={{ fontSize: '0.73rem', marginTop: '0.3rem', color: config.cachedLedgersCompany && config.cachedLedgersCompany.toLowerCase() === config.companyName.trim().toLowerCase() ? '#34d399' : '#fbbf24' }}>
                    {config.cachedLedgersCompany && config.cachedLedgersCompany.toLowerCase() === config.companyName.trim().toLowerCase()
                      ? `✓ Showing ${ledgers.length} ledger(s) strictly for '${config.cachedLedgersCompany}'`
                      : `Click Fetch Ledgers to load ledgers strictly for '${config.companyName.trim()}'`}
                  </div>
                )}
              </div>
              <div className="form-group">
                <label style={{ fontSize: '0.8rem', color: '#94a3b8' }}>Default Bank Ledger Name</label>
                <input
                  type="text"
                  list="tally-bank-options"
                  value={config.bankLedgerName}
                  onChange={(e) => setConfig({ ...config, bankLedgerName: e.target.value })}
                  placeholder="e.g. HDFC Bank Current A/c"
                />
                <datalist id="tally-bank-options">
                  {ledgers.filter(l => l.bankAccount).map((l, i) => <option key={i} value={l.name} />)}
                </datalist>
              </div>
            </div>

            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr 1fr', gap: '1rem', marginBottom: '1.25rem' }}>
              <div className="form-group">
                <label style={{ fontSize: '0.8rem', color: '#94a3b8' }}>Default Bank Charges Ledger</label>
                <input
                  type="text"
                  list="tally-all-options"
                  value={config.defaultExpenseLedger}
                  onChange={(e) => setConfig({ ...config, defaultExpenseLedger: e.target.value })}
                />
              </div>
              <div className="form-group">
                <label style={{ fontSize: '0.8rem', color: '#94a3b8' }}>Default Interest / Income Ledger</label>
                <input
                  type="text"
                  list="tally-all-options"
                  value={config.defaultIncomeLedger}
                  onChange={(e) => setConfig({ ...config, defaultIncomeLedger: e.target.value })}
                />
              </div>
              <div className="form-group">
                <label style={{ fontSize: '0.8rem', color: '#94a3b8' }}>Default Suspense Ledger</label>
                <input
                  type="text"
                  list="tally-all-options"
                  value={config.defaultSuspenseLedger}
                  onChange={(e) => setConfig({ ...config, defaultSuspenseLedger: e.target.value })}
                />
              </div>
            </div>

            <datalist id="tally-all-options">
              {ledgers.map((l, i) => <option key={i} value={l.name} />)}
            </datalist>

            <button type="submit" className="btn btn-primary" disabled={saving}>
              <Save size={16} /> {saving ? 'Saving...' : 'Save TallyPrime Settings'}
            </button>
          </form>

          {/* 2. Keyword -> Ledger Auto-Mapping Rules */}
          <div className="card gold-frame" style={{ marginBottom: '1.5rem', background: 'rgba(15, 26, 48, 0.78)', backdropFilter: 'blur(16px)' }}>
            <h3 style={{ fontSize: '1.05rem', fontWeight: 700, color: '#f8fafc', margin: '0 0 0.35rem 0' }}>
              Narration → Ledger Auto-Mapping Rules
            </h3>
            <p style={{ fontSize: '0.82rem', color: '#94a3b8', marginBottom: '1.15rem' }}>
              When bank narration contains a keyword (e.g. <code>SMS CHG</code>, <code>AMBER IND</code>), BalanceBridge automatically assigns the Tally ledger & voucher type in the Dry-Run Preview.
            </p>

            <form onSubmit={handleAddRule} style={{ display: 'grid', gridTemplateColumns: '1fr 1fr 160px auto', gap: '0.75rem', alignItems: 'end', marginBottom: '1.25rem' }}>
              <div className="form-group" style={{ marginBottom: 0 }}>
                <label style={{ fontSize: '0.78rem', color: '#94a3b8' }}>Keyword in Narration</label>
                <input
                  type="text"
                  value={newRule.keyword}
                  onChange={(e) => setNewRule({ ...newRule, keyword: e.target.value })}
                  placeholder="e.g. ELECTRICITY"
                  required
                />
              </div>
              <div className="form-group" style={{ marginBottom: 0 }}>
                <label style={{ fontSize: '0.78rem', color: '#94a3b8' }}>Target Tally Ledger</label>
                <input
                  type="text"
                  list="tally-all-options"
                  value={newRule.ledgerName}
                  onChange={(e) => setNewRule({ ...newRule, ledgerName: e.target.value })}
                  placeholder="e.g. Electricity Expenses"
                  required
                />
              </div>
              <div className="form-group" style={{ marginBottom: 0 }}>
                <label style={{ fontSize: '0.78rem', color: '#94a3b8' }}>Voucher Type</label>
                <select
                  value={newRule.voucherType}
                  onChange={(e) => setNewRule({ ...newRule, voucherType: e.target.value })}
                  style={{ width: '100%', padding: '0.6rem', borderRadius: '8px', background: 'rgba(7, 13, 24, 0.7)', color: '#f8fafc', border: '1px solid rgba(200, 155, 60, 0.3)' }}
                >
                  <option value="AUTO">Auto (Dr/Cr)</option>
                  <option value="PAYMENT">Payment</option>
                  <option value="RECEIPT">Receipt</option>
                  <option value="CONTRA">Contra</option>
                </select>
              </div>
              <button type="submit" className="btn btn-primary" style={{ padding: '0.62rem 1rem' }}>
                <Plus size={16} /> Add Rule
              </button>
            </form>

            {rules.length === 0 ? (
              <div style={{ fontSize: '0.82rem', color: '#94a3b8', padding: '1rem', textAlign: 'center', border: '1px dashed rgba(200, 155, 60, 0.25)', borderRadius: '8px' }}>
                No custom rules yet. Built-in rules automatically handle Bank Charges and Interest Received.
              </div>
            ) : (
              <div className="table-container" style={{ margin: 0, border: 'none' }}>
                <table>
                  <thead>
                    <tr>
                      <th>Keyword</th>
                      <th>Tally Ledger</th>
                      <th>Voucher Type</th>
                      <th style={{ textAlign: 'right' }}>Action</th>
                    </tr>
                  </thead>
                  <tbody>
                    {rules.map(r => (
                      <tr key={r.id}>
                        <td><strong style={{ color: 'var(--primary)' }}>{r.keyword}</strong></td>
                        <td style={{ color: '#e2e8f0' }}>{r.ledgerName}</td>
                        <td><span className="badge badge-matched">{r.voucherType}</span></td>
                        <td style={{ textAlign: 'right' }}>
                          <button
                            type="button"
                            className="btn btn-danger"
                            style={{ padding: '0.25rem 0.55rem', fontSize: '0.75rem' }}
                            onClick={() => handleDeleteRule(r.id)}
                          >
                            <Trash2 size={13} /> Delete
                          </button>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </div>

          {/* 3. Sync History */}
          <div className="card gold-frame" style={{ padding: 0, background: 'rgba(15, 26, 48, 0.78)', backdropFilter: 'blur(16px)', overflow: 'hidden' }}>
            <div style={{ padding: '1.15rem 1.5rem', borderBottom: '1px solid rgba(200, 155, 60, 0.25)', display: 'flex', alignItems: 'center', gap: '0.5rem' }}>
              <History size={18} color="var(--primary)" />
              <h3 style={{ fontSize: '1.05rem', fontWeight: 700, color: '#f8fafc', margin: 0 }}>Recent Tally Sync Activity</h3>
            </div>
            {jobs.length === 0 ? (
              <div style={{ textAlign: 'center', padding: '2.5rem', color: '#94a3b8', fontSize: '0.85rem' }}>
                No Tally sync jobs recorded yet.
              </div>
            ) : (
              <div className="table-container" style={{ margin: 0, border: 'none' }}>
                <table>
                  <thead>
                    <tr>
                      <th>Time</th>
                      <th>Job Type</th>
                      <th>Status</th>
                      <th>Summary</th>
                    </tr>
                  </thead>
                  <tbody>
                    {jobs.map(j => (
                      <tr key={j.id}>
                        <td style={{ color: '#94a3b8', fontSize: '0.8rem', whiteSpace: 'nowrap' }}>
                          {j.createdAt ? new Date(j.createdAt).toLocaleString() : '-'}
                        </td>
                        <td><strong style={{ color: '#f8fafc', fontSize: '0.82rem' }}>{j.jobType}</strong></td>
                        <td>
                          <span className={`badge ${j.status === 'SUCCESS' ? 'badge-matched' : j.status === 'PARTIAL' ? 'badge-possible' : 'badge-unmatched'}`}>
                            {j.status}
                          </span>
                        </td>
                        <td style={{ color: '#cbd5e1', fontSize: '0.82rem' }}>
                          <div>{j.message}</div>
                          {j.errors && j.errors.length > 0 && (
                            <div style={{ color: '#f87171', fontSize: '0.74rem', marginTop: '0.2rem' }}>
                              {j.errors[0]}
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
        </div>
      </div>
    </div>
  );
}
