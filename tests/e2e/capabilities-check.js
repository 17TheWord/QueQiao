// Verify the actual notification against the selected platform and fixed candidate.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { setTimeout: sleep } = require('node:timers/promises');
const WebSocket = require('ws');

const [platform, port = '8080'] = process.argv.slice(2);
const root = path.resolve(__dirname, '../..');
const readVersion = file => fs.readFileSync(path.join(root, file), 'utf8').trim();
const coreVersion = readVersion('tool_version.txt');
const bodyVersion = readVersion('version.txt');
const worldSupport = platform === 'velocity' ? 'unsupported' : 'supported';

function connect(origin) {
  const events = [];
  const pending = new Map();
  const socket = new WebSocket('ws://127.0.0.1:' + port, {
    headers: { 'x-self-name': 'Server', 'x-client-origin': origin },
    handshakeTimeout: 10000
  });
  const opened = new Promise((resolve, reject) => {
    socket.once('open', resolve);
    socket.once('error', reject);
  });
  let sequence = 0;
  socket.on('message', raw => {
    const message = JSON.parse(raw.toString());
    if (message.post_type === 'notice' && message.sub_type === 'server_capabilities') {
      events.push(message);
    } else if (message.post_type === 'response' && pending.has(message.echo)) {
      pending.get(message.echo)(message);
      pending.delete(message.echo);
    }
  });
  async function call(api, data = {}) {
    const echo = origin + '-' + ++sequence;
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        pending.delete(echo);
        reject(new Error(api + ' response timeout'));
      }, 10000);
      pending.set(echo, message => { clearTimeout(timer); resolve(message); });
      socket.send(JSON.stringify({ api, data, echo }));
    });
  }
  return { socket, opened, events, call };
}

async function notice(connection) {
  for (let attempt = 0; attempt < 100; attempt++) {
    if (connection.events.length) break;
    await sleep(100);
  }
  assert.equal(connection.events.length, 1, 'expected one capability notice');
  const event = connection.events[0];
  assert.equal(event.event_name, 'ServerCapabilitiesEvent');
  assert.equal(event.server_type, platform);
  assert(event.server_version);
  assert.equal(event.core_version, coreVersion);
  assert.equal(event.queqiao_version, bodyVersion);
  assert.equal(Object.hasOwn(event, 'schema_version'), false);
  const apis = new Map(event.apis.map(api => [api.name, api]));
  assert.equal(apis.size, event.apis.length);
  assert.deepEqual(apis.get('broadcast').aliases, ['send_msg']);
  for (const name of ['broadcast', 'send_title', 'send_actionbar', 'send_private_msg',
    'get_player', 'get_player_list', 'get_status', 'register_command', 'unregister_command']) {
    assert.equal(apis.get(name)?.support, 'supported', name);
    assert.equal(apis.get(name)?.state, 'supported', name);
  }
  for (const name of ['get_world_list', 'get_world']) {
    assert.equal(apis.get(name)?.support, worldSupport, name);
    assert.equal(apis.get(name)?.state, worldSupport, name);
  }
  assert.equal(apis.get('send_command')?.support, 'supported');
  assert.equal(apis.get('send_command')?.state, 'supported');
  assert.equal(apis.get('send_rcon_command')?.state, 'disabled');
  console.log('PASS notice', platform, event.core_version, event.queqiao_version);
}

async function main() {
  const connections = [];
  try {
    const first = connect('capability-first');
    connections.push(first);
    await first.opened;
    await notice(first);
    assert.equal((await first.call('get_status')).code, 200);
    assert.equal((await first.call('get_world_list')).code, platform === 'velocity' ? 503 : 200);
    assert.equal((await first.call('not_a_real_api')).code, 404);
    const second = connect('capability-second');
    connections.push(second);
    await second.opened;
    await notice(second);
    // The first physical connection must not receive the second connection's notice.
    await sleep(300);
    assert.equal(first.events.length, 1);
    assert.equal(second.events.length, 1);
    assert.equal((await second.call('get_status')).code, 200);
    console.log('PASS separate connection announcements and existing responses');
  } finally {
    for (const connection of connections) connection.socket.terminate();
  }
}

main().catch(error => {
  console.error(error);
  process.exitCode = 1;
});
