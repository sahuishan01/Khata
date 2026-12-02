import { useState, useRef, useEffect, useCallback } from 'react'
import { api } from '../api/client'
import { isAxiosError } from 'axios'
import { Upload, CheckCircle, AlertTriangle, Plus } from 'lucide-react'
import { CopyButton } from '../components/shared/CopyButton'

interface EmailSyncRun {
  id: string
  started_at: string
  finished_at?: string
  status: string
  trigger: string
  full_scan: boolean
  phase?: string
  messages_total?: number | null
  has_more?: boolean
  updated_at?: string
  messages_scanned: number
  attachments_seen: number
  attachments_parsed: number
  txns_imported: number
  txns_skipped: number
  errors: { stage?: string; item?: string; detail?: string }[]
  error?: string
}

interface ImportResult {
  type?: 'email' | 'manual'
  message?: string
  bank_detected?: string
  inserted?: number
  skipped_duplicates?: number
  normalized?: number
  rows_parsed?: number
  warnings?: string[]
  transactions?: {
    id?: string | null
    txn_date: string
    description: string
    amount: number
    direction: string
    is_transfer?: boolean
    bank_ref?: string | null
  }[]
  source_rows?: {
    txn_date: string
    description: string
    debit?: number | null
    credit?: number | null
    balance?: number | null
  }[]
}

const runSummary = (r: EmailSyncRun) =>
  [
    `Khata email sync run ${r.id}`,
    `status: ${r.status}  trigger: ${r.trigger}  full_scan: ${r.full_scan}`,
    `phase: ${r.phase ?? r.status}  messages_total: ${r.messages_total ?? 'unknown'}  more_mail: ${r.has_more ?? false}`,
    `started: ${r.started_at}  finished: ${r.finished_at ?? '—'}`,
    `messages_scanned: ${r.messages_scanned}  attachments_seen: ${r.attachments_seen}  attachments_parsed: ${r.attachments_parsed}`,
    `txns_imported: ${r.txns_imported}  txns_skipped: ${r.txns_skipped}`,
    r.error ? `fatal_error: ${r.error}` : null,
    ...(r.errors ?? []).map((e, i) => `error[${i}]: [${e.stage ?? '?'}] ${e.item ?? ''} — ${e.detail ?? ''}`),
  ]
    .filter(Boolean)
    .join('\n')

