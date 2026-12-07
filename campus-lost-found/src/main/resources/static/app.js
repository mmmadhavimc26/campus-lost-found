const $ = selector => document.querySelector(selector);
const state = {
  user: null,
  accountStatus: 'loading',
  lastUserId: null,
  auth: {googleEnabled: false, demoEnabled: false},
  view: 'browse',
  kind: 'ALL',
  reports: [],
  csrf: null,
  claimId: null,
  editId: null,
  deleteId: null,
  options: null,
  myReportIds: new Set()
};

function label(value) {
  return value.toLowerCase().split('_').map(word => word[0].toUpperCase() + word.slice(1)).join(' ');
}

function element(tag, className, text) {
  const result = document.createElement(tag);
  if (className) result.className = className;
  if (text !== undefined) result.textContent = text;
  return result;
}

function total(number, noun) {
  return `${number} ${noun}${number === 1 ? '' : 's'}`;
}

function showMessage(text) {
  $('#message-text').textContent = text;
  $('#message').hidden = false;
}

async function loadToken() {
  const response = await fetch('/api/csrf', {cache: 'no-store'});
  if (!response.ok) throw new Error('Could not start a session. Refresh the page and try again.');
  state.csrf = await response.json();
}

function requestLogin() {
  if (state.user) state.lastUserId = state.user.id;
  state.user = null;
  state.accountStatus = 'ready';
  state.csrf = null;
  renderAccount();
  $('#auth-dialog .form-error').textContent = 'Your session ended. Sign in again to continue. Your form is still here.';
  if (!$('#auth-dialog').open) openDialog('auth-dialog');
}

async function api(path, options = {}, csrfRetried = false) {
  const headers = {...options.headers};
  const write = options.method && options.method !== 'GET';
  if (options.body && !(options.body instanceof URLSearchParams)) {
    headers['Content-Type'] = 'application/json';
  }
  if (write) {
    if (!state.csrf) await loadToken();
    headers[state.csrf.headerName] = state.csrf.token;
  }
  const response = await fetch('/api' + path, {...options, headers});
  if (response.status === 204) return null;
  const data = await response.json().catch(() => ({message: 'Could not read the server response.'}));
  if (response.status === 403 && data.code === 'CSRF_INVALID' && write && !csrfRetried) {
    await loadToken();
    return api(path, options, true);
  }
  if (response.status === 401) {
    requestLogin();
    throw new Error('Your session ended. Sign in again, then submit the form. Your details have been kept.');
  }
  if (!response.ok) throw new Error(data.message || `Request failed (${response.status}).`);
  return data;
}

function openDialog(id) {
  $('#' + id).showModal();
}

async function loadAccount() {
  try {
    const response = await fetch('/api/me', {cache: 'no-store', credentials: 'same-origin'});
    if (response.status === 401) {
      state.user = null;
    } else {
      if (!response.ok) throw new Error('Could not check your account. Please try again.');
      state.user = await response.json();
      state.lastUserId = state.user.id;
    }
    state.accountStatus = 'ready';
    renderAccount();
  } catch (error) {
    state.accountStatus = 'error';
    renderAccount();
    throw error;
  }
}

function saveSignInDraft() {
  const id = ['report-dialog', 'claim-dialog', 'edit-dialog'].find(dialog => $('#' + dialog).open);
  if (!id) return;
  const form = $('#' + id + ' form');
  const draft = {
    dialog: id,
    userId: state.user ? state.user.id : state.lastUserId,
    fields: Object.fromEntries(new FormData(form)),
    claimId: state.claimId,
    editId: state.editId,
    claimTitle: $('#claim-item').textContent
  };
  sessionStorage.setItem('campus-signin-draft', JSON.stringify(draft));
}

