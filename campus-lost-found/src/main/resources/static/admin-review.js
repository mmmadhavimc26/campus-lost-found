const reviewElement = selector => document.querySelector(selector);
const reviewState = {type: 'reports', listRequest: 0, detailRequest: 0, reportId: null};

function reviewNode(tag, text, className = '') {
  const node = document.createElement(tag);
  if (text !== undefined) node.textContent = text;
  if (className) node.className = className;
  return node;
}

function reviewLabel(value) {
  return value.toLowerCase().replaceAll('_', ' ');
}

function reviewTime(value) { return new Date(value).toLocaleString(); }

function clearAdminReviews() {
  reviewState.listRequest++;
  reviewState.detailRequest++;
  reviewState.reportId = null;
  reviewElement('#admin-workspace').hidden = true;
  reviewElement('#review-list').replaceChildren();
  reviewElement('#review-detail').replaceChildren();
  if (reviewElement('#review-dialog').open) reviewElement('#review-dialog').close();
}

function reviewFilters() {
  const options = reviewState.type === 'reports'
    ? [['REVIEW', 'Awaiting review'], ['OPEN', 'Open reports'], ['REJECTED', 'Rejected'], ['RECOVERED', 'Recovered'], ['CANCELLED', 'Cancelled'], ['ALL', 'All reports']]
    : [['PENDING', 'Pending claims'], ['APPROVED', 'Approved for collection'], ['REJECTED', 'Rejected'], ['HANDED_OVER', 'Handed over'], ['ALL', 'All claims']];
  reviewElement('#review-filter').replaceChildren(...options.map(([value, label]) => {
    const option = reviewNode('option', label);
    option.value = value;
    return option;
  }));
  for (const type of ['reports', 'claims']) {
    const selected = type === reviewState.type;
    reviewElement('#review-' + type).classList.toggle('active', selected);
    reviewElement('#review-' + type).setAttribute('aria-pressed', String(selected));
  }
}

async function loadReviewQueue() {
  const request = ++reviewState.listRequest;
  const type = reviewState.type;
  const filter = reviewElement('#review-filter').value;
  reviewElement('#review-error').textContent = '';
  reviewElement('#review-list').replaceChildren(reviewNode('p', 'Loading…', 'empty'));
  try {
    const rows = await adminRequest('/admin/' + type + '?filter=' + encodeURIComponent(filter));
    if (request !== reviewState.listRequest) return;
    reviewElement('#review-count').textContent = (rows.length === 200 ? 'Latest ' : '') + rows.length + ' ' + type;
    const cards = rows.map(row => {
      const card = reviewNode('article', undefined, 'report');
      const body = reviewNode('div', undefined, 'report-body');
      const report = type === 'reports' ? row.report : null;
      body.append(reviewNode('h3', report ? `#${report.id} — ${report.title}` : `Claim #${row.id} — ${row.reportTitle}`));
      body.append(reviewNode('p', report
        ? `${reviewLabel(report.kind)} · ${reviewLabel(report.status)} · staff review ${reviewLabel(report.reviewStatus)}`
        : `${row.claimantName} · ${reviewLabel(row.status)}`, 'small'));
      if (report) body.append(reviewNode('p', `${row.ownerName} · ${report.eventDate} · ${reviewLabel(report.location)}`, 'small'));
      const button = reviewNode('button', report ? 'Review report' : 'Review item and claims', 'button secondary');
      button.type = 'button';
      button.onclick = () => openReview(report ? report.id : row.reportId);
      card.append(body, button);
      return card;
    });
    reviewElement('#review-list').replaceChildren(...cards);
    if (!rows.length) reviewElement('#review-list').append(reviewNode('p', 'Nothing in this review list.', 'empty'));
  } catch (error) {
    if (request !== reviewState.listRequest) return;
    reviewElement('#review-error').textContent = error.message;
    reviewElement('#review-list').replaceChildren();
  }
}

async function loadAdminReviews() {
  reviewElement('#admin-workspace').hidden = false;
  reviewFilters();
  await loadReviewQueue();
}

function reviewInput(form, label, name, options = {}) {
  const wrapper = reviewNode('label', label);
  const input = document.createElement(options.multiline ? 'textarea' : 'input');
  input.name = name;
  input.required = true;
  input.maxLength = options.max || 1000;
  if (options.min) input.minLength = options.min;
  if (options.multiline) input.rows = 3;
  if (options.value) input.value = options.value;
  wrapper.append(input);
  form.append(wrapper);
  return input;
}

