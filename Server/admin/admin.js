'use strict';

const $ = id => document.getElementById(id);
const SEVERITIES = {Severe: 'Dangerous', Moderate: 'Moderate', Minor: 'Minor'};

// What can be done with a report, by its status: [label, new status].
const CHOICES = {
  new: [['Confirm', 'confirmed'], ['Not a pothole', 'rejected']],
  confirmed: [['Mark as fixed', 'fixed'], ['Not a pothole', 'rejected']],
  fixed: [['Not fixed after all', 'confirmed']],
  rejected: [['It is a pothole', 'confirmed']],
};

let token = sessionStorage.getItem('token'); // Forgotten when the tab closes.
let page = 'new';
let me = null;
let shown = {counts: {}, reports: []};
let photoUrls = [];
let latestLoad = 0;

async function send(method, path, body) {
  const headers = {};
  if (token) headers.Authorization = `Bearer ${token}`;
  if (body && !(body instanceof Blob)) {
    headers['Content-Type'] = 'application/json';
    body = JSON.stringify(body);
  }
  let response;
  try {
    response = await fetch(path, {method, headers, body});
  } catch {
    throw new Error("Can't reach the server. Check your connection and try again");
  }
  if (response.status === 401 && token) {
    forgetSession();
    throw new Error('Sign in again');
  }
  if (!response.ok) {
    const answer = await response.json().catch(() => ({}));
    throw new Error(answer.message || 'Something went wrong. Try again');
  }
  return response;
}

const sendJson = async (...request) => (await send(...request)).json();

function say(text) {
  $('message').textContent = text;
  $('message').hidden = !text;
}

/** Runs an action with its button off, and shows what went wrong. */
async function run(button, action) {
  say('');
  if (button) button.disabled = true;
  try {
    await action();
  } catch (error) {
    say(error.message);
    $('message').scrollIntoView({block: 'nearest'});
  } finally {
    if (button) button.disabled = false;
  }
}

function forgetSession() {
  token = me = null;
  sessionStorage.removeItem('token');
  showSession();
}

function showSession() {
  $('sign-in').hidden = Boolean(me);
  $('signed-in').hidden = $('sign-out').hidden = !me;
  document.querySelector('[data-page=team]').hidden = me?.role !== 'admin';
  if (!me) clearCards();
}

async function open() {
  if (token) {
    const profile = await sendJson('GET', '/profile');
    if (profile.role === 'driver') {
      const old = token;
      await send('DELETE', '/sessions').catch(() => {});
      if (token === old) forgetSession();
      throw new Error("This account can't review reports. Ask an admin to add you");
    }
    me = profile;
  }
  showSession();
  if (me) await show('new');
}

async function show(name) {
  page = name;
  for (const button of document.querySelectorAll('nav button')) {
    button.toggleAttribute('aria-current', button.dataset.page === name);
  }
  $('team').hidden = name !== 'team';
  $('reports').hidden = name === 'team';
  if (name === 'team') return showTeam((await sendJson('GET', '/team')).team);

  const load = ++latestLoad;
  clearCards();
  $('summary').textContent = 'Loading…';
  try {
    const answer = await sendJson('GET', `/reports?status=${name}`);
    if (load !== latestLoad) return; // Another tab was opened meanwhile.
    shown = answer;
  } catch (error) {
    if (load === latestLoad) $('summary').textContent = '';
    throw error;
  }
  render();
}

function clearCards() {
  shown = {counts: shown.counts, reports: []};
  $('cards').replaceChildren();
  photoUrls.forEach(URL.revokeObjectURL);
  photoUrls = [];
}

function showCounts() {
  for (const button of document.querySelectorAll('nav button')) {
    const count = shown.counts[button.dataset.page];
    if (count !== undefined) button.querySelector('span').textContent = count;
  }
  const total = shown.counts[page];
  const more = total > shown.reports.length ? ` The worst ${shown.reports.length} are loaded.` : '';
  $('summary').textContent = total === 0
    ? (page === 'new' ? 'Nothing is waiting.' : 'Nothing here yet.')
    : `Showing ${$('cards').children.length} of ${total}, worst first.${more}`;
}

function render() {
  photoUrls.forEach(URL.revokeObjectURL);
  photoUrls = [];
  const street = $('street').value.trim().toLowerCase();
  const reports = shown.reports.filter(report =>
    (!$('severity').value || report.severity === $('severity').value) &&
    (report.street || '').toLowerCase().includes(street));
  $('cards').replaceChildren(...reports.map(card));
  showCounts();
}

