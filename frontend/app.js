import {guidanceDirty, guidancePending, knowledgeEditor} from './knowledge.js';

import {applicationView, refreshApplications} from './applications.js';

const get = id => document.getElementById(id);
const titles = {
  applications: 'Application setup',
  overview: 'Stories',
  story: 'Story details',
  knowledge: 'Story guidance & steps',
  runs: 'Run history',
  evidence: 'Evidence library'
};
const statuses = ['PASS', 'FAIL', 'BLOCKED', 'NOT RUN'];
const state = {
  data: null,
  online: false,
  attempted: false,
  selected: null,
  project: '',
  filter: 'All',
  pending: null,
  drafts: new Map(),
  uncertain: new Map(),
  expanded: new Set()
};
try {
  state.selected = sessionStorage.getItem('vyuhatrace-story') || sessionStorage.getItem('sanjaya-story');
} catch { /* optional browser preference */
}
let fetching, lastSnapshot = '', checkedOnLoad = false, checkingJira = false, composing = false;
const view = () =>
    Object.hasOwn(titles, location.hash.slice(1)) ? location.hash.slice(1) : 'overview';
function el(tag, text, className) {
  const n = document.createElement(tag);
  if (text !== undefined && text !== null) n.textContent = String(text);
  if (className) n.className = className;
  return n;
}
function button(title, fn, className = 'button', id = '') {
  const b = el('button', title, className);
  b.type = 'button';
  if (id) b.id = id;
  b.addEventListener('click', fn);
  return b;
}
function anchor(hash, title, className) {
  const a = el('a', title, className);
  a.href = hash;
  return a;
}
function apiLink(path, label, allure = false) {
  if (!path) return null;
  let u;
  try {
    u = new URL(path, location.origin);
  } catch {
    return null;
  }
  if (u.origin !== location.origin || !u.pathname.startsWith('/api/')) return null;
  const a = el('a', label, allure ? 'doc-link allure' : 'doc-link');
  a.href = u.href;
  if (!allure) a.download = '';
  if (allure) {
    a.target = '_blank';
    a.rel = 'noopener';
  }
  return a;
}
function dateText(value) {
  if (!value) return '—';
  const d = new Date(value);
  return isNaN(d.getTime()) ? '—' : d.toLocaleString([], {dateStyle: 'medium', timeStyle: 'short'});
}
function chip(text) {
  const colors = {
    pass: 'green',
    complete: 'green',
    fail: 'red',
    'needs attention': 'amber',
    blocked: 'amber',
    exploring: 'blue',
    ready: 'green',
    interrupted: 'amber',
    failed: 'red',
    testing: 'blue',
    queued: 'blue',
    running: 'blue',
    planned: 'green'
  };
  return el('span', text || '—', 'chip ' + (colors[String(text).toLowerCase()] || 'neutral'));
}
function panel(title, body, aside) {
  const p = el('section', null, 'panel'), h = el('div', null, 'panel-head');
  h.append(el('h2', title));
  if (aside) h.append(aside);
  p.append(h, body);
  return p;
}
function empty(title, detail) {
  const box = el('div', null, 'empty');
  box.append(el('strong', title), el('p', detail));
  return box;
}
function table(headers, rows, label, className = '') {
  const div = el('div', null, 'table-scroll'), t = el('table', null, className);
  t.setAttribute('aria-label', label);
  const tr = t.createTHead().insertRow();
  for (const h of headers) {
    const th = el('th', h);
    th.scope = 'col';
    tr.append(th);
  }
  const body = t.createTBody();
  for (const row of rows) {
    const r = body.insertRow();
    for (const v of row) {
      r.insertCell().append(v instanceof Node ? v : document.createTextNode(String(v ?? '—')));
    }
  }
  div.append(t);
  return div;
}
function selectField(id, label, options, value, change) {
  const box = el('label', label);
  box.htmlFor = id;
  const sel = el('select');
  sel.id = id;
  for (const [val, text] of options) sel.add(new Option(text, val));
  sel.value = value;
  sel.addEventListener('change', () => change(sel.value));
  box.append(sel);
  return box;
}
function project(s) {
  return String(s.key).split('-')[0];
}
function stories() {
  const list = Array.from(state.data?.stories || []);
  const demoKey = state.data?.demoKey;
  if (demoKey && !list.some(s => s.key === demoKey))
    list.push({
      key: demoKey,
      title: 'Keep task order in sync across event views',
      sprint: 'Sprint 90',
      environment: 'TEST',
      stage: 'Available',
      canPlan: true,
      canRun: false,
      requirement:
          'Keep all task identities. Cancel discards unsaved changes. Event Summary must show the saved order.',
      cases: [],
      runs: []
    });
  return list;
}
function remember(key) {
  state.selected = key;
  try {
    sessionStorage.setItem('vyuhatrace-story', key);
  } catch { /* optional */
  }
}
function chooseStory(key) {
  remember(key);
  state.filter = 'All';
  feedback('');
  draw();
}
function selectors(list, story) {
  const box = el('div', null, 'selectors');
  const projects = [...new Set(list.map(project))].sort();
  box.append(
      selectField(
          'project-select', 'Project', projects.map(p => [p, p]), project(story),
          p => chooseStory(list.find(s => project(s) === p).key)),
      selectField(
          'story-select', 'Story',
          list.filter(s => project(s) === project(story))
              .map(s => [s.key, s.key + ' · ' + s.title]),
          story.key, chooseStory));
  return box;
}
function feedback(text, error = false) {
  const box = get('feedback');
  box.hidden = !text;
  box.className = 'notice' + (error ? ' error' : '');
  box.textContent = text;
}
async function request(url, options = {}) {
  const resp =
      await fetch(url, {cache: 'no-store', signal: AbortSignal.timeout(15000), ...options});
  let body = {};
  if (resp.headers.get('content-type')?.includes('json')) body = await resp.json();
  if (!resp.ok) {
    const err = new Error(body.message || body.error || ('Request returned ' + resp.status + '.'));
    err.status = resp.status;
    throw err;
  }
  return body;
}
const post = (url, payload) => request(
    url,
    {method: 'POST', headers: {'Content-Type': 'application/json'}, body: JSON.stringify(payload)});
