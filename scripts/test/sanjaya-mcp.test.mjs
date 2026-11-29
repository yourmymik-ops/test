import test from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import { once } from 'node:events';
import { spawn } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { createInterface } from 'node:readline';

test('MCP handshake, reads, replay ID, retry scope and loopback route restrictions', async () => {
  const seen = [];
  const queued = new Set();
  const server = http.createServer(async (request, response) => {
    let body = '';
    for await (const chunk of request) body += chunk;
    const payload = body ? JSON.parse(body) : null;
    seen.push([request.method, request.url, payload]);
    const json = (data) => {
      response.setHeader('Content-Type', 'application/json');
      response.end(JSON.stringify(data));
    };
    switch (request.url) {
      case '/api/applications':
        return json({applications:[{projectKey:'TEAM',status:'Ready'}]});
      case '/api/applications/explore':
        return json({projectKey:payload.projectKey, status:'Exploring'});
      case '/api/health':
        return json({ status: 'UP' });
      case '/api/dashboard':
        return json({ stories: [{ key: 'TEAM-9' }], busy: false });
      case '/api/stories/TEAM-9/guidance':
        return json({ projectKnowledge: 'Save before checking Summary.' });
      case '/api/stories/TEAM-9/actions':
        queued.add(payload.requestId);
        return json({ queued: true });
      default:
        response.statusCode = 404;
        return json({});
    }
  });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  const bridge = spawn(
    process.execPath,
    [fileURLToPath(new URL('../sanjaya-mcp.mjs', import.meta.url))],
    {
      env: { ...process.env, AURA_PORT: String(server.address().port) },
      stdio: ['pipe', 'pipe', 'pipe'],
    },
  );
  const lines = createInterface({ input: bridge.stdout });
  const iterator = lines[Symbol.asyncIterator]();
  function send(message) {
    bridge.stdin.write(JSON.stringify({ jsonrpc: '2.0', ...message }) + '\n');
  }
  let id = 0;
  async function ask(method, params) {
    send({ id: ++id, method, params });
    const next = await iterator.next();
    assert.equal(next.done, false);
    const msg = JSON.parse(next.value);
    assert.equal(msg.id, id);
    return msg;
  }
  const call = async (name, args = {}) =>
    (await ask('tools/call', { name, arguments: args })).result;
  try {
    const init = await ask('initialize', {
      protocolVersion: '2025-11-25',
      clientInfo: { name: 'test', version: '1' },
      capabilities: {},
    });
    assert.equal(init.result.protocolVersion, '2025-11-25');
    send({ method: 'notifications/initialized' });
    assert.equal((await ask('tools/list', {})).result.tools.length, 6);
    assert.match((await call('sanjaya_connection')).content[0].text, /UP/);
    assert.match(
      (await call('sanjaya_dashboard', { storyKey: 'TEAM-9' })).content[0].text,
      /TEAM-9/,
    );
    assert.match(
      (await call('sanjaya_story_guidance', { storyKey: 'TEAM-9' })).content[0]
        .text,
      /Save before/,
    );
    assert.match((await call('vyuhatrace_explore_application',{projectKey:'TEAM',url:'https://qa.example.test/events'})).content[0].text,/Exploring/);
    assert.match((await call('vyuhatrace_applications',{projectKey:'TEAM'})).content[0].text,/Ready/);
    const args = {
      storyKey: 'TEAM-9',
      action: 'retry',
      caseId: 'TC-006',
      requestId: '8a446e73-9413-42a2-ad56-03726bad8df6',
      comment: 'Check Summary',
    };
    assert.match(
      (await call('sanjaya_story_action', args)).content[0].text,
      /queued/,
    );
    assert.match(
      (await call('sanjaya_story_action', args)).content[0].text,
      /queued/,
    );
    assert.equal(queued.size, 1);
    const forwarded = seen.at(-1);
    assert.deepEqual(forwarded, [
      'POST',
      '/api/stories/TEAM-9/actions',
      {
        action: 'retry',
        caseId: 'TC-006',
        requestId: args.requestId,
        comment: 'Check Summary',
      },
    ]);
    const requests = seen.length;
    for (const bad of [
      { ...args, storyKey: '../api/dashboard' },
      { ...args, caseId: undefined },
      { ...args, action: 'run' },
      { ...args, requestId: '' },
      { ...args, url: 'https://example.invalid/' },
    ])
      assert.equal((await call('sanjaya_story_action', bad)).isError, true);
    assert.equal(seen.length, requests);
    server.close();
    await once(server, 'close');
    assert.match(
      (await call('sanjaya_connection')).content[0].text,
      /unavailable/,
    );
  } finally {
    bridge.stdin.end();
    lines.close();
    if (bridge.exitCode === null) await once(bridge, 'exit');
    if (server.listening) server.close();
  }
});