function restoreSignInDraft() {
  const saved = sessionStorage.getItem('campus-signin-draft');
  sessionStorage.removeItem('campus-signin-draft');
  if (!saved) return;
  const draft = JSON.parse(saved);
  if (!state.user || draft.userId !== state.user.id) {
    showMessage('You signed in with a different account. Please start a new report or claim.');
    return;
  }
  if (!['report-dialog', 'claim-dialog', 'edit-dialog'].includes(draft.dialog)) return;
  const form = $('#' + draft.dialog + ' form');
  const fields = draft.fields;
  if (draft.dialog !== 'claim-dialog') {
    const prefix = draft.dialog === 'report-dialog' ? 'report' : 'edit';
    $('#' + prefix + '-category').value = fields.category;
    syncSubtypes(prefix + '-category', prefix + '-subtype', fields.subtype);
  }
  for (const [name, value] of Object.entries(fields)) {
    const input = form.elements.namedItem(name);
    if (input && typeof value === 'string') input.value = value;
  }
  state.claimId = draft.claimId;
  state.editId = draft.editId;
  $('#claim-item').textContent = draft.claimTitle;
  form.querySelector('.form-error').textContent = '';
  openDialog(draft.dialog);
  showMessage('You are signed in again. Your form is ready to submit.');
}

function requireLogin() {
  if (state.user) return true;
  if (state.accountStatus !== 'ready') {
    showMessage(state.accountStatus === 'loading'
      ? 'Checking your account. Please try again in a moment.'
      : 'Could not check your account. Use Retry sign-in check at the top of the page.');
    return false;
  }
  openDialog('auth-dialog');
  return false;
}

async function refreshMyReportIds() {
  if (!state.user) {
    state.myReportIds = new Set();
    return;
  }
  try {
    const mine = await api('/me/reports');
    state.myReportIds = new Set(mine.map(r => r.id));
  } catch {
    state.myReportIds = new Set();
  }
}

function renderAccount() {
  const container = $('#account');
  container.replaceChildren();
  if (!state.user) {
    if (state.accountStatus !== 'ready') {
      const checking = state.accountStatus === 'loading';
      const button = element('button', 'button secondary', checking ? 'Checking account…' : 'Retry sign-in check');
      button.disabled = checking;
      button.onclick = () => window.location.reload();
      container.append(button);
      return;
    }
    const button = element('button', 'button secondary', 'Sign in');
    button.onclick = () => openDialog('auth-dialog');
    container.append(button);
    return;
  }
  container.append(element('span', '', state.user.name + (state.user.role === 'ADMIN' ? ' (admin)' : '')));
  if (state.user.role === 'ADMIN') {
    const admin = element('a', 'link-button', 'Admin account');
    admin.href = '/admin.html';
    container.append(admin);
  }
  const button = element('button', 'link-button', 'Sign out');
  button.onclick = async () => {
    try {
      await api('/auth/logout', {method: 'POST'});
      state.user = null;
      state.lastUserId = null;
      state.myReportIds = new Set();
      try { sessionStorage.removeItem('campus-signin-draft'); } catch {}
      await loadToken();
      renderAccount();
      await setView('browse');
      showMessage('You have signed out.');
    } catch (error) {
      showMessage(error.message);
    }
  };
  container.append(button);
}

function syncSubtypes(categorySelectId, subtypeSelectId, preferredValue = null) {
  const catSelect = $('#' + categorySelectId);
  const subSelect = $('#' + subtypeSelectId);
  if (!catSelect || !subSelect || !state.options) return;
  const category = catSelect.value;
  const subtypes = (state.options.subtypesByCategory && state.options.subtypesByCategory[category]) || [];
  subSelect.replaceChildren(...subtypes.map(s => {
    const opt = element('option', '', label(s));
    opt.value = s;
    return opt;
  }));
  if (preferredValue && subtypes.includes(preferredValue)) {
    subSelect.value = preferredValue;
  } else if (subtypes.length > 0) {
    subSelect.value = subtypes[0];
  }
}

function openReportDialog() {
  if (!requireLogin()) return;
  const form = $('#report-form');
  form.reset();
  if (state.options && state.options.categories && state.options.categories.length > 0) {
    $('#report-category').value = state.options.categories[0];
  }
  syncSubtypes('report-category', 'report-subtype');
  form.querySelector('.form-error').textContent = '';
  openDialog('report-dialog');
}

