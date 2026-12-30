#!/usr/bin/env node
// Only run on the fresh loopback server provisioned by run.sh --legacy-completion.
const assert = require('node:assert/strict');
const { once } = require('node:events');
const { setTimeout: sleep } = require('node:timers/promises');
const protocol = require('minecraft-protocol');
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

function encodeVarInt(value) {
  const bytes = [];
  do {
    let byte = value & 0x7f;
    value >>>= 7;
    if (value !== 0) byte |= 0x80;
    bytes.push(byte);
  } while (value !== 0);
  return Buffer.from(bytes);
}

function encodeFmlString(value) {
  const encoded = Buffer.from(value, 'utf8');
  return Buffer.concat([encodeVarInt(encoded.length), encoded]);
}

function writeFml(player, data) {
  player.write('custom_payload', { channel: 'FML|HS', data });
}

function completeGtnhHandshake(player, serverInfo) {
  assert.equal(serverInfo?.modinfo?.type, 'FML', 'GTNH server did not advertise FML');
  const mods = serverInfo.modinfo.modList;
  assert(Array.isArray(mods) && mods.length > 0, 'GTNH status omitted its FML mod list');

  return new Promise((resolve, reject) => {
    let settled = false;
    let sawModIdData = false;
    const timer = setTimeout(() => finish(new Error('GTNH FML handshake timeout')), 20000);
    const finish = error => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      player.off('custom_payload', receive);
      player.off('error', onError);
      player.off('end', onEnd);
      if (error) reject(error); else resolve();
    };
    const onError = error => finish(error);
    const onEnd = () => finish(new Error('GTNH client disconnected during FML handshake'));
    const receive = packet => {
      if (packet.channel !== 'FML|HS' || !Buffer.isBuffer(packet.data) || packet.data.length < 1) return;
      const discriminator = packet.data.readUInt8(0);
      if (discriminator === 0) {
        const protocolVersion = packet.data.readUInt8(1);
        player.write('custom_payload', {
          channel: 'REGISTER',
          data: Buffer.from(['FML|HS', 'FML', 'FML|MP', 'FML', 'FORGE'].join('\0')),
        });
        writeFml(player, Buffer.from([1, protocolVersion]));
        const modList = Buffer.concat([
          Buffer.from([2]),
          encodeVarInt(mods.length),
          ...mods.flatMap(mod => [encodeFmlString(mod.modid), encodeFmlString(mod.version)]),
        ]);
        writeFml(player, modList);
      } else if (discriminator === 2) {
        writeFml(player, Buffer.from([0xff, 2]));
      } else if (discriminator === 3) {
        // Forge 1.7.10 sends one ModIdData map here instead of 1.8+ RegistryData.
        sawModIdData = true;
        writeFml(player, Buffer.from([0xff, 3]));
      } else if (discriminator === 0xff && packet.data.length >= 2) {
        const phase = packet.data.readUInt8(1);
        if (phase === 2) {
          writeFml(player, Buffer.from([0xff, 4]));
        } else if (phase === 3) {
          writeFml(player, Buffer.from([0xff, 5]));
          finish();
        } else {
          finish(new Error('Unexpected GTNH FML handshake phase ' + phase + (sawModIdData ? ' after ModIdData' : '')));
        }
      }
    };
    player.on('custom_payload', receive);
    player.on('error', onError);
    player.on('end', onEnd);
  });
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
    const serverInfo = version === '1.7.10'
      ? await protocol.ping({ host: '127.0.0.1', port: Number(mcPort), version })
      : null;
    player = protocol.createClient({
      host: '127.0.0.1', port: Number(mcPort), version, username, auth: 'offline',
    });
    if (version === '1.7.10') player.tagHost = '\0FML\0';
    const gtnhHandshake = version === '1.7.10'
      ? completeGtnhHandshake(player, serverInfo)
      : null;
    // Low-level protocol client also supports 1.7.10, where mineflayer cannot join.
    if (gtnhHandshake) {
      await Promise.all([
        once(player, 'login', { signal: AbortSignal.timeout(45000) }),
        gtnhHandshake,
      ]);
    } else {
      await once(player, 'login', { signal: AbortSignal.timeout(45000) });
      await sleep(1500);
    }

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
