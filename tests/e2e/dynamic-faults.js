#!/usr/bin/env node
// Destructive to a disposable local test server only. See dynamic-faults.md.
const WebSocket = require('ws');
const net = require('net');
const { spawn } = require('child_process');
const readline = require('readline');
const path = require('path');
const assert = require('assert');
const fs = require('fs');

const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
const port = (name, fallback) => {
  const raw = process.env[name] || String(fallback);
  assert(/^\d+$/.test(raw) && +raw > 0 && +raw < 65536, 'Invalid ' + name);
  return +raw;
};
const wsPort = port('QQ_WS_PORT', 8080);
const rconPort = port('QQ_RCON_PORT', 25575);
const jdwpPort = port('QQ_JDWP_PORT', 5007);
const password = process.env.QQ_RCON_PASSWORD || 'queqiao-e2e';
const objective = 'qqf' + Math.random().toString(36).slice(2, 10);
const name = 'qqfault' + Math.random().toString(36).slice(2, 9);
const definition = lifecycle => ({ name, description: 'Fault probe', listed: true,
  requires_permission: false, lifecycle });
let ws;
let sequence = 0;
const pending = new Map();

function connect() {
  return new Promise((resolve, reject) => {
    ws = new WebSocket('ws://127.0.0.1:' + wsPort, {
      headers: { 'x-self-name': encodeURIComponent('Server'), 'x-client-origin': 'fault-probe' },
      handshakeTimeout: 10000,
    });
    ws.on('error', reject);
    ws.on('close', () => {
      for (const p of pending.values()) p.reject(new Error('WebSocket closed'));
      pending.clear();
    });
    ws.on('message', raw => {
      const m = JSON.parse(raw.toString());
      const p = pending.get(m.echo);
      if (m.post_type === 'response' && p) {
        pending.delete(m.echo);
        p.resolve(m);
      }
    });
    ws.once('open', resolve);
  });
}
function api(api, data) {
  return new Promise((resolve, reject) => {
    const echo = 'fault' + ++sequence;
    const timer = setTimeout(() => {
      pending.delete(echo);
      reject(new Error(api + ' response timeout'));
    }, 12000);
    pending.set(echo, {
      resolve: m => { clearTimeout(timer); resolve(m); },
      reject: e => { clearTimeout(timer); reject(e); },
    });
    ws.send(JSON.stringify({ api, data, echo }));
  });
}