async function startClaim(report, relatedLostId = null) {
  if (!requireLogin()) return;
  if (!report || report.kind !== 'FOUND' || report.status !== 'OPEN') return;
  if (state.user && state.myReportIds && state.myReportIds.has(report.id)) return;
  state.claimId = report.id;
  $('#claim-item').textContent = `${report.title} — Report #${report.id}`;
  $('#claim-form').reset();
  const linked = $('#claim-lost-report');
  const none = element('option', '', 'No linked report');
  none.value = '';
  linked.replaceChildren(none);
  $('#claim-form .form-error').textContent = '';
  openDialog('claim-dialog');
  try {
    const mine = await api('/me/reports');
    if (state.claimId !== report.id || !$('#claim-dialog').open) return;
    for (const lost of mine.filter(item => item.kind === 'LOST' && item.status === 'OPEN' && item.category === report.category)) {
      const option = element('option', '', `#${lost.id} — ${lost.title}`);
      option.value = String(lost.id);
      linked.append(option);
    }
    if (relatedLostId) linked.value = String(relatedLostId);
  } catch (error) {
    $('#claim-form .form-error').textContent = error.message;
  }
}

function startEdit(report) {
  if (!requireLogin()) return;
  state.editId = report.id;
  $('#edit-title-input').value = report.title;
  $('#edit-category').value = report.category;
  syncSubtypes('edit-category', 'edit-subtype', report.subtype);
  $('#edit-location').value = report.location;
  $('#edit-date').value = report.eventDate;
  $('#edit-description').value = report.description;
  $('#edit-form .form-error').textContent = '';
  openDialog('edit-dialog');
}

function confirmDelete(report) {
  if (!requireLogin()) return;
  state.deleteId = report.id;
  $('#confirm-text').textContent = `Are you sure you want to remove "${report.title}" (Report #${report.id})? It will no longer appear on the noticeboard or receive new matches.`;
  openDialog('confirm-dialog');
}

function renderReport(report, action = 'claim') {
  const row = element('article', 'report');
  const body = element('div', 'report-body');
  const heading = element('div', 'report-heading');
  heading.append(
    element('span', 'badge' + (report.kind === 'LOST' ? ' lost' : ''), label(report.kind)),
    element('h3', '', report.title)
  );
  const metadata = element('div', 'report-meta');
  metadata.append(
    element('span', '', label(report.location)),
    element('span', '', report.eventDate),
    element('span', '', label(report.category) + (report.subtype ? ' • ' + label(report.subtype) : '')),
    element('span', '', `Report #${report.id}`)
  );
  body.append(heading, metadata, element('p', 'description', report.description));
  const actions = element('div', 'report-actions');
  actions.append(element('span', 'report-status', label(report.status)));

  const isOpen = report.status === 'OPEN';
  const isMine = state.user && state.myReportIds && state.myReportIds.has(report.id);

  if (action === 'mine' && (isOpen || report.status === 'REJECTED')) {
    if (isOpen) {
      const matchBtn = element('button', 'link-button', 'Find matches');
      matchBtn.onclick = () => loadMatches(report.id);
      actions.append(matchBtn);
    }
    const editBtn = element('button', 'link-button', 'Edit');
    editBtn.onclick = () => startEdit(report);
    const deleteBtn = element('button', 'link-button danger-link', 'Delete');
    deleteBtn.onclick = () => confirmDelete(report);
    actions.append(editBtn, deleteBtn);
  } else if (action === 'claim' && report.kind === 'FOUND' && isOpen && !isMine) {
    const button = element('button', 'link-button', 'Claim item');
    button.onclick = () => startClaim(report);
    actions.append(button);
  }

  row.append(body, actions);
  if (action === 'mine') {
    const review = element('div', 'report-extra');
    review.append(element('p', 'small', 'Staff review: ' + label(report.reviewStatus || 'PENDING')));
    if (report.decisionReason) review.append(element('p', 'private', report.decisionReason));
    row.append(review);
  }
  return row;
}

