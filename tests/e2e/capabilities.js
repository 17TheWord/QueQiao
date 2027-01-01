'use strict';

// Only use these probes on isolated candidate servers with the fixture configuration.
const assert = require('node:assert/strict');
const { once } = require('node:events');
const { readFileSync } = require('node:fs');
const { join } = require('node:path');
const { setTimeout: sleep } = require('node:timers/promises');
const WebSocket = require('ws');

const version = file => readFileSync(join(__dirname, '../..', file), 'utf8').trim();
const bodyVersion = version('version.txt');
const coreVersion = version('tool_version.txt');
const names = [
  'broadcast', 'send_title', 'send_actionbar', 'send_private_msg', 'send_command',
  'get_player', 'get_player_list', 'get_world', 'get_world_list', 'register_command',
  'unregister_command', 'get_status', 'send_rcon_command',
];
const unsupported = {
  gtnh: ['send_title', 'send_actionbar'],
  velocity: ['get_world', 'get_world_list'],
  vanilla: ['get_player', 'get_player_list', 'get_world', 'get_world_list',
    'send_command', 'register_command', 'unregister_command'],
};

function checkNotice(event, loader, status, commandEnabled) {
  assert.equal(event.event_name, 'ServerCapabilitiesEvent');
  assert.equal(event.post_type, 'notice');
  assert.equal(event.sub_type, 'server_capabilities');
  assert.ok(Number.isInteger(event.timestamp));
  assert.equal(event.server_name, 'Server');
  const types = { vanilla: 'origin', cleanroom: 'forge', gtnh: 'forge', folia: 'spigot' };
  assert.equal(event.server_type, types[loader] || loader);
  assert.equal(event.server_type, status.server_type);
  assert.ok(event.server_version && event.server_version !== bodyVersion);
  assert.equal(event.server_version, status.server_version);
  if (loader === 'vanilla') assert.equal(event.server_version, 'unknown');
  assert.equal(event.core_version, coreVersion);
  assert.equal(event.queqiao_version, bodyVersion);
  assert.deepEqual(event.apis.map(a => a.name).sort(), [...names].sort());
  for (const api of event.apis) {
    assert.deepEqual(api.aliases, api.name === 'broadcast' ? ['send_msg'] : [], api.name);
    let support = unsupported[loader]?.includes(api.name) ? 'unsupported' : 'supported';
    // Vanilla replaces the built-in handler. Core treats custom handlers as unknown.
    if (loader === 'vanilla' && api.name === 'send_private_msg') support = 'unknown';
    const disabled = api.name === 'send_rcon_command' || (api.name === 'send_command' && !commandEnabled);
    assert.equal(api.support, support, api.name + '.support');
    assert.equal(api.state, disabled ? 'disabled' : support, api.name + '.state');
  }
}

// Install before open (or synchronously in the reverse peer's connection callback).
// An old request can finish with or without a notice, in either frame order.
function observe(ws) {
  const frames = [];
  let sequence = 0;
  ws.on('message', raw => frames.push(JSON.parse(raw.toString())));
  const notices = () => frames.filter(m => m.sub_type === 'server_capabilities');
  async function request(api, data = {}, code = 200) {
    const echo = 'candidate-' + (++sequence);
    ws.send(JSON.stringify({ api, data, echo }));
    const response = await until(() => frames.find(m => m.post_type === 'response' && m.echo === echo), api);
    assert.equal(response.api, api);
    assert.equal(response.code, code, api);
    return response.data;
  }
  async function verify(loader, commandEnabled) {
    const status = await request('get_status');
    const notice = await until(() => notices()[0], 'server_capabilities');
    checkNotice(notice, loader, status, commandEnabled);
    await request('no_such_legacy_api', {}, 404);
    assert.equal(notices().length, 1);
  }
  return { ws, frames, notices, request, verify };
}

async function until(read, label, timeout = 15000) {
  const end = Date.now() + timeout;
  do {
    const value = read();
    if (value) return value;
    await sleep(25);
  } while (Date.now() < end);
  throw new Error('Timed out waiting for ' + label);
}

function connect(port, headers = {}) {
  return observe(new WebSocket('ws://127.0.0.1:' + port, {
    headers: { 'x-self-name': 'Server', 'x-client-origin': 'candidate-test', ...headers },
    handshakeTimeout: 5000,
  }));
}

async function probeServer(loader, port) {
  const peer = connect(port);
  try {
    await once(peer.ws, 'open');
    const enabled = ['gtnh', 'cleanroom'].includes(loader);
    await peer.verify(loader, enabled);
    await peer.request('send_msg', { message: { text: 'E2E-ALIAS' } });
    if (!enabled) await peer.request('send_command', { command: 'list' }, 503);
    await peer.request('send_rcon_command', { command: 'list' }, 503);
    assert.equal(peer.notices().length, 1);
    console.log('Capability and alias checks passed for', loader);
  } finally {
    peer.ws.close();
  }
}

if (require.main === module) {
  probeServer(...process.argv.slice(2)).catch(error => { console.error(error); process.exitCode = 1; });
}
module.exports = { observe, connect, until, checkNotice };
