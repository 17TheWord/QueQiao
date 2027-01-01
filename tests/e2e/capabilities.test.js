'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const { once } = require('node:events');
const { readFileSync } = require('node:fs');
const { join } = require('node:path');
const { WebSocket, WebSocketServer } = require('ws');
const { checkNotice, observe } = require('./capabilities');
const { scenario } = require('./vanilla-peers');

const root = join(__dirname, '../..');
const text = path => readFileSync(join(root, path), 'utf8').trim();
const types = { cleanroom: 'forge', gtnh: 'forge', folia: 'spigot', vanilla: 'origin' };
const apiNames = ('broadcast send_private_msg send_actionbar send_title send_command get_player ' +
  'get_player_list get_world get_world_list register_command unregister_command').split(' ');

// Read the actual declarations, then model Core's built-in vs replaced route rules.
function fixture(loader, commandEnabled) {
  const vanilla = loader === 'vanilla';
  const dir = loader + '/origin/src/main/' + (vanilla ? 'kotlin' : 'java');
  const source = text(dir + '/com/github/theword/queqiao/' +
    (vanilla ? 'VanillaPlatformContext.kt' : 'PlatformContext.java'));
  const apis = [...source.matchAll(/Api\.([A-Z_]+)(?:, | to )Support\.([A-Z]+)/g)]
    .map(([, name, support]) => ({ name: name.toLowerCase(), support: support.toLowerCase() }));
  assert.deepEqual(apis.map(a => a.name).sort(), [...apiNames].sort());
  if (vanilla) {
    const pm = apis.find(a => a.name === 'send_private_msg');
    assert.equal(pm.support, 'unsupported');
    pm.support = 'unknown';
  }
  apis.push({ name: 'get_status', support: 'supported' }, { name: 'send_rcon_command', support: 'supported' });
  for (const api of apis) {
    api.aliases = api.name === 'broadcast' ? ['send_msg'] : [];
    api.state = api.name === 'send_rcon_command' || (!commandEnabled && api.name === 'send_command')
      ? 'disabled' : api.support;
  }
  return {
    event_name: 'ServerCapabilitiesEvent', post_type: 'notice', sub_type: 'server_capabilities',
    timestamp: 1798761600, server_name: 'Server', server_type: types[loader] || loader,
    server_version: vanilla ? 'unknown' : 'fixture', core_version: text('tool_version.txt'),
    queqiao_version: text('version.txt'), apis,
  };
}

test('all legacy platform declarations and command switches', () => {
  for (const loader of 'cleanroom gtnh fabric forge neoforge vanilla paper folia spigot velocity'.split(' ')) {
    for (const enabled of [true, false]) {
      const notice = fixture(loader, enabled);
      checkNotice(notice, loader, notice, enabled);
    }
  }
});

test('bad versions, duplicate alias and false support fail the probe', () => {
  const status = fixture('velocity', false);
  for (const mutate of [
    n => { n.queqiao_version = n.core_version; },
    n => { n.server_version = n.queqiao_version; },
    n => { n.apis[0].aliases.push('send_msg'); },
    n => { n.apis.find(a => a.name === 'get_world').support = 'supported'; },
    n => { n.apis.find(a => a.name === 'send_command').state = 'unsupported'; },
  ]) {
    const copy = structuredClone(status);
    mutate(copy);
    assert.throws(() => checkNotice(copy, 'velocity', status, false), assert.AssertionError);
  }
});

test('legacy request ignores unrelated echoes, unknown notices and missing capabilities', async () => {
  const server = new WebSocketServer({ host: '127.0.0.1', port: 0 });
  await once(server, 'listening');
  server.on('connection', socket => socket.on('message', raw => {
    const { api, echo } = JSON.parse(raw);
    socket.send(JSON.stringify({ post_type: 'notice', sub_type: 'future_event', echo }));
    socket.send(JSON.stringify({ post_type: 'response', echo: 'other', code: 500 }));
    socket.send(JSON.stringify({ post_type: 'response', echo, api, code: 200, data: 'ok' }));
  }));
  const peer = observe(new WebSocket('ws://127.0.0.1:' + server.address().port));
  try {
    await once(peer.ws, 'open');
    assert.equal(await peer.request('get_status'), 'ok');
  } finally {
    peer.ws.close();
    server.close();
  }
});

// Loopback stand-in for the jar. Send the forward notice before the response and
// the reverse notice after it. The candidate job repeats the scenario on real Core.
async function mockVanilla({ port, reversePort, enabled }) {
  const notice = fixture('vanilla', true);
  function serve(socket, early) {
    if (!enabled) return;
    let announced = early;
    if (early) socket.send(JSON.stringify(notice));
    socket.on('message', raw => {
      const { api, echo } = JSON.parse(raw);
      const [code, data] = ({
        get_status: [200, { server_version: 'unknown', server_type: 'origin' }],
        no_such_legacy_api: [404], get_player_list: [200, []], send_private_msg: [200, { message: '该接口不可用' }],
      })[api] || [503];
      socket.send(JSON.stringify({ api, echo, post_type: 'response', code, data }));
      if (!announced) socket.send(JSON.stringify(notice));
      announced = true;
    });
  }
  const server = new WebSocketServer({ host: '127.0.0.1', port });
  server.on('connection', (socket, { headers }) => {
    if (headers.authorization !== 'Bearer fixture-key' || headers['x-self-name'] !== 'Server' ||
        headers['x-client-origin'] === 'minecraft') return socket.close(1008);
    serve(socket, true);
  });
  await once(server, 'listening');
  let stopped = false;
  let client;
  function dial() {
    if (stopped) return;
    client = new WebSocket('ws://127.0.0.1:' + reversePort + '/minecraft/ws', {
      headers: { Authorization: 'Bearer fixture-key', 'x-self-name': 'Server', 'x-client-origin': 'minecraft' },
    });
    client.on('error', err => assert.match(err.message, /401/));
    client.on('open', () => serve(client, false));
    client.on('close', () => setTimeout(dial, 20));
  }
  dial();
  return () => { stopped = true; client.terminate(); server.close(); };
}

test('mock forward/reverse peers, auth, unicast, reconnect and global disable', async () => {
  await scenario(true, mockVanilla);
  await scenario(false, mockVanilla);
});