function showEmpty(container, text) {
  container.replaceChildren(element('p', 'empty', text));
}

function renderReports() {
  const query = $('#search').value.trim().toLowerCase();
  const category = $('#category-filter').value;
  const reports = state.reports.filter(report =>
    (state.kind === 'ALL' || report.kind === state.kind) &&
    (!category || report.category === category) &&
    (!query || [report.title, report.description, label(report.location)].some(value => value.toLowerCase().includes(query)))
  );
  const container = $('#cards');
  container.replaceChildren(...reports.map(report => renderReport(report, state.view === 'mine' ? 'mine' : 'claim')));
  if (!reports.length) {
    const text = state.reports.length
      ? 'No reports match these filters. Try a different search or category.'
      : state.view === 'mine' ? 'You have not submitted any reports.' : 'No items have been reported yet.';
    showEmpty(container, text);
  }
  $('#count').textContent = total(reports.length, 'report');
}

function renderClaims(claims) {
  const rows = claims.map(claim => {
    const isCancelled = claim.report && claim.report.status === 'CANCELLED';
    const row = renderReport(claim.report, 'none');
    const statuses = {PENDING: 'Pending staff review', APPROVED: 'Approved — awaiting collection', REJECTED: 'Claim rejected', HANDED_OVER: 'Item collected'};
    const badgeText = isCancelled && claim.status === 'PENDING' ? 'Report cancelled by owner' : statuses[claim.status] || label(claim.status);
    const badgeClass = isCancelled || claim.status === 'REJECTED' ? 'badge lost' : 'badge';
    row.querySelector('.report-actions').replaceChildren(element('span', badgeClass, badgeText));
    const details = element('div', 'report-extra');
    details.append(element('p', 'private-label', 'Your private identifying details'), element('div', 'private', claim.privateDetails));
    if (claim.decisionReason) details.append(element('p', 'private-label', 'Staff decision'), element('p', 'private', claim.decisionReason));
    if (claim.status === 'APPROVED' && claim.collectionLocation) details.append(element('p', '', 'Collect from ' + claim.collectionLocation + '.'));
    if (claim.handedOverAt) details.append(element('p', 'small', 'Handover confirmed on ' + new Date(claim.handedOverAt).toLocaleString() + '.'));
    row.append(details);
    return row;
  });
  $('#cards').replaceChildren(...rows);
  $('#count').textContent = total(claims.length, 'claim');
  if (!claims.length) showEmpty($('#cards'), 'You have not submitted any claims. You can claim an item from a found report.');
}

function selectKind(kind) {
  state.kind = kind;
  for (const button of document.querySelectorAll('[data-kind]')) {
    const selected = button.dataset.kind === kind;
    button.classList.toggle('active', selected);
    button.setAttribute('aria-pressed', String(selected));
  }
}

async function setView(view) {
  if (view !== 'browse' && !requireLogin()) return;
  if (state.view !== view) {
    selectKind('ALL');
    $('#search').value = '';
    $('#category-filter').value = '';
  }
  state.view = view;
  for (const button of document.querySelectorAll('[data-view]')) {
    const selected = button.dataset.view === view;
    button.classList.toggle('active', selected);
    if (selected) button.setAttribute('aria-current', 'page');
    else button.removeAttribute('aria-current');
  }
  $('#filters').hidden = view === 'claims';
  $('#section-title').textContent = {browse: 'Recent reports', mine: 'My reports', claims: 'My claims'}[view];
  $('#board-note').textContent = view === 'claims'
    ? 'Staff decisions and collection updates appear here. Identifying details stay private.'
    : "Anyone can read these reports. Don't post contact details or proof that an item is yours.";
  showEmpty($('#cards'), 'Loading reports...');
  $('#cards').setAttribute('aria-busy', 'true');
  $('#count').textContent = '';
  try {
    await refreshMyReportIds();
    if (view === 'claims') renderClaims(await api('/me/claims'));
    else {
      state.reports = await api(view === 'mine' ? '/me/reports' : '/reports');
      renderReports();
    }
  } catch (error) {
    showEmpty($('#cards'), error.message);
  } finally {
    $('#cards').setAttribute('aria-busy', 'false');
  }
}