// Minecraft RCON. Each command gets its own authenticated connection. Only short
// responses are used, so no multi-packet response assembly is needed.
function rcon(command) {
  return new Promise((resolve, reject) => {
    const socket = net.connect(rconPort, '127.0.0.1');
    let buffer = Buffer.alloc(0), authenticated = false, finished = false;
    const finish = (error, value) => {
      if (finished) return;
      finished = true;
      socket.destroy();
      if (error) reject(error); else resolve(value);
    };
    const send = (id, type, value) => {
      const body = Buffer.from(value, 'utf8');
      const packet = Buffer.alloc(body.length + 14);
      packet.writeInt32LE(body.length + 10, 0);
      packet.writeInt32LE(id, 4);
      packet.writeInt32LE(type, 8);
      body.copy(packet, 12);
      socket.write(packet);
    };
    socket.setTimeout(5000, () => finish(new Error('RCON timed out: ' + command)));
    socket.on('error', e => finish(e));
    socket.on('close', () => { if (!finished) finish(new Error('RCON closed')); });
    socket.on('connect', () => send(1, 3, password));
    socket.on('data', chunk => {
      buffer = Buffer.concat([buffer, chunk]);
      while (buffer.length >= 4) {
        const size = buffer.readInt32LE(0);
        if (size < 10 || size > 1048576) return finish(new Error('Invalid RCON packet'));
        if (buffer.length < size + 4) break;
        const id = buffer.readInt32LE(4), type = buffer.readInt32LE(8);
        const body = buffer.subarray(12, size + 2).toString('utf8');
        buffer = buffer.subarray(size + 4);
        if (id === -1) return finish(new Error('RCON authentication failed'));
        if (!authenticated && id === 1 && type === 2) {
          authenticated = true;
          send(2, 2, command);
        } else if (authenticated && id === 2 && type === 0) {
          return finish(null, body);
        }
      }
    });
  });
}
async function executable(invocation = name) {
  // Reset first so an unsuccessful command cannot reuse a previous success.
  await rcon('scoreboard players set probe ' + objective + ' 0');
  await rcon('execute store success score probe ' + objective + ' run queqiao ' + invocation);
  const result = await rcon('scoreboard players get probe ' + objective);
  const match = result.match(/\bhas (-?\d+) \[/);
  assert(match, 'Unexpected scoreboard response: ' + result);
  return Number(match[1]) === 1;
}
async function fabricArguments() {
  const argName = name + 'args';
  const child = (literal, type) => ({ name: literal, description: 'Argument probe',
    arguments: [{ name: 'value', type, required: true }] });
  const registered = await api('register_command', {
    name: argName, description: 'Argument probe', lifecycle: 'session',
    requires_permission: false, children: [child('word', 'WORD'), child('string', 'STRING')],
  });
  assert(registered.code === 200 && registered.data === argName, JSON.stringify(registered));
  try {
    for (const [suffix, expected] of [
      ['word alpha', true], ['word 中文', false], ['string "中文"', true],
      ['string "中文', false], ['WORD alpha', false],
    ]) {
      assert.strictEqual(await executable(argName + ' ' + suffix), expected,
        'Unexpected Brigadier argument result for ' + suffix);
    }
  } finally {
    const removed = await api('unregister_command', { name: argName });
    assert(removed.code === 200 && removed.data === argName, JSON.stringify(removed));
  }
  console.log('✓ Brigadier WORD, STRING and literal parsing');
}
// Replacing the target with a nonempty directory makes the atomic rename fail
// even on CI workers running as root. The launcher requires a fresh run directory.
async function persistenceFailure(commandDefinition, assertExecution) {
  const filename = process.env.QQ_FAULT_COMMAND_STORE;
  assert(filename && path.basename(filename) === 'custom-commands.json',
    'Missing disposable command store');
  assert(!fs.existsSync(filename), 'Expected fresh command store');
  const backup = filename + '.probe-backup';
  const blocker = path.join(filename, 'probe-blocker');
  const occupy = () => {
    fs.mkdirSync(filename);
    fs.writeFileSync(blocker, 'fault probe');
  };
  const release = () => {
    fs.unlinkSync(blocker);
    fs.rmdirSync(filename);
  };
  const expectFailure = async (apiName, data) => {
    const result = await api(apiName, data);
    assert.strictEqual(result.code, 503, JSON.stringify(result));
    assert(/保存持久化动态命令失败/.test(JSON.stringify(result)),
      'Expected persistence failure: ' + JSON.stringify(result));
  };

  occupy();
  try {
    await expectFailure('register_command', commandDefinition);
    await assertExecution(false);
    const absent = await api('unregister_command', { name });
    assert.strictEqual(absent.code, 404, JSON.stringify(absent));
    assert.strictEqual(fs.readFileSync(blocker, 'utf8'), 'fault probe');
  } finally {
    release();
  }

  const registered = await api('register_command', commandDefinition);
  assert.strictEqual(registered.code, 200, JSON.stringify(registered));
  await assertExecution(true);
  const committed = fs.readFileSync(filename);
  assert(JSON.parse(committed.toString('utf8')).some(item => item.name === name),
    'Successful registration was not saved');

  fs.renameSync(filename, backup);
  try {
    occupy();
    try {
      await expectFailure('unregister_command', { name });
      await assertExecution(true, true);
      assert.strictEqual(fs.readFileSync(blocker, 'utf8'), 'fault probe');
      assert.deepStrictEqual(fs.readFileSync(backup), committed);
    } finally {
      release();
    }
  } finally {
    fs.renameSync(backup, filename);
  }
  const removed = await api('unregister_command', { name });
  assert.strictEqual(removed.code, 200, JSON.stringify(removed));
  await assertExecution(false);
  assert(!JSON.parse(fs.readFileSync(filename, 'utf8')).some(item => item.name === name),
    'Successful unregistration was not saved');
  console.log('✓ Persistence failure rolled back register/unregister; retry saved the expected state');
}

async function paperProbe() {
  const missing = '命令参数或子命令不正确。';
  const rootHelp = '请使用帮助命令查看可用子命令';
  const paperDefinition = lifecycle => ({
    ...definition(lifecycle), arguments: [{ name: 'token', type: 'WORD', required: true }],
  });
  const reply = async suffix => (await rcon('queqiao ' + name + suffix)).trim();
  async function expectRoot() {
    const text = await reply('');
    assert(text.includes(rootHelp) && !text.includes(missing),
      'Expected root help after removal, got: ' + JSON.stringify(text));
  }
  await expectRoot();
  await persistenceFailure(paperDefinition('persistent'), async (expected, recovering = false) => {
    if (recovering) {
      const deadline = Date.now() + 10000;
      while (!(await reply('')).includes(missing)) {
        assert(Date.now() < deadline, 'Persistent command did not recover after rollback');
        await sleep(250);
      }
    }
    const deadline = Date.now() + 7000;
    do {
      if (expected) {
        assert((await reply('')).includes(missing), 'Expected active definition after rollback');
        assert.strictEqual(await reply(' alpha'), '', 'Expected valid dynamic invocation');
      } else {
        const text = await reply(' alpha');
        // A stale platform definition may return an inactive error until reconciliation.
        assert(text !== '', 'Failed persistent registration was executable');
      }
      await sleep(250);
    } while (Date.now() < deadline);
    if (!expected) await expectRoot();
  });
  await expectRoot();
  const registered = await api('register_command', paperDefinition('session'));
  assert(registered.code === 200 && registered.data === name, JSON.stringify(registered));
  const invalid = await reply('');
  assert(invalid.includes(missing), 'Expected dynamic missing-argument reply, got: ' + JSON.stringify(invalid));
  const valid = await reply(' alpha');
  assert.strictEqual(valid, '', 'Expected silent valid invocation, got: ' + JSON.stringify(valid));
  const removed = await api('unregister_command', { name });
  assert(removed.code === 200 && removed.data === name, JSON.stringify(removed));
  await expectRoot();
  const owned = await api('register_command', paperDefinition('connection'));
  assert(owned.code === 200 && owned.data === name, JSON.stringify(owned));
  assert((await reply('')).includes(missing), 'Connection registration positive control failed');
  await new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error('WebSocket close timeout')), 5000);
    ws.once('close', () => { clearTimeout(timer); resolve(); });
    ws.terminate();
  });
  // Observe removal before issuing any new API request.
  let removedOnDisconnect = false;
  for (let i = 0; i < 40; i++) {
    const text = await reply('');
    if (text.includes(rootHelp) && !text.includes(missing)) { removedOnDisconnect = true; break; }
    assert(text.includes(missing), 'Unexpected Paper reply: ' + JSON.stringify(text));
    await sleep(250);
  }
  assert(removedOnDisconnect, 'Paper connection command remained after disconnect');
  await expectRoot();
  await connect();
  const absent = await api('unregister_command', { name });
  assert.strictEqual(absent.code, 404, 'Disconnected definition still in registry');
  console.log('✓ Paper command replies, unregister and disconnect cleanup');
}
async function assertStable(expected, duration = 7000) {
  const deadline = Date.now() + duration;
  do {
    assert.strictEqual(await executable(), expected, 'Unexpected command execution state');
    await sleep(250);
  } while (Date.now() < deadline);
}
function controller(helper = 'FaultThreadControl.java', helperArgs = []) {
  const child = spawn('java', ['--add-modules', 'jdk.jdi',
    path.join(__dirname, helper), String(jdwpPort), ...helperArgs],
  { stdio: ['pipe', 'pipe', 'inherit'] });
  const lines = readline.createInterface({ input: child.stdout });
  const queue = [];
  let waiter, ended;
  lines.on('line', line => {
    if (waiter) { const w = waiter; waiter = null; w.resolve(line); }
    else queue.push(line);
  });
  child.on('error', e => { ended = e; if (waiter) { waiter.reject(e); waiter = null; } });
  // 'close' follows stdout closure, so a final RESUMED line is consumed first.
  child.on('close', code => {
    ended = new Error('JDI helper exited ' + code);
    if (waiter) { waiter.reject(ended); waiter = null; }
  });
  // The debugger may exit or disconnect before the next write.
  child.stdin.on('error', e => { ended = e; if (waiter) { waiter.reject(e); waiter = null; } });
  async function expect(wanted, timeout = 20000) {
    const line = queue.length ? queue.shift() : await new Promise((resolve, reject) => {
      if (ended) return reject(ended);
      const timer = setTimeout(() => { waiter = null; reject(new Error('JDI timeout: ' + wanted)); }, timeout);
      waiter = { resolve: v => { clearTimeout(timer); resolve(v); },
        reject: e => { clearTimeout(timer); reject(e); } };
    });
    assert.strictEqual(line, wanted, 'Unexpected JDI output');
  }
  return { child, expect, send: s => child.stdin.write(s + '\n') };
}
async function suspended(action) {
  const control = controller();
  let requested = false;
  try {
    await control.expect('READY');
    control.send('SUSPEND');
    requested = true;
    await control.expect('SUSPENDED');
    return await action();
  } finally {
    // EOF also makes the helper resume in its finally block.
    if (requested && control.child.stdin.writable && control.child.exitCode === null) {
      control.child.stdin.end('RESUME\n');
      try { await control.expect('RESUMED'); }
      finally { control.child.kill(); }
    } else {
      if (control.child.stdin.writable) control.child.stdin.end();
      control.child.kill();
    }
  }
}
async function partialCommitFailure() {
  const old = await api('register_command', definition('session'));
  assert.strictEqual(old.code, 200, JSON.stringify(old));
  assert.strictEqual(await executable(), true, 'Existing command must execute before injection');
  const otherName = name + 'other';
  const other = await api('register_command', { ...definition('session'), name: otherName });
  assert.strictEqual(other.code, 200, JSON.stringify(other));
  assert.strictEqual(await executable(otherName), true, 'Second registered command must execute');
  const lateName = name + 'partial';
  const control = controller('StopOnCommit.java', ['partial', name]);
  try {
    await control.expect('READY');
    const pending = api('register_command', { ...definition('session'), name: lateName })
      .then(response => ({ response }), error => ({ error }));
    await control.expect('PARTIAL_FAILURE_INJECTED');
    const result = await pending;
    if (result.error) throw result.error;
    const response = result.response;
    assert.strictEqual(response.code, 503, JSON.stringify(response));
    assert(/同步动态命令失败/.test(JSON.stringify(response)),
      'Missing real platform failure diagnostic');
    // First observe the platform before any new WebSocket request can force sync.
    const recoveryDeadline = Date.now() + 10000;
    while (!(await executable()) || !(await executable(otherName))) {
      assert.strictEqual(await executable(lateName), false, 'Failed command executed during recovery');
      assert(Date.now() < recoveryDeadline, 'Previous command projection did not recover');
      await sleep(250);
    }
    const stableDeadline = Date.now() + 7000;
    do {
      assert.strictEqual(await executable(), true, 'Previous command lost after recovery');
      assert.strictEqual(await executable(otherName), true, 'Second previous command lost after recovery');
      assert.strictEqual(await executable(lateName), false, 'Failed command remained executable');
      await sleep(250);
    } while (Date.now() < stableDeadline);
    const absent = await api('unregister_command', { name: lateName });
    assert.strictEqual(absent.code, 404, JSON.stringify(absent));
    const removed = await api('unregister_command', { name });
    assert.strictEqual(removed.code, 200, JSON.stringify(removed));
    const otherRemoved = await api('unregister_command', { name: otherName });
    assert.strictEqual(otherRemoved.code, 200, JSON.stringify(otherRemoved));
    console.log('✓ Real partial platform apply failure rolled back and reconciled automatically');
  } finally {
    if (control.child.exitCode === null) control.child.kill();
  }
}