async function refresh() {
  if (fetching) return fetching;
  fetching = (async () => {
    try {
      const data = await request('/api/dashboard');
      if (!Array.isArray(data.stories)) throw new Error('Unexpected response');
      const snapshot = JSON.stringify(data), changed = !state.online || snapshot !== lastSnapshot;
      state.online = true;
      state.attempted = true;
      state.data = data;
      lastSnapshot = snapshot;
      if (changed && !composing) draw();
      if (!checkedOnLoad && data.jira?.enabled) {
        checkedOnLoad = true;
        void checkJira(true);
      }
    } catch {
      const changed = state.online || !state.attempted;
      state.online = false;
      state.attempted = true;
      if (changed) draw();
    } finally {
      fetching = null;
    }
  })();
  return fetching;
}
async function checkJira(automatic = false) {
  if (checkingJira || !state.online || !state.data?.jira?.enabled) return;
  checkingJira = true;
  if (!automatic) draw();
  try {
    const result = await post('/api/jira/check', {});
    if (!automatic)
      feedback(
          result.queued ?
              'Jira check requested. New stories and workflow changes appear after the check finishes.' :
              'Jira is already checking or waiting for its next permitted poll.');
  } catch (e) {
    if (!automatic) feedback(e.message, true);
  } finally {
    checkingJira = false;
    if (!automatic) {
      await refresh();
      draw();
    }
  }
}
async function storyAction(story, action, caseId = '') {
  if (state.pending || !state.online || story.queued) return;
  const comment = (state.drafts.get(story.key) || '').trim();
  const signature = JSON.stringify([story.key, action, caseId, comment]);
  const requestId = state.uncertain.get(signature) || crypto.randomUUID();
  state.uncertain.set(signature, requestId);
  state.pending = {key: story.key, action, caseId};
  feedback('');
  draw();
  try {
    await post(
        '/api/stories/' + encodeURIComponent(story.key) + '/actions',
        {action, caseId, comment, requestId});
    state.uncertain.delete(signature);
    state.drafts.delete(story.key);
    const what = {
      plan: 'Master and scenario documents',
      run: 'Full scenario run',
      validate: 'Planning and validation',
      beta:'BETA run', 'run-case':caseId+' run', 'run-case-beta':caseId+' BETA run', 'retry-beta':caseId+' BETA retry', retry: caseId + ' retry'
    };
    feedback(what[action] + ' queued for ' + story.key + '.');
  } catch (e) {
    if (e.status && e.status < 500) state.uncertain.delete(signature);
    feedback(
        e.status ?
            e.message :
            'Connection interrupted. Use the same action again to check or resume this request.',
        true);
  } finally {
    await refresh();
    state.pending = null;
    draw();
  }
}
function reportLinks(c, withPlan = false) {
  const box = el('div', null, 'links');
  for (const a
           of [apiLink(c.allureUrl, 'Allure report ↗', true),
               withPlan && !c.allureUrl ? apiLink(c.planUrl, 'Scenario') : null])
    if (a) box.append(a);
  return box.childNodes.length ? box : '—';
}
function caseInfo(story, c) {
  const cell = el('div');
  const mode = c.automated === true ? 'Browser check' : c.automated === false ? 'Manual scenario' : '';
  cell.append(el('span', c.title, 'case-title'),
      el('small', [c.category, mode].filter(Boolean).join(' · '), 'category'));
  if (['FAIL', 'BLOCKED'].includes(c.status) && (c.summary || c.suggestion)) {
    const key = story.key + '/' + c.id, details = el('details', null, 'case-details');
    details.open = state.expanded.has(key);
    details.append(el('summary', c.status === 'FAIL' ? 'Failure details' : 'Why blocked'));
    if (c.summary) details.append(el('p', c.summary));
    if (c.suggestion && c.status === 'FAIL') {
      const line = el('p');
      line.append(el('strong', 'Suggestion. '), document.createTextNode(c.suggestion));
      details.append(line);
    }
    details.addEventListener('toggle', () => {
      if (details.open)
        state.expanded.add(key);
      else
        state.expanded.delete(key);
    });
    cell.append(details);
  }
  return cell;
}
const chosenEnvironment = new Map();
function resultsFor(story, environment) {
  const results=new Map();
  for(const run of [...(story.runs||[])].reverse()) {
    if(run.planVersion!==story.planVersion || run.environment!==environment) continue;
    if(!run.caseId) results.clear();
    for(const c of run.cases||[]) results.set(c.id,c);
  }
  return results;
}
function casePanel(story) {
  const target=chosenEnvironment.get(story.key)||story.environment||'TEST';
  const results=resultsFor(story,target);
  const cases=(story.cases||[]).map(c=>{
    const r=results.get(c.id);
    return {...c,status:r?.status||'NOT RUN',reportUrl:r?.reportUrl,allureUrl:r?.allureUrl,
      summary:r?.summary||'',suggestion:r?.suggestion||'',attempted:!!r};
  }), box = el('section', null, 'panel');
  const h = el('div', null, 'panel-head'), heading = el('div', null, 'title-count');
  heading.append(el('h2', 'Scenarios'), el('span', cases.length, 'count'));
  h.append(heading);
  const env = el('select');
  env.setAttribute('aria-label','Results environment');
  for(const e of new Set([story.environment||'TEST','BETA']))env.add(new Option(e+' results',e));
  env.value=target;
  env.onchange=()=>{chosenEnvironment.set(story.key,env.value);state.filter='All';draw();};
  h.append(env);
  const filter = el('select');
  filter.id = 'case-filter';
  filter.setAttribute('aria-label', 'Filter scenarios by result');
  for (const v of ['All', ...statuses]) filter.add(new Option(v === 'All' ? 'All results' : v, v));
  filter.value = state.filter;
  filter.addEventListener('change', () => {
    state.filter = filter.value;
    draw();
  });
  const download=apiLink(story.masterUrl,'Download master'); if(download)h.append(download);
  h.append(filter);
  box.append(h);
  if (!cases.length) {
    box.append(empty(
        'No scenarios yet', 'Create the master to prepare numbered scenarios for this story.'));
    return box;
  }
  const stats = el('div', null, 'results-strip');
  for (const s of statuses) {
    const n = chip(s);
    n.textContent = cases.filter(c => c.status === s).length + ' ' + s.toLowerCase();
    stats.append(n);
  }
  box.append(stats);
  const rows = cases.filter(c => state.filter === 'All' || c.status === state.filter).map(c => {
    const label = c.attempted ? 'Retry' : 'Run';
    const action = (c.attempted ? 'retry' : 'run-case') + (target === 'BETA' ? '-beta' : '');
    const retry = button(label, () => storyAction(story, action, c.id), 'tiny', action + '-' + c.id);
    retry.setAttribute('aria-label', label + ' ' + c.id);
    retry.disabled = !story.canRun || Boolean(state.pending || story.queued) ||
        guidancePending(story.key) || guidanceDirty(story.key) || !state.online;
    retry.title = retry.disabled ? 'A current plan and an available story are required' :
                                   'Run only ' + c.id;
    return [
      el('span', c.id, 'mono'), caseInfo(story, c), chip(c.status), reportLinks(c, true), retry
    ];
  });
  box.append(
      rows.length ? table(
                        ['Case', 'Scenario', 'Latest result', 'Reports', 'Action'], rows,
                        'Story scenarios', 'case-table') :
                    el('p', 'No scenarios match this result.', 'filter-empty'));
  return box;
}
function overview(story) {
  const area = el('div'), panelEl = el('section', null, 'panel'),
        banner = el('div', null, 'story-banner');
  const head = el('div', null, 'story-top'), title = el('div');
  title.append(el('span', story.key, 'story-key'), el('h2', story.title));
  head.append(title, chip(story.stage));
  const meta = el('div', null, 'meta');
  for (const [label, value] of [['Sprint', story.sprint], ['Environment', story.environment]]) {
    const s = el('span');
    s.append(document.createTextNode(label + '  '), el('b', value || 'Awaiting plan'));
    meta.append(s);
  }
  banner.append(head, meta);
  panelEl.append(banner);
  const body = el('div', null, 'story-body'), info = el('div', null, 'requirements');
  info.append(
      el('h3', 'Story requirements'),
      el('p',
         story.requirement ||
             'Add requirements in Jira or enter them when creating a local story.'));
  if (story.planSource) {
    const source = el('div', null, 'rule-source');
    source.append(
        el('span', 'Plan source · ', 'source-summary'), document.createTextNode(story.planSource));
    info.append(source);
  }
  if (story.comment) {
    const c = el('div', null, 'rule-source');
    c.append(
        el('span', 'Last local comment · ', 'source-summary'),
        document.createTextNode(story.comment));
    info.append(c);
  }
  const controls = el('div', null, 'story-controls'),
        label = el('label', 'Local comment', 'field-label');
  const input = el('textarea');
  input.id = 'action-comment';
  input.rows = 1;
  input.maxLength = 2000;
  input.placeholder = 'Add context for this action (optional)';
  input.value = state.drafts.get(story.key) || '';
  input.addEventListener('input', () => state.drafts.set(story.key, input.value));
  label.append(input);
  controls.append(label);
  const actions = el('div', null, 'tools'),
        busy =
            Boolean(story.queued || state.pending || guidancePending(story.key)) || !state.online;
  const runButtons = el('div', null, 'tools');
  head.insertBefore(runButtons, head.lastChild);
  for (const [action, caption, may] of [
           ['validate', 'Plan and run', story.canPlan], ['plan', 'Create master', story.canPlan],
           ['run', 'Start '+(story.environment||'TEST')+' run', story.canRun], ...(story.origin==='Demo'?[]:[['beta','Start BETA run',story.canRun]])]) {
    const b = button(
        caption, () => {
          if (action === 'run' || action === 'beta') {
            chosenEnvironment.set(story.key, action === 'beta' ? 'BETA' : story.environment || 'TEST');
            state.filter = 'All';
          }
          return storyAction(story, action);
        },
        'button' + (action === 'validate' ? ' primary' : ''), 'story-' + action);
    b.disabled = busy || may === false || guidanceDirty(story.key);
    if (b.disabled && guidanceDirty(story.key)) b.title = 'Save your guidance first';
    (action === 'run' || action === 'beta' ? runButtons : actions).append(b);
  }
  controls.append(actions);
  if (guidanceDirty(story.key))
    controls.append(
        anchor('#knowledge', 'Save your knowledge edits before validation.', 'draft-note'));
  const master = apiLink(story.masterUrl, 'Open master document ↗');
  if (master) controls.append(master);
  body.append(info, controls);
  panelEl.append(body);
  if (story.replanReason) {
    panelEl.append(el('p', story.replanReason, 'story-state'));
  } else if (story.queued || story.stage === 'Testing' || story.stage === 'Needs attention') {
    panelEl.append(el('p', story.message || 'Waiting for the local worker.', 'story-state'));
  }
  area.append(banner, casePanel(story), panelEl);
  return area;
}
function records(list, evidence) {
  const rows = [];
  const storyLink = s => {
    const a = anchor('#story', s.key, 'doc-link');
    a.addEventListener('click', () => {
      remember(s.key);
      state.filter = 'All';
    });
    return a;
  };
  const runs = list.flatMap(story => (story.runs || []).map(run => ({story, run})))
                   .sort((a, b) => String(b.run.startedAt).localeCompare(String(a.run.startedAt)));
  if (evidence) {
    for (const story of list) {
      const master = apiLink(story.masterUrl, 'Master document');
      if (master) rows.push([storyLink(story), 'Plan', story.title, '—', master]);
      for (const c of story.cases || []) {
        const p = apiLink(c.planUrl, 'Scenario');
        if (p) rows.push([storyLink(story), 'Plan', c.id + ' · ' + c.title, '—', p]);
      }
    }
    for (const {story, run} of runs) {
      const summary = apiLink(run.summaryUrl, 'Run summary');
      if (summary) rows.push([storyLink(story), run.id, 'Run summary', chip(run.status), summary]);
      for (const c of run.cases || [])
        rows.push(
            [storyLink(story), run.id, c.id + ' · ' + c.title, chip(c.status), reportLinks(c)]);
    }
    return panel(
        'Saved reports',
        rows.length ?
            table(['Story', 'Run', 'Report', 'Result', 'Open'], rows, 'Evidence library') :
            empty(
                'No reports yet',
                'A plan creates the first Word documents. Browser runs add evidence and Allure results.'));
  }
  for (const {story, run: r} of runs)
    rows.push([
      r.caseId ? r.id + ' · ' + r.caseId : r.id, storyLink(story), dateText(r.startedAt),
      dateText(r.finishedAt), chip(r.status),
      statuses.map(k => (r.counts?.[k] ?? 0) + ' ' + k.toLowerCase()).join(' · '),
      apiLink(r.summaryUrl, 'Summary') || '—'
    ]);
  return panel(
      'Execution records',
      rows.length ?
          table(
              ['Run', 'Story', 'Started', 'Finished', 'Status', 'Case results', 'Word'], rows,
              'Execution records') :
          empty('No runs yet', 'Choose a story and start validation to record its first run.'));
}
let laneFilter = '';
function jiraTabs(selected) {
  const tabs = el('nav', null, 'lane-tabs');
  tabs.setAttribute('aria-label', 'Jira views');
  for (const lane of ['Test', 'Beta', 'Bugs', 'All Jira']) {
    const tab = button(lane, () => {
      laneFilter = lane;
      if (location.hash === '#overview') draw();
      else location.hash = '#overview';
    }, 'lane-tab');
    tab.setAttribute('aria-pressed', String(lane === selected));
    tabs.append(tab);
  }
  return tabs;
}
function storyInbox(list, jira) {
  const box = el('section', null, 'inbox');
  const board = jira.activeStories || {};
  const selected = laneFilter || 'Test';
  const rowsFor = lane => list.filter(s => s.origin === 'Jira' &&
      Object.hasOwn(board,s.key) && (lane === 'All Jira' || (lane==='Bugs' ? board[s.key].type==='Bug' : board[s.key].lane === lane)));
  box.append(jiraTabs(selected));
  if (!jira.enabled) {box.append(empty('Jira is disconnected','Connect your Jira board to load sprint stories.'));return box;}
  if (!jira.activeStories) {box.append(empty('Waiting for the board','The list appears after a board check completes.'));return box;}
  const rows = rowsFor(selected).sort((a,b)=>a.key.localeCompare(b.key,undefined,{numeric:true}));
  box.append(el('h2',selected),el('p',rows.length+' '+(rows.length===1?'item':'items'),'inbox-hint'));
  if (!rows.length) {box.append(empty('No stories in this view','Choose another tab to see the rest of the sprint.'));return box;}
  box.append(table(['Issue','Summary','Type','Validation'],rows.map(s=>{
    const identity=el('div',null,'inbox-story');const keyLink=anchor('#story',s.key,'doc-link');
    keyLink.onclick=()=>{chosenEnvironment.set(s.key,board[s.key]?.lane==='Beta'?'BETA':s.environment||'TEST');chooseStory(s.key);};
    identity.append(keyLink);
    const activity=[...resultsFor(s,board[s.key]?.lane==='Beta'?'BETA':s.environment||'TEST').values()];
    const failed=activity.filter(c=>c.status==='FAIL').length;
    const blocked=activity.filter(c=>c.status==='BLOCKED').length;
    const result=s.queued?'Queued or running':failed||blocked?[failed && failed+' failed',blocked && blocked+' blocked'].filter(Boolean).join(' · '):activity.length?activity.length+' passed':s.stage==='Needs attention'?s.stage:s.planVersion?'Plan ready':'Awaiting plan';
    return [identity,s.title,board[s.key]?.type||'Story',result];
  }),'Stories for '+selected));
  return box;
}
function draw() {
  const active = document.activeElement;
  const restore = active?.id;
  const selection = ['TEXTAREA', 'INPUT'].includes(active?.tagName) ?
      [active.selectionStart, active.selectionEnd] :
      null;
  const name = view(), title = titles[name];
  get('crumb-view').textContent = title;
  get('page-title').textContent = title;
  document.title = title + ' · VyuhaTrace';
  for (const a of document.querySelectorAll('[data-nav]')) {
    if (a.dataset.nav === name || (name === 'story' && a.dataset.nav === 'overview'))
      a.setAttribute('aria-current', 'page');
    else
      a.removeAttribute('aria-current');
  }
  get('backend-dot').className = state.online ? 'online' :
      state.attempted                         ? 'offline' :
                                                'connecting';
  get('backend-label').textContent = state.online ? 'Connected' :
      state.attempted                             ? 'Reconnecting…' :
                                                    'Connecting…';
  const jira = state.data?.jira || {}, git = state.data?.git || {};
  const status = jira.enabled ? ('Jira · ' + (jira.state || 'Connecting')) : 'Jira disconnected';
  get('jira-info').textContent = git.enabled ? status + '  ·  Git ' + git.state : status;
  get('jira-info').title = [
    jira.message, jira.checkedAt ? 'Last checked ' + dateText(jira.checkedAt) : '', git.message
  ].filter(Boolean).join(' · ');
  const head = get('head-actions');
  head.className = 'header-buttons';
  head.replaceChildren();
  if (name === 'overview') {
    if (jira.enabled) {
      const b = button(
          checkingJira ? 'Checking Jira…' : 'Check Jira now', () => checkJira(false), 'button',
          'check-jira');
      b.disabled = !state.online || checkingJira;
      head.append(b);
    }
  }
  const screen = get('screen'), frag = document.createDocumentFragment();
  if (!state.data) {
    frag.append(panel(
        'Local connection',
        empty(
            state.attempted ? 'Reconnecting to the workspace' : 'Connecting to the workspace',
            state.attempted ?
                'Start VyuhaTrace on this computer. This page retries automatically.' :
                'Reading saved stories and evidence.')));
  } else {
    const list = stories(),
          s = list.find(s => s.key === state.selected) ||
        list.find(s => s.key !== state.data.demoKey) || list[0];
    if (s && state.selected !== s.key) remember(s.key);
    if (!state.online)
      frag.append(
          el('p', 'Showing the last available results while the local connection recovers.',
             'notice'));
    if (state.data.message) frag.append(el('p', state.data.message, 'notice error'));
    if (jira.message &&
        ['Poll failed', 'Needs attention', 'Configuration error'].includes(jira.state))
      frag.append(el('p', 'Jira · ' + jira.message, 'notice error'));
    if (name === 'applications') {
      frag.append(applicationView({
        el, panel, button, empty, chip, dateText, request, post, draw, feedback, online: state.online,
        stories: list, openStory: key => {
          chooseStory(key);
          location.hash = '#story';
        }, addStory: openStoryDialog
      }));
    } else if (name === 'overview') {
      frag.append(storyInbox(list,jira));
    } else if (name === 'story' || name === 'knowledge') {
      if (name === 'story') frag.append(jiraTabs(laneFilter || jira.activeStories?.[s?.key]?.lane || 'Test'));
      if (s) {
        if(name==='knowledge') frag.append(selectors(list.filter(x=>x.origin==='Jira'), s));
        if (name === 'story')
          frag.append(overview(s));
        else
          frag.append(
              knowledgeEditor(s, {el, button, request, draw, feedback, online: state.online}));
      } else
        frag.append(empty(
            'Choose your first story',
            'Add a local story or check Jira to load the available stories.'));
    } else
      frag.append(records(list, name === 'evidence'));
  }
  screen.replaceChildren(frag);
  if (restore && document.activeElement === document.body) {
    const node = get(restore);
    if (node) {
      node.focus({preventScroll: true});
      if (selection && selection[0] !== null && node.setSelectionRange) node.setSelectionRange(...selection);
    }
  }
}
function suggestedProject() {
  const story = stories().find(s => s.key === state.selected);
  return story ? project(story) : '';
}
function openStoryDialog(prefix) {
  const form = get('new-story-form');
  const input = form.elements.namedItem('key');
  if (prefix && !input.value) input.value = prefix + '-';
  get('new-story-error').textContent = '';
  get('new-story').showModal();
  input.focus();
}
get('close-new-story').addEventListener('click', () => get('new-story').close());
get('new-story-form').addEventListener('submit', async e => {
  e.preventDefault();
  const form = e.currentTarget, box = get('new-story-error'), submit = get('create-story');
  const fields = Object.fromEntries(new FormData(form));
  fields.key = fields.key.trim().toUpperCase();
  box.textContent = '';
  submit.disabled = true;
  try {
    await post('/api/local-stories', fields);
    get('new-story').close();
    form.reset();
    if (fetching) await fetching;
    await refresh();
    remember(fields.key);
    location.hash = '#story';
    draw();
    feedback('Local story ' + fields.key + ' is ready for planning.');
  } catch (error) {
    box.textContent = error.message;
  } finally {
    submit.disabled = false;
  }
});
window.addEventListener('hashchange', () => {
  feedback('');
  draw();
});
document.addEventListener('compositionstart', () => {
  composing = true;
});
document.addEventListener('compositionend', () => {
  composing = false;
});
draw();
void refresh();
setInterval(() => {
  void refresh();
  if (view() === 'applications' && state.online) void refreshApplications(request, draw);
}, 3000);
