const drafts = new Map();
const testPages = new Map();
const project = key => key.split('-')[0];
export const guidanceDirty = key => Boolean(drafts.get(key)?.dirty);
export const guidancePending = key => Boolean(drafts.get(key)?.saving || testPages.get(key)?.busy);

function fromServer(value) {
  return {
    projectKnowledge: value.projectKnowledge || '',
    storyKnowledge: value.storyKnowledge || '',
    revision: value.revision || '',
    targetConfigured: Boolean(value.targetConfigured),
    actions: Array.isArray(value.actions) ? value.actions : [],
    scenarios: (value.scenarios || []).map(s => ({
                                             title: s.title || '',
                                             steps: [...(s.steps || [])],
                                             expected: s.expected || '',
                                             actionIds: [...(s.actionIds || [])]
                                           })),
    dirty: false,
    saving: false
  };
}
export function invalidateProjectGuidance(projectKey) {
  for (const [key, value] of drafts)
    if (project(key) === projectKey && !value.dirty && !value.saving) drafts.delete(key);
}
const endpoint = key => '/api/stories/' + encodeURIComponent(key) + '/guidance';
async function load(key, helpers, discard = false) {
  const previous = drafts.get(key);
  if (previous?.loading || previous?.saving) return;
  if (discard && previous?.dirty &&
      !window.confirm(
          'Discard unsaved changes for ' + key + ' and load the latest saved guidance?'))
    return;
  const entry = {loading: true};
  drafts.set(key, entry);
  helpers.draw();
  try {
    const result = await helpers.request(endpoint(key));
    if (drafts.get(key) === entry) drafts.set(key, fromServer(result));
  } catch (error) {
    if (drafts.get(key) === entry)
      drafts.set(key, previous?.dirty ? {...previous, error: error.message} : {error: error.message});
  }
  helpers.draw();
}
function notifyDirty(draft) {
  draft.dirty = true;
  const note = document.getElementById('guidance-state');
  if (note) note.textContent = 'Unsaved changes';
  const save = document.getElementById('save-guidance');
  if (save && !draft.saving) save.disabled = false;
  const connect = document.getElementById('connect-test-page');
  if (connect) connect.disabled = true;
}
async function saveGuidance(story, entry, helpers) {
  if (!entry.dirty || entry.saving) return;
  const payload = {
    projectKnowledge: entry.projectKnowledge,
    storyKnowledge: entry.storyKnowledge,
    revision: entry.revision,
    scenarios: entry.scenarios.map(c => ({
                                     title: c.title.trim(),
                                     steps: c.steps.map(s => s.trim()),
                                     expected: c.expected.trim(),
                                     actionIds: c.actionIds.map(s => s.trim()).filter(Boolean)
                                   }))
  };
  if (payload.scenarios.some(
          c => !c.title || !c.expected || !c.steps.length || c.steps.some(s => !s))) {
    entry.error =
        'Each scenario needs a title, at least one complete step, and an expected result.';
    helpers.draw();
    return;
  }
  entry.saving = true;
  entry.error = '';
  helpers.draw();
  try {
    const result = await helpers.request(endpoint(story.key), {
      method: 'PUT',
      headers: {'Content-Type': 'application/json'},
      body: JSON.stringify(payload)
    });
    drafts.set(story.key, fromServer(result));
    for (const [other, v] of drafts)
      if (other !== story.key && project(other) === project(story.key) && !v.dirty && !v.loading)
        drafts.delete(other);

    helpers.feedback('Guidance saved for ' + story.key + '. Create a new plan to use it.');
  } catch (error) {
    entry.error = error.status === 409 ?
        'Guidance changed in another window. Your draft is here. Copy any edits you want to keep before reloading the saved version.' :
        error.message;
    entry.saving = false;
  }
  helpers.draw();
}
export function knowledgeEditor(story, helpers) {
  const {el, button} = helpers, key = story.key;
  const panel = el('section', null, 'panel'), head = el('div', null, 'panel-head');
  head.append(el('h2', 'Planning guidance'), el('span', key, 'mono'));
  panel.append(head);
  const box = el('div', null, 'editor');
  panel.append(box);
  const d = drafts.get(key);
  if (!d || d.loading) {
    box.append(
        el('p',
           helpers.online ? 'Loading local guidance…' : 'Reconnect to load this story’s guidance.',
           'small'));
    if (!d && helpers.online)
      queueMicrotask(() => {
        if (!drafts.has(key)) void load(key, helpers);
      });
    return panel;
  }
  if (!d.scenarios) {
    box.append(
        el('p', d.error || 'Guidance could not be loaded.', 'notice error'),
        button('Retry connection', () => load(key, helpers)));
    return panel;
  }
  const frozen = !helpers.online || guidancePending(key);
  function field(id, title, value, edit, area = true) {
    const wrapper = el('label', title), input = el(area ? 'textarea' : 'input');
    input.id = id;
    input.disabled = frozen;
    input.value = value;
    wrapper.htmlFor = id;
    input.maxLength = id === 'project-knowledge' ? 40000 :
        id === 'story-knowledge'                 ? 24000 :
        area                                     ? 4000 :
                                                   250;
    input.addEventListener('input', () => {
      edit(input.value);
      notifyDirty(d);
    });
    wrapper.append(input);
    return wrapper;
  }
  function change(fn) {
    fn();
    notifyDirty(d);
    helpers.draw();
  }
  const both = el('div', null, 'knowledge-fields');
  both.append(
      field(
          'story-knowledge', 'Story-specific rules · ' + key, d.storyKnowledge,
          v => d.storyKnowledge = v));
  box.append(both);
  box.append(el('h3', 'Additional scenarios'));
  box.append(el(
      'p',
      d.actions.length ?
          'Choose approved workflow actions in execution order to automate a scenario. Its final check must match the expected result.' :
          'Enter manual steps and an expected result. This workflow has no approved action catalog for automating additional scenarios.',
      'small'));
  const list = el('div');
  for (const [i, c] of d.scenarios.entries()) {
    const item = el('div', null, 'scenario-edit'), h = el('div', null, 'story-top');
    const remove = button('Remove scenario', () => change(() => d.scenarios.splice(i, 1)), 'tiny');
    remove.disabled = frozen;
    h.append(el('h3', 'Scenario ' + (i + 1)), remove);
    item.append(h);
    item.append(field('scenario-title-' + i, 'Title', c.title, v => c.title = v, false));
    item.append(el('h3', 'Steps'));
    for (const [j, value] of c.steps.entries()) {
      const row = el('div', null, 'step-edit'), input = el('input');
      input.id = 'step-' + i + '-' + j;
      input.value = value;
      input.disabled = frozen;
      input.maxLength = 2000;
      input.setAttribute('aria-label', 'Scenario ' + (i + 1) + ', step ' + (j + 1));
      input.addEventListener('input', () => {
        c.steps[j] = input.value;
        notifyDirty(d);
      });
      const b = button('Remove', () => change(() => c.steps.splice(j, 1)), 'tiny');
      b.disabled = frozen || c.steps.length === 1;
      b.setAttribute('aria-label', 'Remove step ' + (j + 1));
      row.append(el('span', j + 1, 'index'), input, b);
      item.append(row);
    }
    const addStep = button('Add step', () => {
      change(() => c.steps.push(''));
      document.getElementById('step-' + i + '-' + (c.steps.length - 1))?.focus();
    }, 'tiny');
    addStep.disabled = frozen;
    item.append(addStep);
    item.append(field('scenario-expect-' + i, 'Expected result', c.expected, v => c.expected = v));
    if (d.actions.length || c.actionIds.length) {
      const actions = el('div');
      actions.append(el('h3', 'Browser actions'));
      for (const [j, id] of c.actionIds.entries()) {
        const row = el('div', null, 'step-edit'), sel = el('select');
        sel.id = 'action-' + i + '-' + j;
        sel.setAttribute('aria-label', 'Browser action ' + (j + 1));
        sel.add(new Option('Choose a workflow action', ''));
        if (id && !d.actions.some(a => a.id === id)) sel.add(new Option(id + ' (unavailable)', id));
        for (const a of d.actions)
          sel.add(new Option(a.id + (a.description ? ' · ' + a.description : ''), a.id));
        sel.value = id;
        sel.disabled = frozen;
        sel.addEventListener('change', () => {
          c.actionIds[j] = sel.value;
          notifyDirty(d);
        });
        const rem = button('Remove', () => change(() => c.actionIds.splice(j, 1)), 'tiny');
        rem.disabled = frozen;
        row.append(el('span', j + 1, 'index'), sel, rem);
        actions.append(row);
      }
      const add = button('Add browser action', () => {
        change(() => c.actionIds.push(''));
        document.getElementById('action-' + i + '-' + (c.actionIds.length - 1))?.focus();
      }, 'tiny');
      add.disabled = frozen || !d.actions.length;
      actions.append(add);
      item.append(actions);
    }
    list.append(item);
  }
  box.append(list);
  const plus = button('Add scenario', () => {
    change(() => d.scenarios.push({title: '', steps: [''], expected: '', actionIds: []}));
    document.getElementById('scenario-title-' + (d.scenarios.length - 1))?.focus();
  });
  plus.disabled = frozen;
  box.append(plus);
  if (d.error) box.append(el('p', d.error, 'notice error'));
  const foot = el('div', null, 'editor-footer');
  const save = button(
      d.saving ? 'Saving…' : 'Save guidance', () => saveGuidance(story, d, helpers),
      'button primary', 'save-guidance');
  save.disabled = frozen || !d.dirty;
  const reload = button('Reload saved', () => load(key, helpers, true), 'button');
  reload.disabled = frozen;
  const note = el('span', d.dirty ? 'Unsaved changes' : 'Saved guidance', 'editor-message');
  note.id = 'guidance-state';
  foot.append(save, reload, note);
  box.append(foot);
  if (!d.targetConfigured && story.key !== 'DEMO-101') box.append(testPageForm(story, d, helpers));
  return panel;
}
function testPageForm(story, guidance, helpers) {
  const {el} = helpers;
  const target = testPages.get(story.key) || {fields: {}, open: false, busy: false, error: ''};
  testPages.set(story.key, target);
  const details = el('details', null, 'target-config');
  details.open = target.open;
  details.addEventListener('toggle', () => {
    target.open = details.open;
  });
  details.append(el('summary', 'Connect a test page'));
  const form = el('form', null, 'target-form');
  form.append(el(
      'p',
      'Set up a read-only browser check for this story. Choose a page and the text that confirms the business outcome.',
      'small'));
  const fields = [
    ['environment', 'Environment', 'TEST'],
    ['url', 'Test page URL', 'https://test.example.com/requests'],
    ['selector', 'Page element (CSS selector)', 'h1'],
    ['text', 'Exact text on the page', 'Request overview'],
    ['expected', 'Expected business result', 'The request heading reads Request overview.']
  ];
  for (const [name, title, example] of fields) {
    const label = el('label', title);
    const input = el('input');
    input.id = 'test-page-' + name;
    input.name = name;
    input.required = true;
    input.value = target.fields[name] || '';
    input.placeholder = example;
    input.disabled = target.busy || !helpers.online;
    input.autocomplete = 'off';
    if (name === 'url') input.type = 'url';
    input.addEventListener('input', () => {
      target.fields[name] = input.value;
    });
    label.append(input);
    form.append(label);
  }
  const submit = el('button', target.busy ? 'Saving…' : 'Save test page', 'button');
  submit.type = 'submit';
  submit.id = 'connect-test-page';
  submit.disabled = target.busy || !helpers.online || guidance.dirty || guidance.saving;
  form.append(submit);
  if (guidance.dirty)
    form.append(el('p', 'Save your guidance changes before connecting the page.', 'draft-note'));
  if (target.error) form.append(el('p', target.error, 'notice error'));
  form.addEventListener('submit', async e => {
    e.preventDefault();
    if (target.busy || guidance.dirty || guidance.saving) return;
    target.busy = true;
    target.error = '';
    helpers.draw();
    try {
      const url = '/api/stories/' + encodeURIComponent(story.key) + '/test-page';
      await helpers.request(url, {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify(target.fields)
      });
      testPages.delete(story.key);
      await load(story.key, helpers);
      helpers.feedback('Test page saved. Plan and run ' + story.key + ' to execute the check.');
    } catch (error) {
      target.error = error.message;
      target.busy = false;
      helpers.draw();
    }
  });
  details.append(form);
  return details;
}
window.addEventListener('beforeunload', event => {
  if ([...drafts.values()].some(v => v.dirty)) {
    event.preventDefault();
    event.returnValue = '';
  }
});