function card(report) {
  const view = $('card').content.cloneNode(true).firstElementChild;
  const find = selector => view.querySelector(selector);
  const place = `${report.latitude},${report.longitude}`;
  find('.severity').textContent = SEVERITIES[report.severity];
  find('.severity').classList.add(report.severity);
  find('.street').textContent = report.street || 'Unnamed street';
  const [first, last] = report.reported_at.map(date);
  const times = report.ids.length === 1 ? 'Reported once' : `Reported ${report.ids.length} times`;
  find('.when').textContent = `${times}, ${first === last ? first : `${first} to ${last}`}`;
  if (page === 'fixed') find('.when').textContent += `. Fixed ${date(report.reviewed_at)}`;
  const chance = report.chance === null ? '' : `${Math.round(report.chance * 100)}% likely to be a pothole. `;
  const decided = {confirmed: 'Confirmed automatically', rejected: 'Rejected automatically'}[page];
  find('.checked').textContent = chance + (report.automatic && decided ? decided : '');
  find('a').href = `https://www.google.com/maps/search/?api=1&query=${encodeURIComponent(place)}`;
  showPhotos(view, report);

  const repair = find('.repair');
  const choices = find('.choices');
  for (const [label, status] of CHOICES[page]) {
    const button = document.createElement('button');
    button.textContent = label;
    if (choices.children.length) button.className = 'plain';
    button.addEventListener('click', () => {
      if (status === 'fixed') {
        repair.hidden = false;
        choices.hidden = true;
        find('input').focus();
      } else {
        run(button, () => review(report, status, view));
      }
    });
    choices.append(button);
  }
  find('.cancel').addEventListener('click', () => {
    repair.hidden = true;
    choices.hidden = false;
  });
  repair.addEventListener('submit', event => {
    event.preventDefault();
    run(event.submitter, async () => {
      const [photo] = find('input').files;
      if (photo) await send('PUT', `/reports/${report.ids[0]}/photo`, photo);
      await review(report, 'fixed', view);
    });
  });
  return view;
}

async function review(report, status, view) {
  const from = page;
  await send('PUT', '/reports', {ids: report.ids, from, status});
  if (page !== from) return;
  // Taken off the page without loading it again, so the next one can be judged at once.
  shown.reports = shown.reports.filter(other => other !== report);
  shown.counts[from]--;
  shown.counts[status]++;
  if (!shown.reports.length && shown.counts[from] > 0) await show(from);
  else {
    view.remove(); // The other photos stay loaded.
    showCounts();
  }
}

function showPhotos(view, report) {
  const photos = [
    ...report.photos.map(id => [`/reports/${id}/photo`, 'Reported']),
    ...(page === 'fixed' ? report.fixed_photos.map(id => [`/reports/${id}/photo?fixed=1`, 'Repaired']) : []),
  ];
  if (!photos.length) return;
  const image = view.querySelector('img');
  const missing = view.querySelector('.photo p');
  const caption = view.querySelector('.caption');
  const loaded = [];
  let index = 0;

  async function turn(by) {
    index = (index + by + photos.length) % photos.length;
    const wanted = index;
    const [path, kind] = photos[wanted];
    caption.textContent = photos.length > 1 ? `${kind}, ${wanted + 1} of ${photos.length}` : kind;
    try {
      if (!loaded[wanted]) {
        loaded[wanted] = URL.createObjectURL(await (await send('GET', path)).blob());
        photoUrls.push(loaded[wanted]);
      }
      if (wanted !== index) return;
      image.src = loaded[wanted];
      image.alt = kind === 'Repaired' ? 'The road after the repair' : 'The road as reported';
    } catch {
      if (wanted === index) missing.textContent = "The photo couldn't be loaded";
    }
    image.hidden = !loaded[wanted];
    missing.hidden = Boolean(loaded[wanted]);
  }

  missing.textContent = 'Loading the photo…';
  for (const [name, by] of [['.previous', -1], ['.next', 1]]) {
    view.querySelector(name).hidden = photos.length < 2;
    view.querySelector(name).addEventListener('click', () => turn(by));
  }
  // Only once it is about to be seen: there can be a hundred.
  new IntersectionObserver((entries, observer) => {
    if (!entries.some(entry => entry.isIntersecting)) return;
    observer.disconnect();
    turn(0);
  }, {rootMargin: '300px'}).observe(view);
}

const date = seconds => new Date(seconds * 1000).toLocaleDateString(undefined, {dateStyle: 'medium'});

function showTeam(team) {
  $('members').replaceChildren(...team.map(({email, role}) => {
    const row = document.createElement('li');
    const name = document.createElement('span');
    name.textContent = `${email} (${role})`;
    row.append(name);
    if (email !== me.email) {
      const remove = document.createElement('button');
      remove.className = 'plain';
      remove.textContent = 'Remove';
      remove.setAttribute('aria-label', `Remove ${email}`);
      remove.addEventListener('click', () => run(remove, async () =>
        showTeam((await sendJson('PUT', '/team', {email, role: 'driver'})).team)));
      row.append(remove);
    }
    return row;
  }));
}

$('sign-in').addEventListener('submit', event => {
  event.preventDefault();
  const form = event.target;
  run(event.submitter, async () => {
    token = null;
    const {email, password} = Object.fromEntries(new FormData(form));
    token = (await sendJson('POST', '/sessions', {email, password})).token;
    sessionStorage.setItem('token', token);
    form.elements.password.value = '';
    await open();
  });
});

$('add-member').addEventListener('submit', event => {
  event.preventDefault();
  const form = event.target;
  run(event.submitter, async () => {
    showTeam((await sendJson('PUT', '/team', Object.fromEntries(new FormData(form)))).team);
    form.reset();
  });
});

$('sign-out').addEventListener('click', event => run(event.target, async () => {
  await send('DELETE', '/sessions').catch(() => {});
  forgetSession();
}));

document.querySelector('nav').addEventListener('click', event => {
  const button = event.target.closest('button');
  if (button) run(null, () => show(button.dataset.page));
});
$('severity').addEventListener('change', render);
$('street').addEventListener('input', render);

showSession();
run(null, open);