function reviewButton(form, label, value, danger = false) {
  const button = reviewNode('button', label, 'button ' + (danger ? 'secondary danger-link' : 'primary'));
  button.type = 'submit';
  button.value = value;
  form.append(button);
}

function reviewAction(form, submit) {
  const errorText = reviewNode('p', '', 'form-error');
  errorText.setAttribute('role', 'alert');
  form.append(errorText);
  form.onsubmit = async event => {
    event.preventDefault();
    const buttons = [...form.querySelectorAll('button')];
    buttons.forEach(button => { button.disabled = true; });
    errorText.textContent = '';
    try {
      await submit(Object.fromEntries(new FormData(form)), event.submitter ? event.submitter.value : '');
      await reloadReview();
      await loadReviewQueue();
    } catch (error) {
      errorText.textContent = error.message;
    } finally {
      buttons.forEach(button => { button.disabled = false; });
    }
  };
}

function decisionForm(parent, path, version, approveLabel, rejectLabel, allowApproval) {
  const form = reviewNode('form', undefined, 'review-form');
  reviewInput(form, 'Reason shown to the student', 'reason', {multiline: true, min: 5});
  if (allowApproval) reviewButton(form, approveLabel, 'APPROVE');
  reviewButton(form, rejectLabel, 'REJECT', true);
  reviewAction(form, (data, decision) => adminRequest(path, 'POST', {decision, reason: data.reason, version}));
  parent.append(form);
}

function claimCard(claim, report) {
  const card = reviewNode('article', undefined, 'review-claim');
  card.append(reviewNode('h3', `Claim #${claim.id} — ${claim.claimantName}`));
  card.append(reviewNode('p', `${claim.claimantEmail} · ${reviewLabel(claim.status)}`, 'small'));
  card.append(reviewNode('p', 'Private identifying details', 'private-label'), reviewNode('p', claim.privateDetails, 'private'));
  if (claim.lostReportId) card.append(reviewNode('p', 'Linked lost report #' + claim.lostReportId, 'small'));
  if (claim.reason) card.append(reviewNode('p', 'Decision: ' + claim.reason));
  if (claim.status === 'PENDING' || claim.status === 'APPROVED') {
    decisionForm(card, `/admin/claims/${claim.id}/decision`, claim.version, 'Approve claim',
      claim.status === 'APPROVED' ? 'Revoke approval' : 'Reject claim', claim.status === 'PENDING' && report.report.status === 'OPEN');
  }
  if (claim.status === 'APPROVED' && report.report.status === 'OPEN' && report.approvedClaimId === claim.id) {
    const form = reviewNode('form', undefined, 'review-form');
    form.append(reviewNode('h3', 'Confirm physical handover'));
    reviewInput(form, 'Collection note', 'note', {multiline: true, min: 5, max: 500});
    const label = reviewNode('label', undefined, 'review-check');
    const checkbox = document.createElement('input');
    checkbox.type = 'checkbox'; checkbox.name = 'confirmed'; checkbox.required = true;
    label.append(checkbox, reviewNode('span', 'I confirm that I physically handed this item to ' + claim.claimantName + '.'));
    form.append(label);
    reviewButton(form, 'Confirm handover', 'handover');
    reviewAction(form, data => adminRequest(`/admin/reports/${report.report.id}/handover`, 'POST', {
      claimId: claim.id, version: claim.version, note: data.note, confirmed: data.confirmed === 'on'
    }));
    card.append(form);
  }
  return card;
}

