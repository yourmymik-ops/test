// The application view is independent of Jira and of the selected story.
let profiles = [];
let loaded = false;
let loadError = '';
let reading;
let selected = '';
let editing = false;
let pending = false;
let draft = null;
let error = '';
let editKey = '';
let requested = '';

try {
  selected = sessionStorage.getItem('vyuhatrace-application') || '';
} catch { /* optional */
}

function remember(project) {
  selected = project;
  try {
    sessionStorage.setItem('vyuhatrace-application', project);
  } catch { /* optional */
  }
}
export function selectApplication(project, configureIfMissing = true) {
  remember(project);
  draft = null;
  error = '';
  requested = configureIfMissing ? project : '';
  editKey = '';
  editing = false;
}
export async function refreshApplications(request, draw) {
  if (reading) return reading;
  reading = (async () => {
    let changed = !loaded;
    try {
      const data = await request('/api/applications');
      if (!Array.isArray(data.applications))
        throw new Error('Application profiles could not be read.');
      changed ||= Boolean(loadError) ||
          JSON.stringify(profiles) !== JSON.stringify(data.applications.map(p=>({...p,betaUrl:data.betaUrls?.[p.projectKey]||''})));
      profiles = data.applications.map(p=>({...p,betaUrl:data.betaUrls?.[p.projectKey]||''}));
      loadError = '';
    } catch (e) {
      const next = e.message || 'Application profiles could not be read.';
      changed ||= loadError !== next;
      loadError = next;
    } finally {
      loaded = true;
      reading = null;
      if (changed) draw();
    }
  })();
  return reading;
}
function blank(project = '') {
  return {projectKey: project, url: '', betaUrl:'', environment: 'TEST'};
}
function newDraft(d, key = '') {
  draft = d;
  editKey = key;
  editing = true;
  error = '';
}
async function explore(input, h) {
  if (!h.online || pending) return;
  pending = true;
  error = '';
  h.feedback('');
  h.draw();
  try {
    await h.post('/api/applications/explore', input);
    selectApplication(input.projectKey, false);
    h.feedback('Exploration requested for ' + input.projectKey + '.');
    await refreshApplications(h.request, h.draw);
  } catch (e) {
    error = e.message;
    if (!editing) h.feedback(e.message, true);
  } finally {
    pending = false;
    h.draw();
  }
}
function setup(h, profile) {
  const {el, button} = h;
  const panel = el('section', null, 'panel mapping-form');
  const header = el('div', null, 'map-header');
  header.append(
      el('h2', profile ? 'Edit application' : 'Explore an application'),
      el('p',
         'Open the application you want to test, sign in, then copy its home or dashboard URL from the address bar. For APP testing, use your APP test environment.'));
  panel.append(header);
  const form = el('form', null, 'map-fields');
  function input(name, caption, type, placeholder) {
    const label = el('label', caption);
    const control = el('input');
    control.id = 'application-' + name;
    control.name = name;
    control.type = type;
    control.placeholder = placeholder;
    control.value = draft[name] || '';
    control.required = name !== 'environment' && name !== 'betaUrl';
    control.autocomplete = 'off';
    control.disabled = pending || (name === 'projectKey' && Boolean(profile));
    if (name === 'projectKey') {
      control.pattern = '[a-zA-Z][a-zA-Z0-9_]*';
      control.maxLength = 40;
      control.setAttribute('list', 'application-projects');
      control.title =
          'Use the project prefix of its story keys, for example APP for APP-101.';
    }
    control.addEventListener('input', () => {
      draft[name] = control.value;
    });
    label.append(control);
    return label;
  }
  const urlRow = el('div', null, 'start-url');
  const url =
      input('url', 'TEST application URL', 'url', 'https://test.example.com/events');
  const sample = button('Use sample URL', () => {
    draft.url = location.origin + '/training/events.html';
    if (!profile && !draft.projectKey) draft.projectKey = 'LAB';
    h.draw();
    document.getElementById('application-url')?.focus();
  }, 'text-button', 'use-sample');
  sample.disabled = pending;
  urlRow.append(url, sample);
  const settings = el('div', null, 'map-settings');
  settings.append(
      input('projectKey', 'Project key', 'text', 'APP'),
      input('environment', 'Environment', 'text', 'TEST'));
  const options = el('datalist');
  options.id = 'application-projects';
  for (const key of [...new Set(h.stories.map(s => s.key.split('-')[0]))]
           .sort())
    options.append(new Option(key));
  const footer = el('div', null, 'map-footer'),
        actions = el('div', null, 'tools');
  const submit = el(
      'button', pending ? 'Starting…' : 'Explore and save', 'button primary');
  submit.id = 'start-exploration';
  submit.type = 'submit';
  submit.disabled = !h.online || pending;
  actions.append(submit);
  if (profiles.length) {
    const cancel = button('Cancel', () => {
      editing = false;
      draft = null;
      error = '';
      requested = '';
      h.draw();
    });
    cancel.disabled = pending;
    actions.append(cancel);
  }
  footer.append(
      actions,
      el('p',
         'For APP-101, use project key APP. Future APP stories reuse the saved application knowledge when you reopen this workspace.',
         'small'));
  form.append(urlRow,input('betaUrl','BETA application URL','url','https://beta.example.com/events'),settings,options);
  if (error) form.append(el('p', error, 'notice error'));
  form.append(footer);
  form.addEventListener('submit', event => {
    event.preventDefault();
    const payload = {
      url: draft.url.trim(), betaUrl:(draft.betaUrl||'').trim(),
      projectKey: draft.projectKey.trim().toUpperCase(),
      environment: draft.environment.trim() || 'TEST'
    };
    if (!profile && profiles.some(p => p.projectKey === payload.projectKey)) {
      error =
          'This project already has an application. Select it to re-explore or edit its starting page.';
      h.draw();
      return;
    }
    void explore(payload, h);
  });
  panel.append(form);
  return panel;
}
function profileCard(p, h) {
  const {el, button, chip, dateText} = h,
                           card =
                               el('section', null, 'panel application-profile');
  const header = el('div', null, 'map-header'),
        row = el('div', null, 'story-top');
  row.append(
      el('div', p.projectKey + ' · ' + p.environment, 'profile-project'),
      chip(p.status));
  header.append(row, el('h2', p.startUrl, 'profile-url'));
  const meta = el('div', null, 'profile-meta');
  meta.append(
      el('span',
         p.scannedAt ? 'Last explored ' + dateText(p.scannedAt) :
                       'Awaiting first successful exploration'),
      el('span', (p.pages || []).length + ' saved pages'));
  header.append(meta);
  card.append(header);
  const actions = el('div', null, 'profile-actions'),
        status = el('div', null, 'profile-status');
  status.append(el('p', 'Edit project rules in your local data folder: application-memory/' + p.projectKey + '.md'));
  if (p.status !== 'Ready' && p.detail) status.append(el('p', p.detail));
  const tools = el('div', null, 'tools');
  const run = button(
      p.status === 'Exploring' ? 'Exploring…' :
          p.status === 'Failed' || p.status === 'Interrupted' ?
                                 'Retry exploration' :
                                 'Re-explore',
      () => explore(
          {
            url: p.startUrl,
            projectKey: p.projectKey,
            environment: p.environment
          },
          h),
      'button', 're-explore');
  const edit = button('Edit application', () => {
    newDraft(
        {projectKey: p.projectKey, url: p.startUrl, betaUrl:p.betaUrl, environment: p.environment},
        p.projectKey);
    h.draw();
  });
  run.disabled = edit.disabled =
      pending || !h.online || p.status === 'Exploring';
  const related = h.stories.find(s => s.key.split('-')[0] === p.projectKey);
  const next = button(
      related ? 'Open story workspace' : 'Add first story',
      () => related ? h.openStory(related.key) : h.addStory(p.projectKey),
      'button primary');
  next.disabled = !h.online;
  tools.append(run, edit, next);
  actions.append(status, tools);
  card.append(actions);
  return card;
}
export function applicationView(h) {
  const {el, button} = h, area = el('div', null, 'application-view');
  if (!loaded && !reading && h.online)
    queueMicrotask(() => refreshApplications(h.request, h.draw));
  if (loadError) area.append(el('p', loadError, 'notice error'));
  if (!loaded) {
    area.append(h.empty(
        'Reading saved application knowledge',
        'Loading project profiles from this workspace.'));
    return area;
  }
  const current = profiles.find(p => p.projectKey === selected) || profiles[0];
  if (!editing && requested &&
      !profiles.some(p => p.projectKey === requested) && !pending) {
    newDraft(blank(requested));
    requested = '';
  }
  if (!editing && profiles.length) {
    const top = el('div', null, 'application-toolbar');
    const label = el('label', 'Application project'), select = el('select');
    select.id = 'application-profile-select';
    for (const p of profiles)
      select.add(
          new Option(p.projectKey + ' · ' + p.environment, p.projectKey));
    select.value = current.projectKey;
    select.addEventListener('change', () => {
      selectApplication(select.value);
      h.draw();
    });
    label.append(select);
    top.append(label, button('Add application', () => {
                 newDraft(blank());
                 h.draw();
               }, 'button', 'add-application'));
    area.append(top, profileCard(current, h));
    return area;
  }
  if (!draft) draft = blank();
  const edited =
      editing && editKey && profiles.find(p => p.projectKey === editKey);
  area.append(setup(h, edited || null));
  return area;
}
