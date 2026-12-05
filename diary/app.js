(() => {
  'use strict';

  const DB_NAME = 'diary-private-v1';
  const DB_VERSION = 1;
  const STORE = 'notes';
  const META = 'settings';
  const KDF_ROUNDS = 310000;
  const MAX_FILE_BYTES = 30 * 1024 * 1024;
  const TEXT_EXTENSIONS = new Set(['json','txt','md','markdown','csv','html','htm','xml','yaml','yml','log','rtf']);
  const $ = id => document.getElementById(id);
  const gate = $('gate');
  const notebook = $('notebook');
  const dbPromise = openDatabase();
  let key = null;
  let notes = [];
  let selectedId = null;
  let saveTimer = null;
  let lockTimer = null;
  let inactivityTimer = null;
  let toastTimer = null;
  let saveQueue = Promise.resolve();

  function openDatabase() {
    return new Promise((resolve, reject) => {
      const request = indexedDB.open(DB_NAME, DB_VERSION);
      request.onupgradeneeded = () => {
        const db = request.result;
        if (!db.objectStoreNames.contains(STORE)) db.createObjectStore(STORE, { keyPath: 'id' });
        if (!db.objectStoreNames.contains(META)) db.createObjectStore(META, { keyPath: 'key' });
      };
      request.onsuccess = () => resolve(request.result);
      request.onerror = () => reject(request.error);
    });
  }
  function tx(db, store, mode, action) {
    return new Promise((resolve, reject) => {
      const transaction = db.transaction(store, mode);
      const request = action(transaction.objectStore(store));
      transaction.oncomplete = () => resolve(request?.result);
      transaction.onerror = () => reject(transaction.error);
      transaction.onabort = () => reject(transaction.error || new Error('Storage operation was interrupted.'));
    });
  }
  const getMeta = async name => tx(await dbPromise, META, 'readonly', store => store.get(name));
  const setMeta = async (name, value) => tx(await dbPromise, META, 'readwrite', store => store.put({ key:name, value }));
  const allRows = async () => tx(await dbPromise, STORE, 'readonly', store => store.getAll());
  const putRow = async row => tx(await dbPromise, STORE, 'readwrite', store => store.put(row));
  const removeRow = async id => tx(await dbPromise, STORE, 'readwrite', store => store.delete(id));

  const b64 = bytes => {
    let binary = '';
    const data = new Uint8Array(bytes);
    for (let i = 0; i < data.length; i += 0x8000) binary += String.fromCharCode(...data.subarray(i, i + 0x8000));
    return btoa(binary);
  };
  const fromB64 = value => Uint8Array.from(atob(value), ch => ch.charCodeAt(0));
  const toHex = bytes => [...new Uint8Array(bytes)].map(value => value.toString(16).padStart(2,'0')).join('');
  const fromHex = value => Uint8Array.from(value.match(/.{2}/g) || [], part => parseInt(part,16));
  function randomId() { return crypto.randomUUID ? crypto.randomUUID() : `${Date.now()}-${toHex(crypto.getRandomValues(new Uint8Array(12)))}`; }
  async function deriveKey(passphrase, salt) {
    const material = await crypto.subtle.importKey('raw', new TextEncoder().encode(passphrase), 'PBKDF2', false, ['deriveKey']);
    return crypto.subtle.deriveKey({ name:'PBKDF2', salt, iterations:KDF_ROUNDS, hash:'SHA-256' }, material, { name:'AES-GCM', length:256 }, false, ['encrypt','decrypt']);
  }
  async function encryptPayload(payload, secret=key) {
    const iv = crypto.getRandomValues(new Uint8Array(12));
    const plain = new TextEncoder().encode(JSON.stringify(payload));
    const ciphertext = await crypto.subtle.encrypt({ name:'AES-GCM', iv }, secret, plain);
    return { iv: b64(iv), ciphertext };
  }
  async function decryptPayload(row, secret=key) {
    const plain = await crypto.subtle.decrypt({ name:'AES-GCM', iv:fromB64(row.iv) }, secret, row.ciphertext);
    return JSON.parse(new TextDecoder().decode(plain));
  }
  function formatDate(value) {
    return new Intl.DateTimeFormat(undefined, { dateStyle:'medium' }).format(new Date(value || Date.now()));
  }
  function setGateMode(isNew) {
    $('gateTitle').innerHTML = isNew ? 'A quiet place<br>for your notes.' : 'Welcome<br>back.';
    $('gateCopy').textContent = isNew ? 'Encrypted on this phone. No account, no cloud, no audience.' : 'Your notebook is locked. Enter your passphrase to open it.';
    $('passLabel').textContent = isNew ? 'Create a passphrase' : 'Passphrase';
    $('passphrase').placeholder = isNew ? 'At least 10 characters' : 'Your notebook passphrase';
    $('passphrase').autocomplete = isNew ? 'new-password' : 'current-password';
    $('confirmLabel').hidden = !isNew;
    $('confirmPass').hidden = !isNew;
    $('confirmPass').required = isNew;
    $('unlockButton').innerHTML = isNew ? 'Create private notebook <span aria-hidden="true">↗</span>' : 'Unlock notebook <span aria-hidden="true">↗</span>';
    $('gateNotice').textContent = isNew ? 'Your passphrase cannot be reset. If you forget it, encrypted notes cannot be recovered. Keep it safe.' : 'The passphrase is never saved. Your notebook can only be opened with it.';
    $('restoreButton').hidden = false;
    $('gateStatus').textContent = '';
  }
  async function initialize() {
    try {
      const saved = await getMeta('salt');
      setGateMode(!saved);
      if ('serviceWorker' in navigator && location.protocol.startsWith('http')) navigator.serviceWorker.register('./sw.js').catch(() => {});
      if (navigator.storage?.persist) navigator.storage.persist().catch(() => {});
    } catch (error) {
      $('gateStatus').textContent = 'This browser could not open private local storage. Try a current version of Chrome.';
    }
  }
  function showError(message) { $('gateStatus').textContent = message; }
  async function unlockOrCreate(event) {
    event.preventDefault();
    const pass = $('passphrase').value;
    const existing = await getMeta('salt');
    $('unlockButton').disabled = true;
    showError(existing ? 'Unlocking…' : 'Creating your encrypted notebook…');
    try {
      if (existing) {
        key = await deriveKey(pass, fromHex(existing.value));
        const rows = await allRows();
        notes = await Promise.all(rows.map(async row => ({ ...await decryptPayload(row), id:row.id, updated:row.updated })));
      } else {
        if (pass.length < 10) throw new Error('Use a passphrase with at least 10 characters.');
        if (pass !== $('confirmPass').value) throw new Error('Those passphrases do not match.');
        const salt = crypto.getRandomValues(new Uint8Array(16));
        key = await deriveKey(pass, salt);
        await setMeta('salt', toHex(salt));
        await setMeta('version', 1);
        notes = [];
      }
      $('passphrase').value = ''; $('confirmPass').value = '';
      gate.hidden = true; notebook.hidden = false; $('topActions').hidden = false;
      renderList(); showEmpty(); resetInactivity();
      $('searchInput').focus({preventScroll:true});
      if (navigator.storage?.estimate) {
        const estimate = await navigator.storage.estimate();
        if (estimate.quota && estimate.usage / estimate.quota > .8) notify('Storage is getting full. Make an encrypted backup soon.');
      }
    } catch (error) {
      key = null; showError(error?.name === 'OperationError' ? 'That passphrase did not unlock this notebook.' : (error.message || 'Unable to open the notebook.'));
    } finally { $('unlockButton').disabled = false; }
  }
  async function lock() {
    if (saveTimer) { clearTimeout(saveTimer); await saveCurrent(); }
    await saveQueue;
    key = null; notes = []; selectedId = null;
    notebook.hidden = true; $('topActions').hidden = true; gate.hidden = false;
    $('searchInput').value = ''; $('gateStatus').textContent = '';
    const salt = await getMeta('salt'); setGateMode(!salt);
    $('passphrase').focus({preventScroll:true});
  }
  function resetInactivity() {
    clearTimeout(inactivityTimer);
    if (key) inactivityTimer = setTimeout(lock, 10 * 60 * 1000);
  }
  function showEmpty() {
    const hasSelection = Boolean(selectedId && notes.some(note => note.id === selectedId));
    $('emptyState').hidden = hasSelection;
    $('noteView').hidden = !hasSelection;
    if (!hasSelection) selectedId = null;
  }
  function currentNote() { return notes.find(note => note.id === selectedId) || null; }
  function renderList() {
    const list = $('noteList');
    const query = $('searchInput').value.trim().toLocaleLowerCase();
    const filtered = notes.filter(note => !query || `${note.title}\n${note.text || ''}`.toLocaleLowerCase().includes(query)).sort((a,b) => b.updated - a.updated);
    $('noteCount').textContent = `${notes.length.toLocaleString()} ${notes.length === 1 ? 'note' : 'notes'} · stored only on this device`;
    $('searchCount').textContent = query ? `${filtered.length} found` : '';
    if (!filtered.length) {
      list.innerHTML = `<div class="${notes.length ? 'no-results' : 'empty-list'}">${notes.length ? 'No notes match that search.' : 'Your notebook is empty. Import your saved files or write a first note.'}</div>`;
      showEmpty(); return;
    }
    list.innerHTML = filtered.map(note => `<button class="note-card${note.id === selectedId ? ' active' : ''}" data-id="${escapeHtml(note.id)}" type="button"><span class="note-card-title">${escapeHtml(note.title || 'Untitled note')}</span><span class="note-card-date">${escapeHtml(formatDate(note.updated))}</span><span class="note-card-preview">${escapeHtml((note.text || note.attachmentHint || 'Attached file').slice(0,150))}</span>${note.sourceName ? '<span class="source-pill">IMPORTED</span>' : ''}</button>`).join('');
    list.querySelectorAll('.note-card').forEach(button => button.addEventListener('click', () => selectNote(button.dataset.id)));
    showEmpty();
  }
  function escapeHtml(value) { return String(value).replace(/[&<>"']/g, char => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[char])); }
  function selectNote(id) {
    saveCurrent(); selectedId = id;
    const note = currentNote(); if (!note) return;
    $('noteDate').textContent = formatDate(note.updated);
    $('noteSource').textContent = note.sourceName ? `From ${note.sourceName}` : 'Private note';
    $('titleInput').value = note.title || '';
    $('bodyInput').value = note.text || '';
    $('bodyInput').readOnly = Boolean(note.attachmentOnly);
    $('bodyInput').placeholder = note.attachmentOnly ? 'This file is saved privately as an encrypted attachment.' : 'Start writing…';
    $('downloadButton').hidden = !note.originalB64;
    $('saveState').textContent = note.attachmentOnly ? 'Original file encrypted on this device' : 'Saved on this device';
    renderList(); resetInactivity();
  }
  function updateCurrent(field, value) {
    const note = currentNote(); if (!note || note.attachmentOnly) return;
    note[field] = value; note.updated = Date.now();
    $('noteDate').textContent = formatDate(note.updated);
    $('saveState').textContent = 'Saving…';
    renderList(); clearTimeout(saveTimer); saveTimer = setTimeout(saveCurrent, 450); resetInactivity();
  }
  async function saveCurrent() {
    clearTimeout(saveTimer); saveTimer = null;
    const note = currentNote(); if (!note || !key) return saveQueue;
    const noteId = note.id;
    const savedVersion = note.updated;
    const payload = stripUi(note);
    const secret = key;
    saveQueue = saveQueue.catch(() => {}).then(async () => {
      try {
        const encrypted = await encryptPayload(payload, secret);
        await putRow({ id:noteId, ...encrypted, updated:savedVersion });
        if (selectedId === noteId) $('saveState').textContent = 'Saved on this device';
      } catch {
        if (selectedId === noteId) $('saveState').textContent = 'Could not save — check device storage';
      }
      const latest = notes.find(item => item.id === noteId);
      if (latest && latest.updated !== savedVersion && selectedId === noteId) {
        clearTimeout(saveTimer); saveTimer = setTimeout(saveCurrent, 0);
      }
    });
    return saveQueue;
  }
  function stripUi(note) {
    const {id, updated, ...payload} = note;
    return payload;
  }
  function createNote() {
    const note = { id:randomId(), title:'', text:'', created:Date.now(), updated:Date.now(), sourceName:'', originalB64:'', attachmentOnly:false };
    notes.unshift(note); selectedId = note.id; saveCurrent(); renderList(); selectNote(note.id); $('titleInput').focus();
  }
  async function deleteCurrent() {
    const note = currentNote(); if (!note) return;
    if (!confirm(`Delete “${note.title || 'Untitled note'}” from this device? This cannot be undone.`)) return;
    await removeRow(note.id); notes = notes.filter(item => item.id !== note.id); selectedId = null; renderList(); showEmpty(); notify('Note deleted from this device.');
  }
  function extension(name) { return (name.split('.').pop() || '').toLowerCase(); }
  function safeText(bytes) { return new TextDecoder('utf-8', { fatal:false }).decode(bytes).replace(/^\uFEFF/, ''); }
  async function makeImportedNote(file) {
    if (file.size > MAX_FILE_BYTES) throw new Error(`${file.name} is larger than 30 MB. Import it separately or split it first.`);
    const bytes = new Uint8Array(await file.arrayBuffer());
    const ext = extension(file.name);
    const textLike = TEXT_EXTENSIONS.has(ext) || file.type.startsWith('text/');
    const record = { id:randomId(), title:file.name.replace(/\.[^.]+$/, '') || file.name, text:'', created:file.lastModified || Date.now(), updated:Date.now(), sourceName:file.name, originalB64:b64(bytes), mime:file.type || 'application/octet-stream', attachmentOnly:!textLike, attachmentHint:'' };
    if (textLike) {
      let text = safeText(bytes);
      if (ext === 'json') {
        try { text = JSON.stringify(JSON.parse(text), null, 2); }
        catch { record.attachmentHint = 'JSON file (could not format; showing original text).'; }
      } else if (ext === 'rtf') {
        record.attachmentHint = 'RTF imported as text; formatting may not be preserved.';
      }
      record.text = text;
    } else {
      record.attachmentHint = `${file.name} · ${prettySize(file.size)} · encrypted attachment`;
      record.text = `${file.name}\n\nThis file format is preserved as an encrypted attachment. Its contents are not searchable here. Use “Download original” to open it in another app.`;
    }
    return record;
  }
  const prettySize = size => size < 1024*1024 ? `${Math.max(1,Math.round(size/1024))} KB` : `${(size/1024/1024).toFixed(1)} MB`;
  async function importFiles(fileList) {
    const files = [...fileList]; if (!files.length) return;
    $('progressWrap').hidden = false; $('progressLabel').textContent = 'Encrypting files on this device…';
    $('progressNumber').textContent = `0 / ${files.length.toLocaleString()}`; $('progressBar').style.width = '0%';
    let done = 0, failed = 0;
    for (const file of files) {
      try {
        resetInactivity();
        const note = await makeImportedNote(file);
        const encrypted = await encryptPayload(stripUi(note));
        await putRow({id:note.id, ...encrypted, updated:note.updated});
        notes.push(note);
      } catch (error) { failed++; console.warn('Could not import a file', file.name, error); }
      done++;
      $('progressNumber').textContent = `${done.toLocaleString()} / ${files.length.toLocaleString()}`;
      $('progressBar').style.width = `${Math.round(done / files.length * 100)}%`;
    }
    $('progressWrap').hidden = true; renderList();
    if (notes.length) selectNote(notes[notes.length - 1].id);
    notify(`${(done-failed).toLocaleString()} file${done-failed === 1 ? '' : 's'} imported${failed ? ` · ${failed} failed` : ''}.`);
  }
  function downloadOriginal() {
    const note = currentNote(); if (!note?.originalB64) return;
    const blob = new Blob([fromB64(note.originalB64)], {type:note.mime || 'application/octet-stream'});
    const url = URL.createObjectURL(blob); const a = document.createElement('a');
    a.href = url; a.download = note.sourceName || 'note'; a.click(); setTimeout(() => URL.revokeObjectURL(url), 1500);
  }
  async function exportBackup() {
    if (saveTimer) await saveCurrent();
    const rows = await allRows();
    const salt = await getMeta('salt');
    const backup = { format:'diary-encrypted-backup', version:1, created:new Date().toISOString(), kdf:{name:'PBKDF2-SHA-256',iterations:KDF_ROUNDS,salt:salt.value}, records:rows.map(row => ({id:row.id,iv:row.iv,ciphertext:b64(row.ciphertext),updated:row.updated})) };
    const blob = new Blob([JSON.stringify(backup)], {type:'application/json'});
    const url = URL.createObjectURL(blob); const a = document.createElement('a'); a.href=url; a.download=`diary-encrypted-backup-${new Date().toISOString().slice(0,10)}.json`; a.click(); setTimeout(()=>URL.revokeObjectURL(url),1500);
    notify('Encrypted backup downloaded. Keep it somewhere private.');
  }
  async function restoreBackup(file) {
    if (!file) return;
    try {
      const backup = JSON.parse(await file.text());
      if (backup.format !== 'diary-encrypted-backup' || backup.version !== 1 || !Array.isArray(backup.records) || !backup.kdf?.salt) throw new Error('This does not look like a Diary backup.');
      const passphrase = prompt('Enter the passphrase used when this backup was created:');
      if (!passphrase) return;
      const backupKey = await deriveKey(passphrase, fromHex(backup.kdf.salt));
      const decoded = [];
      for (const record of backup.records) {
        const payload = await decryptPayload({iv:record.iv,ciphertext:fromB64(record.ciphertext)}, backupKey);
        decoded.push({id:randomId(), updated:record.updated || Date.now(), payload});
      }
      if (!key) {
        const salt = crypto.getRandomValues(new Uint8Array(16)); key = await deriveKey(passphrase, salt); await setMeta('salt',toHex(salt)); await setMeta('version',1);
        gate.hidden = true; notebook.hidden = false; $('topActions').hidden = false;
      }
      for (const item of decoded) {
        const encrypted = await encryptPayload(item.payload);
        await putRow({id:item.id,...encrypted,updated:item.updated});
        notes.push({...item.payload,id:item.id,updated:item.updated});
      }
      renderList(); if (notes.length) selectNote(notes[notes.length-1].id);
      notify(`${decoded.length.toLocaleString()} notes restored and encrypted on this device.`);
    } catch (error) { showError(error?.name === 'OperationError' ? 'That passphrase does not match this backup.' : error.message || 'Could not restore that backup.'); }
    finally { $('fileInput').value = ''; }
  }
  function notify(message) {
    const toast = $('toast'); toast.textContent = message; toast.classList.add('show'); clearTimeout(toastTimer); toastTimer = setTimeout(()=>toast.classList.remove('show'),3400);
  }
  $('unlockForm').addEventListener('submit', unlockOrCreate);
  $('lockButton').addEventListener('click', lock);
  $('newButton').addEventListener('click', createNote);
  $('deleteButton').addEventListener('click', deleteCurrent);
  $('titleInput').addEventListener('input', event => updateCurrent('title',event.target.value));
  $('bodyInput').addEventListener('input', event => updateCurrent('text',event.target.value));
  $('searchInput').addEventListener('input',renderList);
  $('fileInput').addEventListener('change',event => importFiles(event.target.files).finally(()=>event.target.value=''));
  $('folderInput').addEventListener('change',event => importFiles(event.target.files).finally(()=>event.target.value=''));
  $('importButton').addEventListener('click',()=>$('fileInput').click());
  $('emptyImportButton').addEventListener('click',()=>$('fileInput').click());
  $('folderButton').addEventListener('click',()=>$('folderInput').click());
  $('downloadButton').addEventListener('click',downloadOriginal);
  $('backupButton').addEventListener('click',exportBackup);
  $('backupFooterButton').addEventListener('click',exportBackup);
  $('restoreButton').addEventListener('click',()=>{const input=document.createElement('input');input.type='file';input.accept='.json,application/json';input.onchange=()=>restoreBackup(input.files?.[0]);input.click();});
  document.addEventListener('keydown',event=>{
    if(event.key==='/' && key && !['INPUT','TEXTAREA'].includes(document.activeElement.tagName)){event.preventDefault();$('searchInput').focus();}
    if((event.ctrlKey||event.metaKey)&&event.key.toLowerCase()==='s'){event.preventDefault();saveCurrent();}
  });
  ['pointerdown','keydown','touchstart'].forEach(name=>document.addEventListener(name,resetInactivity,{passive:true}));
  document.addEventListener('visibilitychange',()=>{
    clearTimeout(lockTimer);
    if(document.hidden && key) lockTimer=setTimeout(lock,2*60*1000);
    else if(!document.hidden) resetInactivity();
  });
  window.addEventListener('beforeunload',()=>{if(saveTimer)saveCurrent();});
  initialize();
})();