async function loadMatches(id) {
  const container = $('#matches-list');
  showEmpty(container, 'Checking for matches...');
  openDialog('matches-dialog');
  try {
    const matches = await api(`/reports/${id}/matches`);
    const lostSource = state.reports.find(report => report.id === id && report.kind === 'LOST');
    const rows = matches.map(match => {
      const row = renderReport(match.report, 'claim');
      const claimButton = row.querySelector('.report-actions button');
      if (claimButton && lostSource) claimButton.onclick = () => startClaim(match.report, id);
      row.prepend(element('p', 'match-summary', `Match score: ${match.score}/100 (${match.classification || 'Match'}). ${match.reason}`));
      return row;
    });
    container.replaceChildren(...rows);
    if (!matches.length) showEmpty(container, 'No possible matches found. Your report is still open; check again when more items have been reported.');
  } catch (error) {
    showEmpty(container, error.message);
  }
}

function handleForm(id, submit) {
  const form = $('#' + id);
  form.onsubmit = async event => {
    event.preventDefault();
    const button = form.querySelector('button[type=submit]');
    button.disabled = true;
    form.querySelector('.form-error').textContent = '';
    try {
      await submit(Object.fromEntries(new FormData(form)));
    } catch (error) {
      form.querySelector('.form-error').textContent = error.message;
    } finally {
      button.disabled = false;
    }
  };
}

$('#open-auth').onclick = () => openDialog('auth-dialog');
$('#google-login').onclick = event => {
  try {
    saveSignInDraft();
  } catch {
    event.preventDefault();
    $('#auth-dialog .form-error').textContent = 'Your browser could not save this form. Copy your details, close the form and sign in again.';
  }
};
$('#open-report').onclick = openReportDialog;
$('#dismiss-message').onclick = () => { $('#message').hidden = true; };
for (const button of document.querySelectorAll('[data-close]')) {
  button.onclick = () => $('#' + button.dataset.close).close();
}
for (const button of document.querySelectorAll('[data-view]')) {
  button.onclick = () => setView(button.dataset.view);
}
for (const button of document.querySelectorAll('[data-kind]')) {
  button.onclick = () => { selectKind(button.dataset.kind); renderReports(); };
}
$('#search').oninput = renderReports;
$('#category-filter').onchange = renderReports;
$('#report-category').onchange = () => syncSubtypes('report-category', 'report-subtype');
$('#edit-category').onchange = () => syncSubtypes('edit-category', 'edit-subtype');

$('#confirm-cancel').onclick = () => $('#confirm-dialog').close();
$('#confirm-delete').onclick = async () => {
  if (!state.deleteId) return;
  try {
    await api(`/reports/${state.deleteId}`, {method: 'DELETE'});
    $('#confirm-dialog').close();
    state.deleteId = null;
    await refreshMyReportIds();
    await setView('mine');
    showMessage('Report removed.');
  } catch (error) {
    showMessage(error.message);
    $('#confirm-dialog').close();
  }
};

handleForm('auth-form', async data => {
  await api('/auth/demo', {method: 'POST', body: JSON.stringify(data)});
  await loadToken();
  state.user = await api('/me');
  state.accountStatus = 'ready';
  state.lastUserId = state.user.id;
  $('#auth-dialog').close();
  renderAccount();
  await refreshMyReportIds();
  await setView('mine');
  const hasDraft = $('#report-dialog').open || $('#claim-dialog').open || $('#edit-dialog').open;
  for (const id of ['report-dialog', 'claim-dialog', 'edit-dialog']) {
    if ($('#' + id).open) $('#' + id + ' .form-error').textContent = '';
  }
  showMessage('Using ' + state.user.name + (hasDraft ? '. Your form details are still here. Submit the form when ready.' : '.'));
});