export function UploadPage() {
  const [tab, setTabState] = useState<'upload' | 'email' | 'manual'>(() => {
    const saved = localStorage.getItem('khata_upload_tab')
    return saved === 'upload' || saved === 'email' || saved === 'manual' ? saved : 'upload'
  })
  const setTab = (next: 'upload' | 'email' | 'manual') => {
    localStorage.setItem('khata_upload_tab', next)
    setTabState(next)
  }
  const [result, setResult] = useState<ImportResult | null>(null)
  const [lastPdfUrl, setLastPdfUrl] = useState<string | null>(null)
  const [lastFileName, setLastFileName] = useState<string>('')
  const [compareOnUpload, setCompareOnUpload] = useState(true)
  const [showCompare, setShowCompare] = useState(false)
  const [pdfZoom, setPdfZoom] = useState(1)
  const [expandPdf, setExpandPdf] = useState(false)
  const [editingIdx, setEditingIdx] = useState<number | null>(null)
  const [editDraft, setEditDraft] = useState<{ txn_date: string; description: string; amount: string; direction: string }>({ txn_date: '', description: '', amount: '', direction: 'debit' })

  useEffect(() => {
    if (!result) return
    // Only auto-dismiss simple flash alerts (e.g. manual add or email sync trigger)
    // Never auto-dismiss parsed statement transactions while user is reviewing them!
    if (!result.transactions || result.transactions.length === 0) {
      const targetTab = result.type === 'email' ? 'email' : result.type === 'manual' ? 'manual' : 'upload'
      if (tab !== targetTab) return
      const timer = window.setTimeout(() => setResult(null), 3500)
      return () => window.clearTimeout(timer)
    }
  }, [result, tab])

  const toggleTransfer = async (idx: number, id?: string | null, isTransfer: boolean = true) => {
    if (id) {
      await api.patch(`/txns/${id}/transfer`, { is_transfer: isTransfer }).catch(() => {})
    }
    setResult(r => r ? {
      ...r,
      transactions: r.transactions?.map((row, i) => i === idx ? { ...row, is_transfer: isTransfer } : row)
    } : r)
  }

  const onSaveEdit = async (idx: number, id?: string | null) => {
    const amt = parseFloat(editDraft.amount)
    if (Number.isNaN(amt) || amt <= 0) return
    if (id) {
      try {
        const { data: curr } = await api.get(`/txns/${id}`)
        await api.put(`/txns/${id}`, {
          ...curr,
          base_rev: curr.rev ?? 0,
          txn_date: editDraft.txn_date,
          value_date: editDraft.txn_date,
          description: editDraft.description,
          amount: amt,
          direction: editDraft.direction,
        })
      } catch {
        await api.patch(`/txns/${id}/description`, { description: editDraft.description }).catch(() => {})
      }
    }
    setResult(r => r ? {
      ...r,
      transactions: r.transactions?.map((row, i) => i === idx ? {
        ...row,
        txn_date: editDraft.txn_date,
        description: editDraft.description,
        amount: amt,
        direction: editDraft.direction,
      } : row)
    } : r)
    setEditingIdx(null)
  }
  const [error, setError] = useState('')
  const [loading, setLoading] = useState(false)
  const [dragOver, setDragOver] = useState(false)
  const ref = useRef<HTMLInputElement>(null)

  // Manual entry form
  const [desc, setDesc] = useState('')
  const [amount, setAmount] = useState('')
  const [direction, setDirection] = useState<'debit' | 'credit'>('debit')
  const [txnDate, setTxnDate] = useState(new Date().toISOString().slice(0, 10))
  const [valueDate, setValueDate] = useState(new Date().toISOString().slice(0, 10))
  const [category, setCategory] = useState('')
  const [notes, setNotes] = useState('')

  // Kept so the password prompt can retry the same file.
  const [pendingFile, setPendingFile] = useState<File | null>(null)
  const [pwPrompt, setPwPrompt] = useState<null | { incorrect: boolean }>(null)
  const [pwInput, setPwInput] = useState('')
  const [savePw, setSavePw] = useState(true)

  const upload = async (file: File, password?: string) => {
    setLoading(true); setError(''); setResult(null); setShowCompare(false); setPdfZoom(1); setExpandPdf(false)
    setLastFileName(file.name)
    const isPdf = file.name.toLowerCase().endsWith('.pdf')
    if (isPdf) {
      setLastPdfUrl(prev => { if (prev) URL.revokeObjectURL(prev); return URL.createObjectURL(file) })
    } else {
      setLastPdfUrl(prev => { if (prev) URL.revokeObjectURL(prev); return null })
    }
    const fd = new FormData()
    fd.append('file', file)
    if (password) { fd.append('password', password); fd.append('save_password', savePw ? 'true' : 'false') }
    try {
      const { data } = await api.post('/ingest/upload', fd)
      setResult(data)
      if (compareOnUpload && data?.transactions?.length && (isPdf || data?.source_rows?.length)) {
        setShowCompare(true)
      }
      setPendingFile(null); setPwPrompt(null); setPwInput('')
    } catch (e: unknown) {
      const err = e as { response?: { status?: number; data?: { error?: string; code?: string } }; message?: string }
      const code = err.response?.data?.code
      if (err.response?.status === 422 && (code === 'pdf_password_required' || code === 'pdf_password_incorrect')) {
        setPendingFile(file)
        setPwPrompt({ incorrect: code === 'pdf_password_incorrect' })
      } else {
        setError(err.response?.data?.error ?? err.message ?? 'Upload failed')
      }
    } finally { setLoading(false) }
  }

  const addManual = async (e: React.FormEvent) => {
    e.preventDefault()
    setLoading(true); setError('')
    try {
      await api.post('/txns', { txn_date: txnDate, value_date: valueDate, description: desc, amount: parseFloat(amount), direction, category: category || 'Miscellaneous', notes: notes || null })
      setDesc(''); setAmount(''); setCategory(''); setNotes('')
      setResult({ type: 'manual', message: 'Transaction added' })
    } catch (err: unknown) {
      const e = err as { response?: { data?: { error?: string } } }
      setError(e.response?.data?.error ?? 'Failed')
    } finally { setLoading(false) }
  }

  const [emailConfig, setEmailConfig] = useState<{ email_address: string; imap_server: string; imap_folder?: string; parse_txn_emails?: boolean; sync_enabled: boolean; last_synced_at?: string; last_error?: string; has_app_password?: boolean; has_pdf_password?: boolean } | null>(null)
  const [emailInput, setEmailInput] = useState('')
  const [folderInput, setFolderInput] = useState('')
  const [parseTxnEmails, setParseTxnEmails] = useState(true)
  const [appPasswordInput, setAppPasswordInput] = useState('')
  const [pdfPasswordInput, setPdfPasswordInput] = useState('')
  const [emailMsg, setEmailMsg] = useState('')
  const [editingCreds, setEditingCreds] = useState(false)
  const [latestRun, setLatestRun] = useState<EmailSyncRun | null>(null)
  const [emailConfigLoading, setEmailConfigLoading] = useState(true)
  const [emailConfigError, setEmailConfigError] = useState('')
  const [emailProgressError, setEmailProgressError] = useState('')
  const [emailStarting, setEmailStarting] = useState(false)
  const emailRunning = latestRun?.status === 'running'

  const fetchLatestRun = async () => {
    try {
      const { data } = await api.get('/ingest/email/runs/latest')
      setLatestRun(data)
      setEmailProgressError('')
    } catch { setEmailProgressError('Could not refresh sync progress. Retrying automatically…') }
  }

  const fetchEmailConfig = useCallback(() =>
    api.get('/ingest/email/config').then(({ data }) => {
      setEmailConfig(data)
      if (data?.email_address) setEmailInput(data.email_address)
      setFolderInput(data?.imap_folder ?? '[Gmail]/All Mail')
      setParseTxnEmails(data?.parse_txn_emails ?? true)
      setEmailConfigError('')
    }).catch(() => { setEmailConfigError('Could not load your email connection. Please retry.') })
      .finally(() => { setEmailConfigLoading(false) }), [])

  useEffect(() => { void fetchEmailConfig() }, [fetchEmailConfig])

  useEffect(() => {
    if (tab !== 'email') return
    let stopped = false
    let timer: ReturnType<typeof setTimeout>
    const poll = async () => {
      let running = false
      try {
        const { data } = await api.get<EmailSyncRun | null>('/ingest/email/runs/latest')
        if (stopped) return
        setLatestRun(data)
        setEmailProgressError('')
        running = data?.status === 'running'
      } catch {
        if (stopped) return
        setEmailProgressError('Could not refresh sync progress. Retrying automatically…')
      }
      timer = setTimeout(poll, running ? 1500 : 10000)
    }
    void poll()
    return () => { stopped = true; clearTimeout(timer) }
  }, [tab, emailRunning])

  const hasExistingKey = !!emailConfig?.has_app_password

  const saveEmailConfig = async () => {
    if (!emailInput) return
    if (!appPasswordInput && !hasExistingKey) return
    setLoading(true); setError(''); setResult(null); setShowCompare(false); setPdfZoom(1); setExpandPdf(false)
    try {
      const { data } = await api.put('/ingest/email/config', {
        email_address: emailInput,
        app_password: appPasswordInput || undefined,
        pdf_password: pdfPasswordInput || undefined,
        imap_folder: folderInput || undefined,
        parse_txn_emails: parseTxnEmails,
      })
      setAppPasswordInput('')
      setPdfPasswordInput('')
      setEditingCreds(false)
      if (data?.full_rescan_queued) {
        setEmailMsg('Connection saved. Starting email sync…')
        await syncEmailNow()
      } else {
        setEmailMsg('Gmail configuration updated securely with AES-256-GCM encryption!')
        setTimeout(() => setEmailMsg(''), 4000)
      }
      fetchEmailConfig()
    } catch (e: unknown) {
      setError(isAxiosError<{ error?: string }>(e) ? e.response?.data?.error ?? 'Failed to save email config' : 'Failed to save email config')
    } finally { setLoading(false) }
  }

  const syncEmailNow = async () => {
    setEmailStarting(true); setError(''); setResult(null)
    try {
      const { data } = await api.post('/ingest/email/sync')
      setResult({ type: 'email', message: data.message })
      await fetchLatestRun()
    } catch (e: unknown) {
      if (!isAxiosError(e) || e.response?.status !== 409) setError(isAxiosError<{ error?: string }>(e) ? e.response?.data?.error ?? 'Could not start email sync' : 'Could not start email sync')
      await fetchLatestRun()
    } finally { setEmailStarting(false) }
  }

  const deleteEmailConfig = async () => {
    try {
      await api.delete('/ingest/email/config')
      setEmailConfig(null)
      setEmailInput('')
      setEmailMsg('Gmail configuration disconnected.')
      setTimeout(() => setEmailMsg(''), 3000)
    } catch { setError('Failed to disconnect') }
  }

  const parseFailed = result && result.normalized === 0 && (result.rows_parsed ?? 0) > 0

  return (
    <div style={{ maxWidth: 560, margin: '0 auto', display: 'flex', flexDirection: 'column', minHeight: 'calc(100svh - 200px)' }}>
      <h1 className="page-title" style={{ marginBottom: 4 }}>Add Data</h1>
      <p className="text-muted" style={{ marginBottom: 16 }}>Connect Gmail, upload a statement file, or enter transactions manually</p>

      {/* Top Segmented Tab Switcher */}
      <div style={{ display: 'flex', gap: 4, marginBottom: 20, background: 'var(--surface-2)', padding: 4, borderRadius: 'var(--r-lg)', border: '1px solid var(--hairline)' }}>
        <button onClick={() => { setTab('email'); fetchEmailConfig() }} style={{ flex: 1, padding: '9px 12px', border: 'none', borderRadius: 'var(--r-md)', cursor: 'pointer', fontWeight: tab === 'email' ? 600 : 400, background: tab === 'email' ? 'var(--brand)' : 'transparent', color: tab === 'email' ? 'white' : 'var(--text-2)', transition: 'all 0.15s' }}>Gmail Sync</button>
        <button onClick={() => setTab('upload')} style={{ flex: 1, padding: '9px 12px', border: 'none', borderRadius: 'var(--r-md)', cursor: 'pointer', fontWeight: tab === 'upload' ? 600 : 400, background: tab === 'upload' ? 'var(--brand)' : 'transparent', color: tab === 'upload' ? 'white' : 'var(--text-2)', transition: 'all 0.15s' }}>Upload Statement</button>
        <button onClick={() => setTab('manual')} style={{ flex: 1, padding: '9px 12px', border: 'none', borderRadius: 'var(--r-md)', cursor: 'pointer', fontWeight: tab === 'manual' ? 600 : 400, background: tab === 'manual' ? 'var(--brand)' : 'transparent', color: tab === 'manual' ? 'white' : 'var(--text-2)', transition: 'all 0.15s' }}>Manual Entry</button>
      </div>

      <div style={{ flex: 1 }}>
        {tab === 'upload' ? (
          <div className="card">
            <input ref={ref} type="file" accept=".csv,.xls,.xlsx,.pdf" className="sr-only" onChange={e => e.target.files?.[0] && upload(e.target.files[0])} />
            <div className={`upload-zone${dragOver ? ' drag-over' : ''}`} onClick={() => !loading && ref.current?.click()} onDragOver={e => { e.preventDefault(); setDragOver(true) }} onDragLeave={() => setDragOver(false)} onDrop={e => { e.preventDefault(); setDragOver(false); const f = e.dataTransfer.files[0]; if (f) upload(f) }}>
              <Upload size={20} style={{ color: 'var(--brand)', margin: '0 auto 8px', display: 'block' }} />
              <p style={{ color: 'var(--text)', fontWeight: 500, fontSize: 14, marginBottom: 2 }}>{loading ? 'Uploading…' : 'Upload bank statement'}</p>
              <p className="text-muted" style={{ fontSize: 12 }}>{loading ? 'Please wait…' : 'PDF, CSV or Excel · drag & drop or click'}</p>
            </div>
            <label className="flex items-center gap-2 mt-3" style={{ fontSize: 12, color: 'var(--text-2)', cursor: 'pointer', userSelect: 'none' }}>
              <input type="checkbox" checked={compareOnUpload} onChange={e => setCompareOnUpload(e.target.checked)} />
              <span>Compare fetched values with PDF / Excel side-by-side after upload</span>
            </label>
            {result && !parseFailed && !result.type && (
              <div style={{ marginTop: 14, padding: '12px 16px', background: 'var(--surface-2)', border: '1px solid var(--hairline)', borderRadius: 'var(--r-md)' }}>
                <div className="flex items-center justify-between" style={{ flexWrap: 'wrap', gap: 8 }}>
                  <div className="flex items-center gap-2" style={{ color: 'var(--income)', fontSize: 13 }}>
                    <CheckCircle size={16} />
                    <span><strong>{result.bank_detected}</strong> — {result.rows_parsed} rows parsed (<strong>{result.inserted} new</strong>, {result.skipped_duplicates} duplicates)</span>
                  </div>
                  <div className="flex items-center gap-2">
                    {(lastPdfUrl || (result.source_rows && result.source_rows.length > 0)) && result?.transactions && result.transactions.length > 0 && (
                      <button
                        type="button"
                        onClick={() => setShowCompare(true)}
                        className="btn btn-primary btn-sm"
                        style={{ fontSize: 12, padding: '5px 12px' }}
                      >
                        Compare &amp; Confirm ({result.transactions.length})
                      </button>
                    )}
                    <button
                      type="button"
                      onClick={() => setResult(null)}
                      className="btn btn-ghost btn-sm"
                      style={{ fontSize: 12, padding: '5px 8px' }}
                    >
                      Dismiss
                    </button>
                  </div>
                </div>
              </div>
            )}
            {result?.warnings?.length ? (
              <div className="mt-2 text-[13px] flex items-start gap-2" style={{ color: 'var(--expense, #b45309)' }}>
                <AlertTriangle size={15} />
                <span>{result.warnings.join(' ')}</span>
              </div>
            ) : null}
            {showCompare && (lastPdfUrl || (result?.source_rows && result.source_rows.length > 0)) && result?.transactions?.length ? (
              <div
                style={{
                  position: 'fixed',
                  inset: 0,
                  background: 'rgba(0,0,0,0.75)',
                  zIndex: 200,
                  display: 'flex',
                  flexDirection: 'column',
                  padding: 16,
                }}
              >
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 12 }}>
                  <strong style={{ color: '#fff', fontSize: 16 }}>
                    Side-by-Side Comparison — {result.bank_detected} ({result.transactions.length} rows){lastFileName ? ` · ${lastFileName}` : ''}
                  </strong>
                  <button
                    type="button"
                    onClick={() => setShowCompare(false)}
                    style={{
                      background: 'var(--brand, #6C5CE7)',
                      color: '#fff',
                      border: 'none',
                      borderRadius: 'var(--r-md)',
                      padding: '6px 14px',
                      fontWeight: 600,
                      cursor: 'pointer',
                    }}
                  >
                    Confirm &amp; Close
                  </button>
                </div>
                <div style={{ display: 'grid', gridTemplateColumns: expandPdf ? '1fr' : '1fr 1fr', gap: 12, flex: 1, minHeight: 0 }}>
                  {!expandPdf && (
                  <div style={{ background: 'var(--surface)', border: '1px solid var(--hairline)', borderRadius: 'var(--r-lg)', overflow: 'auto', padding: 12 }}>
                    <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: 12 }}>
                      <thead>
                        <tr style={{ borderBottom: '1px solid var(--hairline)', color: 'var(--text-2)', textAlign: 'left' }}>
                          <th style={{ padding: '6px 8px' }}>#</th>
                          <th style={{ padding: '6px 8px' }}>Date</th>
                          <th style={{ padding: '6px 8px' }}>Description</th>
                          <th style={{ padding: '6px 8px' }}>Type</th>
                          <th style={{ padding: '6px 8px', textAlign: 'right' }}>Amount</th>
                          <th style={{ padding: '6px 8px', textAlign: 'right' }}>Actions</th>
                        </tr>
                      </thead>
                      <tbody>
                        {result.transactions.map((t, idx) => (
                          <tr key={idx} style={{ borderBottom: '1px solid var(--hairline)' }}>
                            <td style={{ padding: '6px 8px', color: 'var(--text-muted)' }}>{idx + 1}</td>
                            {editingIdx === idx ? (
                              <>
                                <td style={{ padding: '4px' }}>
                                  <input value={editDraft.txn_date} onChange={e => setEditDraft(d => ({ ...d, txn_date: e.target.value }))} style={{ width: 92, fontSize: 12, padding: 4 }} />
                                </td>
                                <td style={{ padding: '4px' }}>
                                  <input value={editDraft.description} onChange={e => setEditDraft(d => ({ ...d, description: e.target.value }))} style={{ width: '100%', fontSize: 12, padding: 4 }} />
                                </td>
                                <td style={{ padding: '4px' }}>
                                  <span style={{ fontSize: 11, color: 'var(--text-2)' }}>
                                    {t.is_transfer ? 'Repayment' : editDraft.direction === 'debit' ? 'Spend' : 'Income'}
                                  </span>
                                </td>
                                <td style={{ padding: '4px', textAlign: 'right' }}>
                                  <select value={editDraft.direction} onChange={e => setEditDraft(d => ({ ...d, direction: e.target.value }))} style={{ fontSize: 12, marginRight: 4 }}>
                                    <option value="debit">Dr</option>
                                    <option value="credit">Cr</option>
                                  </select>
                                  <input type="number" step="0.01" value={editDraft.amount} onChange={e => setEditDraft(d => ({ ...d, amount: e.target.value }))} style={{ width: 76, fontSize: 12, padding: 4, textAlign: 'right' }} />
                                </td>
                                <td style={{ padding: '4px', textAlign: 'right', whiteSpace: 'nowrap' }}>
                                  <button
                                    type="button"
                                    onClick={() => onSaveEdit(idx, t.id)}
                                    style={{ fontSize: 11, marginRight: 4, cursor: 'pointer' }}
                                  >Save</button>
                                  <button type="button" onClick={() => setEditingIdx(null)} style={{ fontSize: 11, cursor: 'pointer' }}>Cancel</button>
                                </td>
                              </>
                            ) : (
                              <>
                                <td className="mono" style={{ padding: '6px 8px', whiteSpace: 'nowrap' }}>{t.txn_date}</td>
                                <td style={{ padding: '6px 8px' }}>{t.description}</td>
                                <td style={{ padding: '6px 8px', whiteSpace: 'nowrap' }}>
                                  {t.is_transfer ? (
                                    <span style={{ fontSize: 10, padding: '2px 6px', borderRadius: 4, background: 'rgba(234, 179, 8, 0.15)', color: '#ca8a04', fontWeight: 600 }}>
                                      Repayment / Transfer
                                    </span>
                                  ) : t.direction === 'debit' ? (
                                    <span style={{ fontSize: 10, padding: '2px 6px', borderRadius: 4, background: 'rgba(239, 68, 68, 0.1)', color: 'var(--expense)', fontWeight: 600 }}>
                                      Spend
                                    </span>
                                  ) : (
                                    <span style={{ fontSize: 10, padding: '2px 6px', borderRadius: 4, background: 'rgba(34, 197, 94, 0.1)', color: 'var(--income)', fontWeight: 600 }}>
                                      Income
                                    </span>
                                  )}
                                </td>
                                <td
                                  className="mono"
                                  style={{
                                    padding: '6px 8px',
                                    textAlign: 'right',
                                    whiteSpace: 'nowrap',
                                    color: t.direction === 'credit' ? 'var(--income)' : 'var(--expense)',
                                  }}
                                >
                                  {t.direction === 'credit' ? '+' : '−'}₹{t.amount.toFixed(2)}
                                </td>
                                <td style={{ padding: '6px 8px', textAlign: 'right', whiteSpace: 'nowrap' }}>
                                  <button
                                    type="button"
                                    onClick={() => toggleTransfer(idx, t.id, !t.is_transfer)}
                                    title={t.is_transfer ? "Mark as normal Spend/Income" : "Mark as Credit Card Repayment / Transfer (not spend)"}
                                    style={{
                                      fontSize: 10,
                                      marginRight: 6,
                                      padding: '2px 6px',
                                      borderRadius: 'var(--r-sm, 4px)',
                                      border: '1px solid var(--hairline)',
                                      background: 'var(--surface-2)',
                                      color: t.is_transfer ? 'var(--text-2)' : '#ca8a04',
                                      cursor: 'pointer',
                                    }}
                                  >
                                    {t.is_transfer ? "Mark Spend" : "Mark Repayment"}
                                  </button>
                                  <button
                                    type="button"
                                    onClick={() => {
                                      setEditingIdx(idx)
                                      setEditDraft({ txn_date: t.txn_date, description: t.description, amount: String(t.amount), direction: t.direction })
                                    }}
                                    style={{ fontSize: 11, marginRight: 6, cursor: 'pointer' }}
                                  >Edit</button>
                                  <button
                                    type="button"
                                    onClick={async () => {
                                      if (t.id) {
                                        await api.post(`/txns/${t.id}/duplicate`, { reason: 'removed_in_compare' }).catch(() => {})
                                      }
                                      setResult(r => r ? { ...r, transactions: r.transactions?.filter((_, i) => i !== idx) } : r)
                                    }}
                                    style={{ fontSize: 11, color: 'var(--expense)', cursor: 'pointer' }}
                                  >Delete</button>
                                </td>
                              </>
                            )}
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </div>
                  )}
                  {lastPdfUrl ? (
                    <div style={{ display: 'flex', flexDirection: 'column', background: 'var(--surface)', border: '1px solid var(--hairline)', borderRadius: 'var(--r-lg)', overflow: 'hidden', minHeight: 0 }}>
                      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', padding: '6px 10px', borderBottom: '1px solid var(--hairline)', background: 'var(--surface-2)', fontSize: 12 }}>
                        <span style={{ fontWeight: 600, color: 'var(--text-2)' }}>PDF Document</span>
                        <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                          <button
                            type="button"
                            onClick={() => setPdfZoom(z => Math.max(1, +(z - 0.25).toFixed(2)))}
                            disabled={pdfZoom <= 1}
                            style={{ padding: '2px 8px', fontSize: 12, borderRadius: 4, border: '1px solid var(--hairline)', background: 'var(--surface)', cursor: pdfZoom <= 1 ? 'default' : 'pointer', opacity: pdfZoom <= 1 ? 0.5 : 1 }}
                          >−</button>
                          <button
                            type="button"
                            onClick={() => setPdfZoom(1)}
                            title="Reset zoom"
                            style={{ padding: '2px 6px', fontSize: 11, borderRadius: 4, border: '1px solid var(--hairline)', background: 'var(--surface)', cursor: 'pointer', minWidth: 46 }}
                          >{Math.round(pdfZoom * 100)}%</button>
                          <button
                            type="button"
                            onClick={() => setPdfZoom(z => Math.min(3, +(z + 0.25).toFixed(2)))}
                            disabled={pdfZoom >= 3}
                            style={{ padding: '2px 8px', fontSize: 12, borderRadius: 4, border: '1px solid var(--hairline)', background: 'var(--surface)', cursor: pdfZoom >= 3 ? 'default' : 'pointer', opacity: pdfZoom >= 3 ? 0.5 : 1 }}
                          >+</button>
                          <button
                            type="button"
                            onClick={() => setExpandPdf(v => !v)}
                            style={{ padding: '2px 8px', fontSize: 11, borderRadius: 4, border: '1px solid var(--hairline)', background: 'var(--surface)', cursor: 'pointer' }}
                          >{expandPdf ? 'Split' : 'Full'}</button>
                          <a
                            href={lastPdfUrl}
                            target="_blank"
                            rel="noopener noreferrer"
                            style={{ padding: '2px 8px', fontSize: 11, borderRadius: 4, border: '1px solid var(--hairline)', background: 'var(--surface)', color: 'var(--text-1)', textDecoration: 'none' }}
                          >Open</a>
                        </div>
                      </div>
                      <div style={{ flex: 1, overflow: 'auto', background: '#fff', minHeight: 0 }}>
                        <iframe
                          src={lastPdfUrl}
                          title="PDF Preview"
                          style={{ width: `${pdfZoom * 100}%`, height: `${pdfZoom * 100}%`, minHeight: '100%', border: 'none', display: 'block' }}
                        />
                      </div>
                    </div>
                  ) : (
                    <div style={{ background: 'var(--surface)', border: '1px solid var(--hairline)', borderRadius: 'var(--r-lg)', overflow: 'auto', padding: 12 }}>
                      <div style={{ fontSize: 12, fontWeight: 600, color: 'var(--text-2)', marginBottom: 8 }}>
                        Source Excel / CSV Rows ({result.source_rows?.length ?? 0})
                      </div>
                      <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: 12 }}>
                        <thead>
                          <tr style={{ borderBottom: '1px solid var(--hairline)', color: 'var(--text-2)', textAlign: 'left' }}>
                            <th style={{ padding: '6px 8px' }}>#</th>
                            <th style={{ padding: '6px 8px' }}>Date</th>
                            <th style={{ padding: '6px 8px' }}>Description</th>
                            <th style={{ padding: '6px 8px', textAlign: 'right' }}>Debit</th>
                            <th style={{ padding: '6px 8px', textAlign: 'right' }}>Credit</th>
                            <th style={{ padding: '6px 8px', textAlign: 'right' }}>Balance</th>
                          </tr>
                        </thead>
                        <tbody>
                          {(result.source_rows ?? []).map((sr, i) => (
                            <tr key={i} style={{ borderBottom: '1px solid var(--hairline)' }}>
                              <td style={{ padding: '6px 8px', color: 'var(--text-muted)' }}>{i + 1}</td>
                              <td className="mono" style={{ padding: '6px 8px', whiteSpace: 'nowrap' }}>{sr.txn_date}</td>
                              <td style={{ padding: '6px 8px' }}>{sr.description}</td>
                              <td className="mono" style={{ padding: '6px 8px', textAlign: 'right', color: sr.debit ? 'var(--expense)' : 'var(--text-muted)' }}>
                                {sr.debit != null ? `₹${sr.debit.toFixed(2)}` : '—'}
                              </td>
                              <td className="mono" style={{ padding: '6px 8px', textAlign: 'right', color: sr.credit ? 'var(--income)' : 'var(--text-muted)' }}>
                                {sr.credit != null ? `₹${sr.credit.toFixed(2)}` : '—'}
                              </td>
                              <td className="mono" style={{ padding: '6px 8px', textAlign: 'right', color: 'var(--text-2)' }}>
                                {sr.balance != null ? `₹${sr.balance.toFixed(2)}` : '—'}
                              </td>
                            </tr>
                          ))}
                        </tbody>
                      </table>
                    </div>
                  )}
                </div>
              </div>
            ) : null}
            {parseFailed && (
              <div className="flex gap-2 mt-3" style={{ background: 'rgba(224,163,58,.1)', border: '1px solid rgba(217, 119, 6, 0.2)', borderRadius: 'var(--r-md)', padding: '10px 14px', color: 'var(--warn)', fontSize: 13 }}>
                <AlertTriangle size={15} /><span><strong>{result!.rows_parsed} rows found but 0 could be parsed.</strong> Bank detected: <strong>{result!.bank_detected}</strong></span>
              </div>
            )}
            {pwPrompt && pendingFile && (
              <form
                onSubmit={e => { e.preventDefault(); if (pwInput) upload(pendingFile, pwInput) }}
                className="mt-3"
                style={{ background: 'var(--surface-2)', border: '1px solid var(--hairline)', borderRadius: 'var(--r-md)', padding: 14 }}
              >
                <div style={{ fontSize: 13, fontWeight: 600, marginBottom: 6 }}>🔒 This statement is password-protected</div>
                <div style={{ fontSize: 12, color: 'var(--text-2)', marginBottom: 8 }}>{pendingFile.name}</div>
                <input
                  className="form-input" type="password" autoFocus value={pwInput}
                  onChange={e => setPwInput(e.target.value)} placeholder="Statement password"
                />
                {pwPrompt.incorrect && <div className="text-error" style={{ fontSize: 12, marginTop: 4 }}>Incorrect password — try again.</div>}
                <label style={{ display: 'flex', alignItems: 'center', gap: 6, fontSize: 12, margin: '8px 0' }}>
                  <input type="checkbox" checked={savePw} onChange={e => setSavePw(e.target.checked)} />
                  Save this password for future statements &amp; Gmail sync
                </label>
                <div style={{ display: 'flex', gap: 8 }}>
                  <button className="btn btn-primary" disabled={loading || !pwInput}>{loading ? 'Unlocking…' : 'Unlock & import'}</button>
                  <button type="button" className="btn btn-secondary" onClick={() => { setPwPrompt(null); setPendingFile(null); setPwInput('') }}>Cancel</button>
                </div>
              </form>
            )}
            {error && (
              <div className="flex items-center gap-2 mt-3 text-error" style={{ flexWrap: 'wrap' }}>
                <AlertTriangle size={14} />{error}
                <CopyButton text={error} label="Copy" />
              </div>
            )}
          </div>
        ) : tab === 'email' ? (
          <div className="card">
            <h3 style={{ fontSize: 16, fontWeight: 600, marginBottom: 8 }}>Automated Gmail Statement Sync</h3>
            <p style={{ fontSize: 13, color: 'var(--text-2)', marginBottom: 16 }}>
              Connect your Gmail using a Google App Password. Passwords are <strong>encrypted at rest (AES-256-GCM)</strong> and isolated per user via Row-Level Security.
            </p>

            {emailMsg && <p className="text-success mb-3" style={{ fontSize: 13 }}>{emailMsg}</p>}
            {error && (
              <div className="flex items-center gap-2 mb-3 text-error" style={{ fontSize: 13, flexWrap: 'wrap' }}>
                <span>{error}</span>
                <CopyButton text={error} label="Copy" />
              </div>
            )}
            {emailConfigLoading && <p role="status">Loading email connection…</p>}
            {emailConfigError && <div role="alert">{emailConfigError} <button className="btn btn-secondary" onClick={() => { setEmailConfigLoading(true); void fetchEmailConfig() }}>Retry</button></div>}
            {emailProgressError && <p role="alert" style={{ color: 'var(--warn)' }}>{emailProgressError}</p>}
            {result?.type === 'email' && <p role="status" style={{ fontSize: 13 }}>{result.message}. Live progress appears below.</p>}
            {emailStarting && !emailRunning && <div role="status"><p>Starting email sync…</p><progress aria-label="Starting email sync" style={{ width: '100%', accentColor: 'var(--brand)' }} /></div>}

            {latestRun && (
              <div role="status" aria-live="polite" style={{ background: 'var(--surface-2)', padding: 16, borderRadius: 8, marginBottom: 16, fontSize: 12 }}>
                <div className="flex items-center gap-2" style={{ justifyContent: 'space-between', flexWrap: 'wrap' }}>
                  <strong style={{ fontSize: 13 }}>
                    Email sync:{' '}
                    <span style={{ color: latestRun.status === 'ok' ? 'var(--income)' : latestRun.status === 'error' ? 'var(--expense)' : 'var(--warn)' }}>
                      {latestRun.status === 'running'
                        ? ({ connecting: 'Connecting to mailbox…', searching: 'Finding emails…', fetching: 'Downloading emails…', processing: 'Importing transactions…' }[latestRun.phase ?? 'connecting'] ?? 'Syncing…')
                        : latestRun.status === 'ok' ? (latestRun.errors?.length ? 'Finished with issues' : 'Complete') : 'Failed'}
                    </span>
                  </strong>
                  <div style={{ display: 'flex', gap: 6 }}>
                    <CopyButton text={runSummary(latestRun)} label="Copy details" />
                    <button className="btn btn-secondary btn-sm" onClick={fetchLatestRun}>Refresh</button>
                  </div>
                </div>
                <progress
                  aria-label="Email scan progress"
                  max={100}
                  value={latestRun.status === 'ok' ? 100 : latestRun.messages_total ? Math.min(latestRun.status === 'running' ? 99 : 100, latestRun.messages_scanned / latestRun.messages_total * 100) : undefined}
                  style={{ width: '100%', height: 12, marginTop: 12, accentColor: 'var(--brand)' }}
                />
                <div style={{ marginTop: 8 }}>
                  {latestRun.messages_scanned}{latestRun.messages_total != null ? ` of ${latestRun.messages_total}` : ''} emails scanned
                  {latestRun.updated_at && ` · Updated ${new Date(latestRun.updated_at).toLocaleTimeString()}`}
                </div>
                <div style={{ color: 'var(--text-2)', marginTop: 6 }}>
                  {latestRun.messages_scanned} emails scanned · {latestRun.attachments_seen} attachments · {latestRun.txns_imported} imported · {latestRun.txns_skipped} skipped
                </div>
                {latestRun.messages_scanned === 0 && latestRun.status === 'ok' && (
                  <div style={{ color: 'var(--warn)', marginTop: 6 }}>
                    No new emails matched this scan. If you expected transactions, check the mailbox folder and filters.
                  </div>
                )}
                {latestRun.has_more && latestRun.status !== 'running' && <p style={{ color: 'var(--warn)', marginTop: 8 }}>More emails remain. Sync again to continue; automatic sync will also continue while enabled.</p>}
                {latestRun.error && <div style={{ color: 'var(--expense)', marginTop: 6 }}>{latestRun.error}</div>}
                {latestRun.errors?.length > 0 && (
                  <ul style={{ margin: '6px 0 0', paddingLeft: 16, color: 'var(--text-2)' }}>
                    {latestRun.errors.map((e, i) => (
                      <li key={i}>[{e.stage}] {e.item}: {e.detail}</li>
                    ))}
                  </ul>
                )}
              </div>
            )}

            {emailConfig && !editingCreds ? (
              <div style={{ background: 'var(--surface-2)', padding: 14, borderRadius: 8, marginBottom: 16 }}>
                <div style={{ fontWeight: 600, fontSize: 14 }}>Connected Email: {emailConfig.email_address}</div>
                <div style={{ fontSize: 12, color: 'var(--text-2)', marginTop: 4 }}>Server: {emailConfig.imap_server} • Folder: {emailConfig.imap_folder ?? '[Gmail]/All Mail'} • Alert emails: {emailConfig.parse_txn_emails === false ? 'off' : 'on'} • AES-256-GCM</div>
                <div className="flex items-center gap-2" style={{ fontSize: 12, color: 'var(--income)', marginTop: 6 }}>
                  <CheckCircle size={14} />
                  <span>App Password on file: <strong>•••• •••• •••• ••••</strong></span>
                </div>
                <div style={{ fontSize: 12, color: 'var(--text-2)', marginTop: 4 }}>
                  Statement password: {emailConfig.has_pdf_password ? 'set' : 'not set'}
                </div>
                {emailConfig.last_synced_at
                  ? <div style={{ fontSize: 12, color: 'var(--text-muted)', marginTop: 4 }}>Last Synced: {emailConfig.last_synced_at}</div>
                  : <div style={{ fontSize: 12, color: 'var(--warn)', marginTop: 4 }}>Not yet synced — a full mailbox scan will run on next sync</div>}

                <div style={{ display: 'flex', gap: 8, marginTop: 12, flexWrap: 'wrap' }}>
                  <button className="btn btn-primary" onClick={syncEmailNow} disabled={loading || emailStarting || emailRunning}>{emailRunning ? 'Sync in progress…' : emailStarting ? 'Starting…' : 'Sync Email Now'}</button>
                  <button className="btn btn-secondary" disabled={emailRunning || emailStarting} onClick={() => { setEditingCreds(true); setEmailInput(emailConfig.email_address); setAppPasswordInput(''); setPdfPasswordInput(''); setError(''); setEmailMsg('') }}>Update Key</button>
                  <button className="btn btn-danger" disabled={emailRunning || emailStarting} onClick={deleteEmailConfig}>Disconnect</button>
                </div>
              </div>
            ) : (
              <form onSubmit={e => { e.preventDefault(); saveEmailConfig() }}>
                {hasExistingKey && (
                  <p style={{ fontSize: 12, color: 'var(--text-2)', marginBottom: 12 }}>
                    A key is already stored. Enter a new App Password to rotate it — saving a new key triggers a full rescan of all your transactions. Leave it blank to keep the current key.
                  </p>
                )}
                <div className="form-group">
                  <label className="form-label">Gmail Address</label>
                  <input className="form-input" value={emailInput} onChange={e => setEmailInput(e.target.value)} required placeholder="yourname@gmail.com" />
                </div>
                <div className="form-group">
                  <label className="form-label">Google App Password (16-chars)</label>
                  <input className="form-input" type="password" value={appPasswordInput} onChange={e => setAppPasswordInput(e.target.value)} required={!hasExistingKey} placeholder={hasExistingKey ? 'Leave blank to keep current key' : 'abcd efgh ijkl mnop'} />
                  <div style={{ fontSize: 12, color: 'var(--text-muted)', marginTop: 4 }}>Generate at myaccount.google.com/apppasswords</div>
                </div>
                <div className="form-group">
                  <label className="form-label">IMAP Folder</label>
                  <input className="form-input" value={folderInput} onChange={e => setFolderInput(e.target.value)} placeholder="[Gmail]/All Mail" />
                  <div style={{ fontSize: 12, color: 'var(--text-muted)', marginTop: 4 }}>Default scans all mail — statement emails are usually auto-archived out of the inbox.</div>
                </div>
                <div className="form-group">
                  <label className="form-label">Statement Password (Optional)</label>
                  <input className="form-input" type="password" value={pdfPasswordInput} onChange={e => setPdfPasswordInput(e.target.value)} placeholder={emailConfig?.has_pdf_password ? 'Leave blank to keep current' : 'Password for encrypted PDF e-statements'} />
                </div>
                <label style={{ display: 'flex', alignItems: 'flex-start', gap: 8, fontSize: 12, margin: '4px 0 12px' }}>
                  <input type="checkbox" checked={parseTxnEmails} onChange={e => setParseTxnEmails(e.target.checked)} style={{ marginTop: 2 }} />
                  <span>Also import <strong>transaction alert emails</strong> (e.g. "₹450 debited at SWIGGY") — not just attached statements.</span>
                </label>
                <button className="btn btn-primary btn-full btn-lg" disabled={loading || emailConfigLoading}>{loading ? 'Encrypting & Saving…' : hasExistingKey ? 'Save New Key & Rescan' : 'Save Encrypted Config'}</button>
                {editingCreds && (
                  <button type="button" className="btn btn-secondary btn-full" style={{ marginTop: 8 }} onClick={() => { setEditingCreds(false); setAppPasswordInput(''); setPdfPasswordInput(''); setError('') }}>Cancel</button>
                )}
              </form>
            )}
          </div>
        ) : (
          <div className="card">
            <form onSubmit={addManual}>
              <div className="form-group"><label className="form-label">Description</label><input className="form-input" value={desc} onChange={e => setDesc(e.target.value)} required placeholder="e.g. Salary, Rent" /></div>
              <div style={{ display: 'flex', gap: 10 }}>
                <div className="form-group" style={{ flex: 1 }}><label className="form-label">Amount</label><input className="form-input" type="number" step="0.01" value={amount} onChange={e => setAmount(e.target.value)} required /></div>
                <div className="form-group" style={{ flex: 1 }}>
                  <label className="form-label">Type</label>
                  <select className="form-input" value={direction} onChange={e => setDirection(e.target.value as 'debit' | 'credit')}>
                    <option value="debit">Expense</option><option value="credit">Income</option>
                  </select>
                </div>
              </div>
              <div style={{ display: 'flex', gap: 10 }}>
                <div className="form-group" style={{ flex: 1 }}><label className="form-label">Date</label><input className="form-input" type="date" value={txnDate} onChange={e => setTxnDate(e.target.value)} required /></div>
                <div className="form-group" style={{ flex: 1 }}><label className="form-label">Value Date</label><input className="form-input" type="date" value={valueDate} onChange={e => setValueDate(e.target.value)} required /></div>
              </div>
              <div className="form-group"><label className="form-label">Category</label><input className="form-input" value={category} onChange={e => setCategory(e.target.value)} placeholder="e.g. Food & Dining" /></div>
              <div className="form-group"><label className="form-label">Notes</label><textarea className="form-input" rows={2} value={notes} onChange={e => setNotes(e.target.value)} /></div>
              {result?.type === 'manual' && <p className="text-success mb-3">Transaction added successfully!</p>}
              {error && (
                <div className="flex items-center gap-2 mb-3 text-error" style={{ flexWrap: 'wrap' }}>
                  <span>{error}</span>
                  <CopyButton text={error} label="Copy" />
                </div>
              )}
              <button className="btn btn-primary btn-full btn-lg" disabled={loading}><Plus size={16} /> {loading ? 'Adding…' : 'Add Transaction'}</button>
            </form>
          </div>
        )}
      </div>
    </div>
  )
}
