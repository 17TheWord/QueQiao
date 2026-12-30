#!/usr/bin/env node
// Only run on the fresh loopback server provisioned by run.sh --legacy-completion.
const assert = require('node:assert/strict');
const { once } = require('node:events');
const { setTimeout: sleep } = require('node:timers/promises');
const protocol = require('minecraft-protocol');
const { autoVersionForge } = require('minecraft-protocol-forge');
const WebSocket = require('ws');
const [version, mcPort, wsPort] = process.argv.slice(2);
assert(['1.7.10', '1.12.2'].includes(version), 'Expected GTNH or Cleanroom');
const username = 'QQProbe' + Math.floor(Math.random() * 10000);
const name = 'qqcompletion';
const ws = new WebSocket('ws://127.0.0.1:' + wsPort, {
  headers: { 'x-self-name': 'Server', 'x-client-origin': 'legacy-completion' },
  handshakeTimeout: 10000,
});
let sequence = 0;
let player;

async function api(apiName, data) {
  const echo = 'legacy-completion-' + (++sequence);
  return new Promise((resolve, reject) => {
    const finish = (error, response) => {
      clearTimeout(timer);
      ws.off('message', receive);
      if (error) reject(error); else resolve(response);
    };
    const receive = raw => {
      const response = JSON.parse(raw.toString());
      if (response.echo === echo && response.post_type === 'response') finish(null, response);
    };
    const timer = setTimeout(() => finish(new Error(apiName + ' response timeout')), 12000);
    ws.on('message', receive);
    ws.send(JSON.stringify({ api: apiName, data, echo }), error => {
      if (error) finish(error);
    });
  });
}

async function checkedApi(apiName, data) {
  const response = await api(apiName, data);
  assert.equal(response.code, 200, JSON.stringify(response));
  return response;
}

async function complete(text) {
  const response = once(player, 'tab_complete', { signal: AbortSignal.timeout(10000) });
  player.write('tab_complete', version === '1.7.10'
    ? { text }
    : { text, assumeCommand: false, lookedAtBlock: undefined });
  const [packet] = await response;
  return packet.matches;
}

async function main() {
  await once(ws, 'open', { signal: AbortSignal.timeout(15000) });
  await checkedApi('register_command', {
    name, description: 'Legacy completion probe', lifecycle: 'session',
    listed: true, requires_permission: false,
    arguments: [
      { name: 'text', type: 'STRING', required: true, suggestions: ['中文 空格', 'plain'] },
      { name: 'code', type: 'WORD', required: true, suggestions: ['alpha', 'beta'] },
    ],
  });
  try {
    player = protocol.createClient({
      host: '127.0.0.1', port: Number(mcPort), version: false, username, auth: 'offline',
    });
    // GTNH requires the FML handshake and advertises its required mod list in status.
    // This keeps the probe aligned with the actual isolated test server modpack.
    autoVersionForge(player);
    // Low-level protocol client also supports 1.7.10, where mineflayer cannot join.
    await once(player, 'login', { signal: AbortSignal.timeout(45000) });
    await sleep(1500);

    const input = '/queqiao ' + name + ' "中';
    assert(!(await complete(input)).includes('"中文 空格"'),
      'Non-OP received a completion for the OP-only root');
    await checkedApi('send_command', { command: 'op ' + username });
    assert((await complete(input)).includes('"中文 空格"'),
      'OP missing opening-quote completion');
    assert((await complete('/queqiao ' + name + ' "中文 空格" a')).includes('alpha'),
      'OP missing next argument completion after closed multi-word string');
    assert(!(await complete('/queqiao ' + name + ' "中文 空')).includes('"中文 空格"'),
      'Unclosed multi-token completion must not replace only the last token');
    console.log('✓ Root OP restriction and quoted STRING completion on ' + version);
    await checkedApi('send_command', { command: 'deop ' + username });
    assert(!(await complete(input)).includes('"中文 空格"'),
      'Removed OP still receives protected root completion');
  } finally {
    if (player) player.end('probe finished');
    await checkedApi('unregister_command', { name });
  }
}

main().catch(error => {
  console.error(error.stack);
  process.exitCode = 1;
}).finally(() => {
  ws.close();
});
