const labels = { A: 'Review intake', B: 'Check documents', C: 'Approve launch' };
const statuses = ['Not Started', 'In Progress', 'Completed'];
const stale = new URLSearchParams(location.search).get('fixture') === 'stale-summary';
const storageKey = 'aura-demo-event-v1/' + (stale ? 'stale' : 'healthy');
const initial = () => ['A', 'B', 'C'].map(id => ({ id, status: statuses[0] }));
const byId = id => document.querySelector('[data-testid="' + id + '"]');
const copy = rows => rows.map(row => ({ ...row }));

function load() {
  try {
    const rows = JSON.parse(localStorage.getItem(storageKey));
    if (Array.isArray(rows) && rows.length === 3 && new Set(rows.map(row => row.id)).size === 3 &&
        rows.every(row => Object.hasOwn(labels, row.id) && statuses.includes(row.status))) return rows;
  } catch { /* The demo can still open with a new fixture. */ }
  return initial();
}

let saved = load();
let draft = copy(saved);
let dragged = null;
let panel = 'details';
document.getElementById('fixture-label').textContent = stale ? 'Stale summary example' : 'Healthy example';
function badge(text) {
  const span = document.createElement('span');
  span.className = 'task-id';
  span.textContent = text;
  return span;
}
function title(id) {
  const strong = document.createElement('strong');
  strong.className = 'task-title';
  strong.textContent = labels[id];
  return strong;
}
function move(id, targetIndex, focus) {
  const source = draft.findIndex(row => row.id === id);
  if (source < 0 || targetIndex < 0 || targetIndex >= draft.length || source === targetIndex) return;
  const [row] = draft.splice(source, 1);
  draft.splice(targetIndex, 0, row);
  render();
  if (focus) byId(focus)?.focus();
  byId('saved-message').textContent = 'Task sequence changed. Save to keep this order.';
}
function arrow(row, index, offset) {
  const button = document.createElement('button');
  const action = offset === -1 ? 'up' : 'down';
  button.type = 'button';
  button.dataset.testid = action + '-' + row.id;
  button.setAttribute('aria-label', 'Move ' + labels[row.id] + ' ' + action);
  button.textContent = offset === -1 ? '↑' : '↓';
  button.disabled = index + offset < 0 || index + offset >= draft.length;
  button.addEventListener('click', () => move(row.id, index + offset, button.dataset.testid));
  return button;
}
function editRow(row, index) {
  const li = document.createElement('li');
  li.draggable = true;
  li.dataset.testid = 'task-' + row.id;
  li.addEventListener('dragstart', event => {
    dragged = row.id;
    event.dataTransfer.setData('text/plain', row.id);
    event.dataTransfer.effectAllowed = 'move';
  });
  li.addEventListener('dragend', () => { dragged = null; });
  li.addEventListener('dragover', event => { if (dragged) event.preventDefault(); });
  li.addEventListener('drop', event => {
    event.preventDefault();
    const source = draft.findIndex(entry => entry.id === dragged);
    if (source >= 0 && dragged !== row.id) move(dragged, source < index ? index - 1 : index);
    dragged = null;
  });
  const select = document.createElement('select');
  select.dataset.testid = 'task-status-' + row.id;
  select.setAttribute('aria-label', labels[row.id] + ' status');
  for (const state of statuses) select.add(new Option(state, state, false, state === row.status));
  select.addEventListener('change', () => {
    row.status = select.value;
    byId('saved-message').textContent = 'Task status changed. Save to keep this update.';
  });
  li.append(badge(row.id), title(row.id), select, arrow(row, index, -1), arrow(row, index, 1));
  return li;
}
function render() {
  byId('task-list').replaceChildren(...draft.map(editRow));
  byId('order-value').textContent = draft.map(row => row.id).join(', ');
  const summary = stale ? initial().map(row => saved.find(entry => entry.id === row.id)) : saved;
  byId('summary-list').replaceChildren(...summary.map(row => {
    const li = document.createElement('li');
    li.dataset.testid = 'summary-' + row.id;
    const state = document.createElement('span');
    state.dataset.testid = 'status-' + row.id;
    state.textContent = row.status;
    li.append(badge(row.id), title(row.id), state);
    return li;
  }));
  byId('summary-order-value').textContent = summary.map(row => row.id).join(', ');
  for (const name of ['details', 'summary']) {
    document.getElementById(name).hidden = name !== panel;
    byId(name + '-tab').setAttribute('aria-pressed', String(name === panel));
  }
}
for (const name of ['details', 'summary']) {
  byId(name + '-tab').addEventListener('click', () => { panel = name; render(); });
}
byId('save-order').addEventListener('click', () => {
  try {
    localStorage.setItem(storageKey, JSON.stringify(draft));
    saved = copy(draft);
    render();
    byId('saved-message').textContent = 'Changes saved.';
  } catch {
    byId('saved-message').textContent = 'Could not save this event. Browser storage is unavailable.';
  }
});
byId('cancel-order').addEventListener('click', () => {
  draft = copy(saved);
  render();
  byId('saved-message').textContent = 'Unsaved changes discarded.';
});
render();
