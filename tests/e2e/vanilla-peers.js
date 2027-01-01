'use strict';

// Run the assembled Vanilla jar with both endpoints on loopback. No Minecraft or RCON required.
const assert = require('node:assert/strict');
const { spawn } = require('node:child_process');
const { once } = require('node:events');
const { mkdtempSync, mkdirSync, writeFileSync, rmSync } = require('node:fs');
const { tmpdir } = require('node:os');
const { resolve, join } = require('node:path');
const { setTimeout: sleep } = require('node:timers/promises');
const { createServer } = require('node:net');
const { WebSocketServer, WebSocket } = require('ws');
const { connect, observe, until } = require('./capabilities');

const host = '127.0.0.1';
const auth = { Authorization: 'Bearer fixture-key' };

async function freePort() {
  const socket = createServer().listen(0, host);
  await once(socket, 'listening');
  const { port } = socket.address();
  socket.close();
  await once(socket, 'close');
  return port;
}

async function scenario(enabled, start) {
  const reverse = [];
  const forward = [];
  let upgrades = 0;
  const listener = new WebSocketServer({
    host, port: 0, path: '/minecraft/ws',
    verifyClient({ req }, done) {
      const h = req.headers;
      assert.equal(h['x-self-name'], 'Server');
      assert.equal(h['x-client-origin'], 'minecraft');
      assert.equal(h.authorization, auth.Authorization);
      // Reject before upgrade once. A successful upgrade alone triggers Core's notice.
      done(++upgrades > 1, 401);
    },
  });
  listener.on('connection', socket => reverse.push(observe(socket)));
  await once(listener, 'listening');
  const port = await freePort();
  const open = headers => {
    const peer = connect(port, headers);
    forward.push(peer);
    return peer;
  };
  const reversePort = listener.address().port;
  let stop;
  try {
    stop = await start({ enabled, port, reversePort });
    const first = await until(() => reverse[0], 'reverse connection after 401', 30000);
    assert.equal(upgrades, 2);
    for (const headers of [{}, { Authorization: 'Bearer wrong' }, { ...auth, 'x-self-name': 'wrong' },
      { ...auth, 'x-client-origin': 'minecraft' }]) {
      const denied = open(headers);
      const [code] = await once(denied.ws, 'close', { signal: AbortSignal.timeout(5000) });
      assert.equal(code, 1008);
      assert.deepEqual(denied.frames, []);
    }
    const client = open(auth);
    await once(client.ws, 'open');
    if (!enabled) {
      for (const peer of [client, first]) {
        peer.ws.send(JSON.stringify({ api: 'get_status', data: {}, echo: 'muted' }));
      }
      await sleep(1000);
      for (const peer of [client, first]) {
        assert.equal(peer.ws.readyState, WebSocket.OPEN);
        assert.deepEqual(peer.frames, []);
      }
      return;
    }

    await first.verify('vanilla', true);
    await client.verify('vanilla', true);
    await client.request('get_world_list', {}, 503);
    await client.request('get_world', { name: 'world' }, 503);
    await client.request('register_command', {
      name: 'qqprobe', description: 'Unsupported on Vanilla', lifecycle: 'session',
      listed: false, requires_permission: true,
    }, 503);
    // A placeholder empty player collection is not a live player directory.
    assert.deepEqual(await client.request('get_player_list'), []);
    await client.request('send_command', { command: 'list' }, 503);
    await client.request('send_rcon_command', { command: 'list' }, 503);
    const pm = await client.request('send_private_msg', { nickname: 'test', message: { text: 'test' } });
    assert.equal(pm.message, '该接口不可用');

    first.ws.close(1000, 'reconnect');
    const second = await until(() => reverse[1], 'reverse reconnect');
    await second.verify('vanilla', true);
    await client.request('get_status');
    client.ws.close();
    await once(client.ws, 'close');
    const restored = open(auth);
    await once(restored.ws, 'open');
    await restored.verify('vanilla', true);
    await second.request('get_status');
    assert.equal(upgrades, 3);
    for (const peer of [client, restored, first, second]) {
      assert.equal(peer.notices().length, 1, 'notice must be unicast once per connection');
      assert.ok(!JSON.stringify(peer.frames).includes('fixture-key'));
    }
  } finally {
    for (const peer of [...forward, ...reverse]) peer.ws.terminate();
    listener.close();
    if (stop) await stop();
  }
}

async function startJar({ enabled, port, reversePort }) {
  const cwd = mkdtempSync(join(tmpdir(), 'qq-peer-'));
  const config = join(cwd, 'config', 'QueQiao');
  mkdirSync(config, { recursive: true });
  writeFileSync(join(config, 'config.yml'), `enable: ${enabled}
access_token: "fixture-key"
websocket_server:
  enable: true
  host: "${host}"
  port: ${port}
websocket_client:
  enable: true
  reconnect_interval: 1
  url_list: ["ws://${host}:${reversePort}/minecraft/ws"]
command:
  enable: true
rcon:
  enable: false
`);
  const child = spawn('java', ['-jar', resolve(process.argv[2])], { cwd, stdio: 'inherit' });
  return async () => {
    if (child.exitCode === null && !child.signalCode) {
      const exit = once(child, 'exit');
      child.kill();
      const timer = setTimeout(() => child.kill('SIGKILL'), 5000);
      await exit;
      clearTimeout(timer);
    }
    rmSync(cwd, { recursive: true, force: true });
  };
}

if (require.main === module) {
  (async () => {
    await scenario(true, startJar);
    await scenario(false, startJar);
    console.log('Vanilla forward/reverse capability checks passed');
  })().catch(error => { console.error(error); process.exitCode = 1; });
}
module.exports = { scenario };
