const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const source = fs.readFileSync(path.join(__dirname, '../../main/resources/static/admin-review.js'), 'utf8');

function nodes(root) {
  return [root, ...root.children.flatMap(nodes)];
}

function mockNode(tag = 'div') {
  const node = {
    tagName: tag.toUpperCase(), children: [], textContent: '', value: 'ALL', hidden: false, open: false,
    classList: {toggle() {}}, setAttribute() {},
    append(...children) { this.children.push(...children); },
    replaceChildren(...children) { this.children = children; },
    querySelectorAll(selector) { return nodes(this).filter(node => node.tagName.toLowerCase() === selector); },
    showModal() { this.open = true; },
    close() { this.open = false; if (this.onclose) this.onclose(); }
  };
  Object.defineProperty(node, 'innerHTML', {set() { throw new Error('Private report text must use textContent'); }});
  return node;
}

function client() {
  const elements = new Map();
  const calls = [];
  const context = {
    document: {
      querySelector(selector) {
        if (!elements.has(selector)) elements.set(selector, mockNode());
        return elements.get(selector);
      },
      createElement: mockNode
    },
    FormData: class {
      constructor(form) { this.form = form; }
      *[Symbol.iterator]() { yield* Object.entries(this.form.testFields || {}); }
    },
    adminRequest: async (url, method, body) => {
      calls.push({url, method, body});
      if (url === '/admin/reports/7') return details();
      return [];
    }
  };
  vm.runInNewContext(source + '\nglobalThis.client = {claimCard, renderReview, clearAdminReviews, reviewState};', context);
  return {api: context.client, elements, calls};
}

function claim(status) {
  return {id: 12, claimantName: 'Mayank', claimantEmail: 'student@example.test', privateDetails: '<img src=x onerror=alert(1)>', status, version: 3, lostReportId: 9};
}

function details() {
  return {
    report: {report: {id: 7, title: 'Backpack', kind: 'FOUND', status: 'OPEN', reviewStatus: 'APPROVED', category: 'BAGS', location: 'LIBRARY', eventDate: '2026-12-07', description: 'Black backpack'},
      ownerName: 'Finder', ownerEmail: 'finder@example.test', version: 4, approvedClaimId: 12, custodyLocation: 'Security desk'},
    claims: [claim('APPROVED')], history: [], handover: null
  };
}

test('pending claims offer review decisions and reserve handover controls for approved claims', () => {
  const {api} = client();
  const card = api.claimCard(claim('PENDING'), details().report);
  const buttons = nodes(card).filter(node => node.tagName === 'BUTTON').map(node => node.textContent);
  assert.ok(buttons.includes('Approve claim'));
  assert.ok(buttons.includes('Reject claim'));
  assert.ok(!buttons.includes('Confirm handover'));
});

test('handover submits the approved claim version and explicit physical confirmation', async () => {
  const {api, calls} = client();
  api.reviewState.reportId = 7;
  const card = api.claimCard(claim('APPROVED'), details().report);
  const form = nodes(card).find(node => node.tagName === 'FORM' && nodes(node).some(child => child.type === 'checkbox'));
  const checkbox = nodes(form).find(node => node.type === 'checkbox');
  assert.equal(checkbox.required, true);
  form.testFields = {note: 'Physically handed to the verified owner.', confirmed: 'on'};
  await form.onsubmit({preventDefault() {}, submitter: {value: 'handover'}});
  assert.equal(calls[0].url, '/admin/reports/7/handover');
  assert.equal(calls[0].body.claimId, 12);
  assert.equal(calls[0].body.version, 3);
  assert.equal(calls[0].body.confirmed, true);
});

test('private identifying details stay literal and are cleared on sign-out', () => {
  const {api, elements} = client();
  api.renderReview(details());
  const content = elements.get('#review-detail');
  assert.ok(nodes(content).some(node => node.textContent === '<img src=x onerror=alert(1)>'));
  api.clearAdminReviews();
  assert.equal(content.children.length, 0);
  assert.equal(elements.get('#review-list').children.length, 0);
  assert.equal(elements.get('#admin-workspace').hidden, true);
});