async function shutdownDuringCommit() {
  const old = await api('register_command', definition('session'));
  assert.strictEqual(old.code, 200, JSON.stringify(old));
  assert.strictEqual(await executable(), true, 'Existing command must execute before shutdown');
  const lateName = name + 'late';
  const control = controller('StopOnCommit.java');
  try {
    await control.expect('READY');
    const pending = api('register_command', { ...definition('session'), name: lateName })
      .then(response => ({ response }), error => ({ error }));
    await control.expect('COMMIT_PENDING');
    await control.expect('STOPPED', 40000);
    const result = await pending;
    if (result.response) {
      assert.strictEqual(result.response.code, 503, JSON.stringify(result.response));
    } else {
      assert(/WebSocket closed/.test(result.error.message), result.error.message);
    }

    // Native Minecraft RCON remains live while the QueQiao Runtime is stopped.
    // Both the previous active command and the in-flight command must be absent
    // from actual execution after the breakpoint is released.
    const deadline = Date.now() + 7000;
    do {
      assert.strictEqual(await executable(), false, 'Old command remained executable');
      assert.strictEqual(await executable(lateName), false, 'In-flight commit resurrected after shutdown');
      await sleep(250);
    } while (Date.now() < deadline);
    console.log('✓ Runtime shutdown invalidated the in-flight real platform commit');
  } finally {
    if (control.child.exitCode === null) control.child.kill();
  }
}

