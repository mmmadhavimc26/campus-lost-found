const adminElement = selector => document.querySelector(selector);
let adminCsrf = null;
let backupMode = false;
let issuedBackupCodes = [];

async function adminToken() {
  const response = await fetch('/api/csrf', {cache: 'no-store'});
  if (!response.ok) throw new Error('Could not start a session. Refresh the page and try again.');
  adminCsrf = await response.json();
}

async function adminRequest(path, method = 'GET', body, retried = false) {
  const headers = {};
  if (method !== 'GET') {
    if (!adminCsrf) await adminToken();
    headers[adminCsrf.headerName] = adminCsrf.token;
  }
  if (body) headers['Content-Type'] = 'application/json';
  const response = await fetch('/api' + path, {
    method, headers, cache: 'no-store', body: body ? JSON.stringify(body) : undefined
  });
  if (response.status === 204) return null;
  const data = await response.json().catch(() => ({message: 'Could not read the server response.'}));
  if (response.status === 403 && data.code === 'CSRF_INVALID' && method !== 'GET' && !retried) {
    await adminToken();
    return adminRequest(path, method, body, true);
  }
  if (!response.ok) throw new Error(data.message || 'The request failed. Please try again.');
  return data;
}

function adminStage(id, message) {
  adminElement('.admin-main').classList.toggle('reviewing', id === 'admin-account');
  if (id !== 'admin-account') clearAdminReviews();
  for (const section of ['admin-password-form', 'admin-code-form', 'admin-backups', 'admin-account']) {
    adminElement('#' + section).hidden = section !== id;
  }
  adminElement('#admin-setup').hidden = true;
  adminElement('#admin-qr').removeAttribute('src');
  adminElement('#admin-setup-key').textContent = '';
  adminElement('#admin-message').textContent = message;
  adminElement('#admin-heading').textContent = id === 'admin-account' ? 'Admin access' : 'Admin sign-in';
}

function adminForm(id, action) {
  const form = adminElement('#' + id);
  form.onsubmit = async event => {
    event.preventDefault();
    const button = form.querySelector('button[type=submit]');
    button.disabled = true;
    form.querySelector('.form-error').textContent = '';
    try {
      await action(Object.fromEntries(new FormData(form)));
    } catch (error) {
      form.querySelector('.form-error').textContent = error.message;
    } finally {
      button.disabled = false;
    }
  };
}

async function showAdminChallenge(challenge) {
  const setup = challenge.setupRequired ? await adminRequest('/admin/auth/setup') : null;
  adminStage('admin-code-form', challenge.setupRequired ? 'Connect your authenticator to finish setting up your account.' : 'Enter your authenticator code to finish signing in.');
  backupMode = false;
  adminElement('#admin-code-form').reset();
  adminElement('#admin-code-label').textContent = 'Authenticator code';
  adminElement('#admin-code').inputMode = 'numeric';
  adminElement('#admin-code-help').textContent = 'Enter the current six-digit code from your authenticator.';
  adminElement('#admin-backup-toggle').textContent = 'Use a backup code';
  adminElement('#admin-backup-toggle').hidden = challenge.setupRequired;
  if (setup) {
    adminElement('#admin-qr').src = setup.qrImage;
    adminElement('#admin-setup-key').textContent = setup.secret;
    adminElement('#admin-setup').hidden = false;
  }
  adminElement('#admin-code').focus();
}

async function showAdminAccount() {
  const account = await adminRequest('/admin/account');
  adminStage('admin-account', 'You are signed in as an administrator.');
  adminElement('#admin-email').textContent = account.email;
  adminElement('#admin-backup-count').textContent = account.recoveryCodesRemaining + ' unused backup codes.';
  adminElement('#admin-signout').hidden = false;
  issuedBackupCodes = [];
  adminElement('#admin-backup-list').textContent = '';
  await loadAdminReviews();
}

adminForm('admin-password-form', async input => {
  const challenge = await adminRequest('/admin/auth/start', 'POST', input);
  adminElement('#admin-password-form [name=password]').value = '';
  await showAdminChallenge(challenge);
});