function renderReview(details) {
  const container = reviewElement('#review-detail');
  const review = details.report;
  const report = review.report;
  reviewElement('#review-title').textContent = `Report #${report.id} — ${report.title}`;
  container.replaceChildren(
    reviewNode('p', `${reviewLabel(report.kind)} · ${reviewLabel(report.status)} · staff review ${reviewLabel(report.reviewStatus)}`),
    reviewNode('p', `${review.ownerName} · ${review.ownerEmail}`, 'small'),
    reviewNode('p', `${reviewLabel(report.category)} · ${reviewLabel(report.location)} · ${report.eventDate}`, 'small'),
    reviewNode('p', report.description)
  );
  if (review.reason) container.append(reviewNode('p', 'Report decision: ' + review.reason));
  if (report.status === 'OPEN') {
    const section = reviewNode('section', undefined, 'review-section');
    section.append(reviewNode('h3', 'Report review'));
    decisionForm(section, `/admin/reports/${report.id}/decision`, review.version, 'Approve report', 'Reject report', report.reviewStatus === 'PENDING');
    container.append(section);
  }
  if (report.kind === 'FOUND') {
    const custody = reviewNode('section', undefined, 'review-section');
    custody.append(reviewNode('h3', 'Item custody'));
    custody.append(reviewNode('p', review.custodyLocation ? 'Stored at ' + review.custodyLocation : 'Storage location has not been recorded.'));
    if (report.status === 'OPEN') {
      const form = reviewNode('form', undefined, 'review-form');
      reviewInput(form, 'Storage or collection location', 'location', {max: 120, value: review.custodyLocation});
      reviewInput(form, 'Receipt or transfer note', 'note', {multiline: true, min: 5, max: 500});
      reviewButton(form, 'Save custody update', 'custody');
      reviewAction(form, data => adminRequest(`/admin/reports/${report.id}/custody`, 'POST', {...data, version: review.version}));
      custody.append(form);
    }
    container.append(custody);
    const claims = reviewNode('section', undefined, 'review-section');
    claims.append(reviewNode('h3', 'Ownership claims (' + details.claims.length + ')'));
    claims.append(reviewNode('p', 'Compare the identifying details before approving collection. Only one claim can be approved for this item at a time.'));
    claims.append(...details.claims.map(claim => claimCard(claim, review)));
    if (!details.claims.length) claims.append(reviewNode('p', 'No claims have been submitted.'));
    container.append(claims);
  }
  if (details.handover) {
    const receipt = details.handover;
    const section = reviewNode('section', undefined, 'review-section');
    section.append(reviewNode('h3', 'Handover confirmed'));
    section.append(reviewNode('p', `${receipt.recipientName} collected the item on ${reviewTime(receipt.confirmedAt)}. Recorded by ${receipt.staffName}.`));
    section.append(reviewNode('p', receipt.note));
    container.append(section);
  }
  const history = reviewNode('section', undefined, 'review-section');
  history.append(reviewNode('h3', 'History'));
  const list = reviewNode('ol', undefined, 'review-history');
  for (const event of details.history) {
    const item = reviewNode('li');
    item.append(reviewNode('p', `${reviewLabel(event.action)} · ${event.staffName} · ${reviewTime(event.createdAt)}`, 'small'));
    item.append(reviewNode('p', event.reason));
    if (event.location) item.append(reviewNode('p', event.location, 'small'));
    list.append(item);
  }
  history.append(details.history.length ? list : reviewNode('p', 'No staff actions recorded yet.'));
  container.append(history);
}

async function reloadReview() {
  const request = ++reviewState.detailRequest;
  const id = reviewState.reportId;
  const details = await adminRequest('/admin/reports/' + id);
  if (request === reviewState.detailRequest && reviewElement('#review-dialog').open) renderReview(details);
}

async function openReview(id) {
  reviewState.reportId = id;
  reviewElement('#review-title').textContent = 'Review item';
  reviewElement('#review-detail').replaceChildren(reviewNode('p', 'Loading…'));
  if (!reviewElement('#review-dialog').open) reviewElement('#review-dialog').showModal();
  try { await reloadReview(); }
  catch (error) {
    if (reviewState.reportId === id && reviewElement('#review-dialog').open)
      reviewElement('#review-detail').replaceChildren(reviewNode('p', error.message, 'form-error'));
  }
}

for (const type of ['reports', 'claims']) {
  reviewElement('#review-' + type).onclick = () => { reviewState.type = type; reviewFilters(); loadReviewQueue(); };
}
reviewElement('#review-filter').onchange = loadReviewQueue;
reviewElement('#review-refresh').onclick = async () => {
  await loadReviewQueue();
  if (reviewElement('#review-dialog').open) {
    try { await reloadReview(); }
    catch (error) { reviewElement('#review-error').textContent = error.message; }
  }
};
reviewElement('#review-close').onclick = () => reviewElement('#review-dialog').close();
reviewElement('#review-dialog').onclose = () => {
  reviewState.detailRequest++;
  reviewElement('#review-detail').replaceChildren();
};
