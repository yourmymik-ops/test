const filter = document.getElementById('task-status');
filter.addEventListener('change', () => {
  for (const row of document.querySelectorAll('tr[data-status]')) {
    row.hidden = filter.value !== 'All statuses' && row.dataset.status !== filter.value;
  }
});