handleForm('report-form', async data => {
  const result = await api('/reports', {method: 'POST', body: JSON.stringify(data)});
  $('#report-dialog').close();
  selectKind('ALL');
  $('#search').value = '';
  $('#category-filter').value = '';
  await refreshMyReportIds();
  await setView('mine');
  showMessage(result.possibleDuplicates.length
    ? 'Report saved. Similar reports already exist: ' + result.possibleDuplicates.map(report => '#' + report.id).join(', ') + '. Please check them before submitting another report.'
    : 'Report saved. Select Find matches to check for related reports.');
});

handleForm('edit-form', async data => {
  await api(`/reports/${state.editId}`, {method: 'PUT', body: JSON.stringify(data)});
  $('#edit-dialog').close();
  await refreshMyReportIds();
  await setView('mine');
  showMessage('Report updated.');
});

handleForm('claim-form', async data => {
  data.lostReportId = data.lostReportId ? Number(data.lostReportId) : null;
  const result = await api(`/reports/${state.claimId}/claims`, {method: 'POST', body: JSON.stringify(data)});
  $('#claim-dialog').close();
  $('#matches-dialog').close();
  await setView('claims');
  showMessage(result.message);
});

async function initialise() {
  try {
    await loadAccount();
    await loadToken();
    state.options = await api('/options');
    state.auth = await api('/auth/options');
    $('#google-login').hidden = !state.auth.googleEnabled;
    $('#auth-form').hidden = !state.auth.demoEnabled;
    $('#demo-notice').hidden = !state.auth.demoEnabled;
    $('#auth-unavailable').hidden = state.auth.googleEnabled || state.auth.demoEnabled;
    if (state.auth.demoEnabled) {
      const accounts = await api('/auth/demo-accounts');
      for (const account of accounts) {
        const option = element('option', '', account.name);
        option.value = account.key;
        $('#demo-account').append(option);
      }
    }
    for (const [id, values] of [
      ['report-category', state.options.categories],
      ['edit-category', state.options.categories],
      ['category-filter', state.options.categories],
      ['report-location', state.options.locations],
      ['edit-location', state.options.locations]
    ]) {
      const select = $('#' + id);
      if (!select) continue;
      for (const value of values) {
        const option = element('option', '', label(value));
        option.value = value;
        select.append(option);
      }
    }
    syncSubtypes('report-category', 'report-subtype');
    syncSubtypes('edit-category', 'edit-subtype');
    const now = new Date();
    const today = [now.getFullYear(), String(now.getMonth() + 1).padStart(2, '0'), String(now.getDate()).padStart(2, '0')].join('-');
    $('#report-form [name=eventDate]').max = today;
    $('#edit-form [name=eventDate]').max = today;
    const parameters = new URLSearchParams(window.location.search);
    const signin = parameters.get('signin');
    await setView(signin === 'success' && state.user ? 'mine' : 'browse');
    if (signin === 'success' && state.user) {
      try { restoreSignInDraft(); } catch { showMessage('You are signed in. Please open your form again.'); }
    } else if (signin) {
      const messages = {
        college_only: 'Please use your @mc.vjti.ac.in college Google account.',
        account_disabled: 'This account has been disabled.',
        account_conflict: 'This email is already linked to another account.',
        required: 'Sign in to continue.'
      };
      $('#auth-dialog .form-error').textContent = messages[signin] || 'Google sign-in did not finish. Please try again.';
      openDialog('auth-dialog');
    }
    if (signin) {
      parameters.delete('signin');
      const query = parameters.toString();
      window.history.replaceState(null, '', window.location.pathname + (query ? '?' + query : '') + window.location.hash);
    }
  } catch (error) {
    showEmpty($('#cards'), 'Could not load the reports. ' + error.message);
  }
}

initialise();