async function timeoutResponse(apiName, data) {
  const start = Date.now();
  const r = await api(apiName, data);
  const elapsed = Date.now() - start;
  assert.strictEqual(r.code, 503, apiName + ': ' + JSON.stringify(r));
  // Require evidence of the platform wait timeout, rejecting generic 503s.
  assert(elapsed >= 4500 && /TimeoutException|超时|timed?\s*out|timeout/i.test(JSON.stringify(r)),
    'No platform timeout evidence: ' + elapsed + 'ms ' + JSON.stringify(r));
}

(async () => {
  const mode = process.env.QQ_FAULT_MODE || 'fabric';
  assert(['fabric', 'paper'].includes(mode), 'Invalid QQ_FAULT_MODE');
  if (mode === 'fabric') assert.strictEqual(process.env.QQ_ALLOW_THREAD_SUSPEND, '1',
    'Set QQ_ALLOW_THREAD_SUSPEND=1 only for a disposable loopback test server');
  let created = false, originalFailure = null;
  try {
    await connect();
    if (mode === 'paper') {
      await paperProbe();
      return;
    }
    await rcon('scoreboard objectives add ' + objective + ' dummy');
    const check = await rcon('scoreboard players set probe ' + objective + ' 0');
    assert(!/unknown|not found|error/i.test(check), 'Cannot create scoreboard: ' + check);
    created = true;
    assert.strictEqual(await executable(), false, 'Probe name already exists');
    if (process.env.QQ_FAULT_SHUTDOWN_ONLY === '1') {
      if (process.env.QQ_FAULT_PARTIAL_APPLY === '1') await partialCommitFailure();
      await shutdownDuringCommit();
      return;
    }

    await suspended(() => timeoutResponse('register_command', definition('session')));
    await assertStable(false);
    console.log('✓ Registration timed out and no command executes after tick thread resumes');

    const registered = await api('register_command', definition('session'));
    assert(registered.code === 200 && registered.data === name, JSON.stringify(registered));
    assert.strictEqual(await executable(), true, 'Registration positive control failed');
    await suspended(() => timeoutResponse('unregister_command', { name }));
    await assertStable(true);
    console.log('✓ Unregistration timed out and previous command remains executable');
    const removed = await api('unregister_command', { name });
    assert(removed.code === 200 && removed.data === name, JSON.stringify(removed));
    assert.strictEqual(await executable(), false);
    await fabricArguments();
    await persistenceFailure(definition('persistent'), async (expected, recovering = false) => {
      if (recovering) {
        const deadline = Date.now() + 10000;
        while (!(await executable())) {
          assert(Date.now() < deadline, 'Persistent command did not recover after rollback');
          await sleep(250);
        }
      }
      await assertStable(expected);
    });

    const owned = await api('register_command', definition('connection'));
    assert(owned.code === 200 && owned.data === name, JSON.stringify(owned));
    assert.strictEqual(await executable(), true, 'Connection ownership positive control failed');
    const logFile = process.env.QQ_FAULT_SERVER_LOG;
    assert(logFile, 'QQ_FAULT_SERVER_LOG is required to verify disconnect timeout');
    const offset = fs.statSync(logFile).size;
    await suspended(async () => {
      await new Promise((resolve, reject) => {
        const timer = setTimeout(() => reject(new Error('WebSocket close timeout')), 5000);
        ws.once('close', () => { clearTimeout(timer); resolve(); });
        // Abrupt transport loss exercises the connection-close cleanup path.
        ws.terminate();
      });
      // The disconnect callback must have reached the platform wait deadline.
      await sleep(6000);
      const timeoutLog = /连接断开[^\n]*平台同步失败[^\n]*(TimeoutException|超时|timed?\s*out|timeout)/i;
      let found = false;
      for (let i = 0; i < 8; i++) {
        const log = fs.readFileSync(logFile).subarray(offset).toString('utf8');
        if (timeoutLog.test(log)) { found = true; break; }
        await sleep(250);
      }
      assert(found, 'No disconnect synchronization timeout in server log');
    });
    await assertStable(false);
    await connect();
    const absent = await api('unregister_command', { name });
    assert.strictEqual(absent.code, 404, 'Disconnected definition still in registry');
    console.log('✓ Disconnect removed the command from execution and registry');
    if (process.env.QQ_FAULT_FULL_LIFECYCLE === '1') {
      await partialCommitFailure();
      await shutdownDuringCommit();
    }
  } catch (error) {
    originalFailure = error;
    throw error;
  } finally {
    if (ws && ws.readyState === WebSocket.OPEN) {
      try { await api('unregister_command', { name }); } catch { /* cleanup */ }
      ws.close();
    }
    if (created) {
      try {
        await rcon('scoreboard objectives remove ' + objective);
      } catch (cleanupError) {
        if (!originalFailure) throw cleanupError;
        console.error('Scoreboard cleanup failed:', cleanupError.message);
      }
    }
  }
})().catch(e => { console.error(e.stack); process.exitCode = 1; });