adminForm('admin-code-form', async input => {
  const result = await adminRequest('/admin/auth/verify', 'POST', input);
  adminElement('#admin-code').value = '';
  adminCsrf = null;
  adminElement('#admin-signout').hidden = false;
  if (result.recoveryCodes.length) {
    issuedBackupCodes = result.recoveryCodes;
    adminStage('admin-backups', 'Your authenticator is connected. Save your recovery codes before continuing.');
    adminElement('#admin-backup-list').textContent = issuedBackupCodes.join('\n');
  } else {
    await showAdminAccount();
  }
});

adminForm('admin-create-form', async input => {
  adminElement('#admin-create-result').textContent = '';
  const created = await adminRequest('/admin/accounts', 'POST', input);
  adminElement('#admin-create-form').reset();
  adminElement('#admin-create-result').textContent = created.name + "'s admin account is ready. Share the initial password privately. They can sign in and set up their own authenticator.";
});

adminElement('#admin-backup-toggle').onclick = () => {
  backupMode = !backupMode;
  adminElement('#admin-code').value = '';
  adminElement('#admin-code').inputMode = backupMode ? 'text' : 'numeric';
  adminElement('#admin-code-label').textContent = backupMode ? 'Backup code' : 'Authenticator code';
  adminElement('#admin-code-help').textContent = backupMode ? 'Enter one of the backup codes you saved. Each works once.' : 'Enter the current six-digit code from your authenticator.';
  adminElement('#admin-backup-toggle').textContent = backupMode ? 'Use authenticator instead' : 'Use a backup code';
  adminElement('#admin-code').focus();
};

adminElement('#admin-start-again').onclick = async () => {
  try {
    await adminRequest('/admin/auth/cancel', 'POST');
    adminStage('admin-password-form', 'Enter your admin email and password.');
  } catch (error) {
    adminElement('#admin-code-form .form-error').textContent = error.message;
  }
};

adminElement('#admin-download-codes').onclick = () => {
  const file = new Blob(['Campus Lost and Found — admin backup codes\nEach code works once.\n\n' + issuedBackupCodes.join('\n') + '\n'], {type: 'text/plain'});
  const url = URL.createObjectURL(file);
  const link = document.createElement('a');
  link.href = url;
  link.download = 'campus-admin-backup-codes.txt';
  link.click();
  URL.revokeObjectURL(url);
};

adminElement('#admin-codes-saved').onclick = async () => {
  try { await showAdminAccount(); }
  catch (error) { adminElement('#admin-backups .form-error').textContent = error.message; }
};

adminElement('#admin-signout').onclick = async () => {
  try {
    await adminRequest('/auth/logout', 'POST');
    issuedBackupCodes = [];
    adminElement('#admin-backup-list').textContent = '';
    adminElement('#admin-signout').hidden = true;
    adminElement('#admin-password-form').reset();
    adminElement('#admin-create-form').reset();
    adminElement('#admin-create-result').textContent = '';
    adminStage('admin-password-form', 'You have signed out.');
    await adminToken();
  } catch (error) {
    adminElement('#admin-message').textContent = error.message;
  }
};

async function initialiseAdmin() {
  try {
    await adminToken();
    const options = await adminRequest('/auth/options');
    const response = await fetch('/api/me', {cache: 'no-store'});
    if (response.ok) {
      const user = await response.json();
      if (user.role === 'ADMIN') { await showAdminAccount(); return; }
      adminStage('', 'You are signed in as a student. Sign out to use an admin account.');
      adminElement('#admin-signout').hidden = false;
      return;
    }
    if (!options.adminEnabled) {
      adminStage('', 'Admin sign-in is being set up. Please try again later.');
      return;
    }
    const challenge = await fetch('/api/admin/auth/challenge', {cache: 'no-store'});
    if (challenge.ok) await showAdminChallenge(await challenge.json());
    else adminStage('admin-password-form', 'Enter your admin email and password.');
  } catch (error) {
    adminElement('#admin-message').textContent = error.message;
  }
}

initialiseAdmin();
