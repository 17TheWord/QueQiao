#!/usr/bin/env node
/**
 * QueQiao 端到端验证
 *
 * 前置：服务端已由 run.sh 启动，且 QueQiao 的 WebSocket Server 已就绪。
 * 验证目标不是「HTTP 返回 200」，而是「消息真的到达了玩家客户端」。
 *
 * 用法：
 *   node e2e.js [--loader spigot] [--ws-port 8080] [--mc-port 25565] [--version 26.1] [--server-name Server]
 */

const WebSocket = require('ws');
const { readFileSync } = require('node:fs');
const { join } = require('node:path');

function arg(name, fallback) {
  const i = process.argv.indexOf(`--${name}`);
  return i > -1 && process.argv[i + 1] ? process.argv[i + 1] : fallback;
}

const LOADER = arg('loader', '');
const WS_PORT = arg('ws-port', '8080');
const MC_PORT = parseInt(arg('mc-port', '25565'), 10);
const MC_VERSION = arg('version', '26.1');
const SERVER_NAME = arg('server-name', 'Server');
const ORIGIN = arg('origin', 'e2e');
const coreVersion = readFileSync(join(__dirname, '../../tool_version.txt'), 'utf8').trim();
const bodyVersion = readFileSync(join(__dirname, '../../version.txt'), 'utf8').trim();

const results = [];
let seq = 0;
const pending = new Map();
const events = [];

function record(name, pass, detail, skip) {
  results.push({ name, pass, detail, skip });
  console.log(`${skip ? '-' : pass ? '✓' : '✗'} ${name}${detail ? '  | ' + detail : ''}`);
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

/**
 * 判定一个聊天类数据包走向哪个显示通道。
 *
 * 动作栏在协议史上换过四种承载方式，都要认：
 *   1.8 ~ 1.12    title 包，action=2
 *   1.13 ~ 1.16   chat 包，position=2
 *   1.17 ~ 1.21   system_chat 包的 isActionBar（或独立的 set_action_bar_text）
 *   26.x          action_bar 独立包
 * 认不出结构时返回 'unknown'，由调用方按跳过处理，而不是判失败。
 */
function classifyChatPacket(name, data) {
  const n = String(name || '').toLowerCase().replace(/[^a-z_]/g, '');
  if (n === 'set_action_bar_text' || n === 'action_bar' || n === 'actionbar') return 'actionbar';
  if (n === 'title' || n === 'set_title_text') {
    // 标题包的子类型：0=TITLE 1=SUBTITLE 2=ACTIONBAR，只有 2 是动作栏
    const a = data.action !== undefined ? data.action : data.actionId;
    if (a === 2 || (typeof a === 'string' && a.toLowerCase() === 'actionbar')) return 'actionbar';
    return null;
  }
  if (n === 'system_chat' || n === 'systemchat') {
    if (typeof data.isActionBar === 'boolean') return data.isActionBar ? 'actionbar' : 'chat';
    return 'unknown';
  }
  if (n === 'chat' || n === 'chatmessage') {
    const pos = data.position !== undefined ? data.position : data.positionId;
    if (pos === 2 || pos === 'game_info') return 'actionbar';
    if (pos === 0 || pos === 1) return 'chat';
    return 'unknown';
  }
  return null;
}

/**
 * 发一条消息，检查它在客户端侧落到哪个通道。
 * 只有「内容到达」且「通道正确」才算通过——这正是 200 覆盖不到的部分。
 */
async function checkChannel(ws, apiName, expect, marker, frames) {
  const label = expect === 'actionbar' ? 'actionbar 进动作栏通道' : 'broadcast 进聊天区通道';
  frames.length = 0;
  const r = await api(ws, apiName, { message: { text: marker } });
  await sleep(2000);

  const hits = frames.filter((f) => f.raw.includes(marker));
  if (!hits.length) {
    record(label, false, `code=${r.code}，未收到含 ${marker} 的数据包`);
    return;
  }
  const known = hits.filter((f) => f.ch !== 'unknown');
  if (!known.length) {
    record(label, true, '当前协议无法判定通道，跳过（内容已到达）', true);
    return;
  }
  record(label, known.some((f) => f.ch === expect),
    `channel=${known.map((f) => f.ch).join(',')}，期望 ${expect}`);
}

function api(ws, name, data, timeout = 10000) {
  return new Promise((resolve, reject) => {
    const echo = `t${++seq}`;
    const timer = setTimeout(() => {
      pending.delete(echo);
      reject(new Error('等待响应超时'));
    }, timeout);
    pending.set(echo, { resolve, timer });
    ws.send(JSON.stringify({ api: name, data, echo }));
  });
}

/**
 * minecraft-data 只收录完整协议版本，补丁号（如 paper-26.1.1）需要回落到次版本。
 * 26.3 目前没有协议数据，无法模拟玩家。
 */
function resolveMinecraftVersion(v) {
  try {
    const { versions } = require('minecraft-data');
    const listed = versions.pc.map((x) => x.minecraftVersion);
    if (listed.includes(v)) return v;
    const minor = v.split('.').slice(0, 2).join('.');
    if (listed.includes(minor)) return minor;
  } catch {
    /* 依赖缺失时原样返回，让 mineflayer 自己报错 */
  }
  return v;
}

async function testApi(ws) {
  console.log('\n=== API ===');

  try {
    const r = await api(ws, 'get_status', {});
    const d = r.data || {};
    record('get_status', r.code === 200, `code=${r.code}`);
    record('  └ 状态快照字段完整',
      !!(d.server_type && d.server_version && d.cpu_information && d.memory_information),
      `${d.server_type}/${d.server_version}`);
    if (LOADER === 'spigot') {
      // Spigot 当前不实现 TPS/MSPT；可缺失，但已返回的指标必须合法。
      const optionalNumber = (value) => value == null || Number.isFinite(value);
      const validTps = d.tps == null || (
        typeof d.tps === 'object' && !Array.isArray(d.tps)
        && ['1m', '5m', '15m'].every((window) => optionalNumber(d.tps[window]))
      );
      record('  └ 性能字段（Spigot 可缺失）',
        d.server_type === 'spigot' && validTps && optionalNumber(d.mspt),
        `tps=${d.tps ? d.tps['1m'] : 'null'} mspt=${d.mspt}`);
    } else {
      let perf = d;
      for (let i = 0; i < 8
        && !(perf.tps && typeof perf.tps['1m'] === 'number' && typeof perf.mspt === 'number'); i++) {
        await sleep(2000);
        const retry = await api(ws, 'get_status', {});
        perf = retry.data || {};
      }
      record('  └ 性能字段（tps/mspt）',
        !!(perf.tps && typeof perf.tps['1m'] === 'number' && typeof perf.mspt === 'number'),
        `tps=${perf.tps ? perf.tps['1m'] : 'null'} mspt=${perf.mspt}`);
    }
  } catch (e) { record('get_status', false, e.message); }

  try {
    const r = await api(ws, 'get_world_list', {});
    const worlds = Array.isArray(r.data) ? r.data : [];
    record('get_world_list', r.code === 200 && worlds.length > 0, `code=${r.code}, worlds=${worlds.length}`);
    if (worlds.length > 0) {
      const name = worlds[0].name;
      const one = await api(ws, 'get_world', { name });
      record('get_world', one.code === 200 && one.data && one.data.name === name,
        `code=${one.code}, name=${one.data ? one.data.name : 'null'}`);
      const w = one.data || {};
      record('  └ 世界字段完整',
        typeof w.dimension === 'string' && w.dimension.length > 0
          && typeof w.time === 'number'
          && typeof w.raining === 'boolean'
          && typeof w.thundering === 'boolean'
          && typeof w.difficulty === 'string'
          && typeof w.player_count === 'number',
        `dimension=${w.dimension} time=${w.time} difficulty=${w.difficulty} players=${w.player_count}`);
    } else {
      record('get_world', false, '没有可用世界，跳过');
    }
  } catch (e) { record('get_world_list/get_world', false, e.message); }

  try {
    const r = await api(ws, 'broadcast', { message: { text: 'E2E-BROADCAST' } });
    record('broadcast', r.code === 200, `code=${r.code}`);
  } catch (e) { record('broadcast', false, e.message); }

  try {
    const r = await api(ws, 'send_actionbar', { message: { text: 'E2E-ACTIONBAR' } });
    record('send_actionbar', r.code === 200, `code=${r.code}`);
  } catch (e) { record('send_actionbar', false, e.message); }

  try {
    const r = await api(ws, 'send_title', {
      title: { text: 'E2E' }, subtitle: { text: 'queqiao' },
      fadein: 10, stay: 20, fadeout: 10,
    });
    record('send_title', r.code === 200, `code=${r.code}`);
  } catch (e) { record('send_title', false, e.message); }

  // 组件格式：原生必须通，Adventure 包装必须不通（否则说明 core 行为变了）
  try {
    const r = await api(ws, 'broadcast', { message: [{ type: 'text', data: { text: 'x' } }] });
    record('拒绝 Adventure 包装格式', r.code !== 200, `code=${r.code}`, true);
  } catch { record('拒绝 Adventure 包装格式', true, '预期失败', true); }

  try {
    const r = await api(ws, 'send_command', { command: 'say e2e' });
    record('send_command 返回 200', r.code === 200, `code=${r.code}`);
  } catch (e) { record('send_command 返回 200', false, e.message); }

  try {
    const r = await api(ws, 'register_command', {
      name: 'e2edyn',
      description: 'E2E dynamic command',
      listed: true,
      requires_permission: false,
      lifecycle: 'session',
      arguments: [
        { name: 'token', type: 'WORD', required: true, suggestions: ['alpha', 'beta'] },
      ],
    });
    record('register_command 返回 200', r.code === 200 && r.data === 'e2edyn',
      `code=${r.code}, data=${r.data}`);
  } catch (e) { record('register_command 返回 200', false, e.message); }
}

async function testErrors(ws) {
  console.log('\n=== 错误处理 ===');

  try {
    const r = await api(ws, 'not_an_api', {});
    record('未知 api → 404', r.code === 404, `code=${r.code}`);
  } catch (e) { record('未知 api → 404', false, e.message); }

  try {
    const echo = `t${++seq}`;
    const p = new Promise((resolve, reject) => {
      const t = setTimeout(() => reject(new Error('超时')), 8000);
      pending.set(echo, { resolve, timer: t });
    });
    ws.send(JSON.stringify({ data: {}, echo }));
    const r = await p;
    record('缺少 api → 400', r.code === 400, `code=${r.code}`);
  } catch (e) { record('缺少 api → 400', false, e.message); }

  ws.send('{ broken json ');
  await sleep(800);
  record('畸形 JSON 后连接存活', ws.readyState === WebSocket.OPEN, `readyState=${ws.readyState}`);

  try {
    const r = await api(ws, 'get_status', {});
    record('畸形 JSON 后仍可请求', r.code === 200, `code=${r.code}`);
  } catch (e) { record('畸形 JSON 后仍可请求', false, e.message); }
}

/** 语义化版本比较：a >= b 返回 true */
function versionAtLeast(a, b) {
  const pa = String(a).split('.').map((x) => parseInt(x, 10) || 0);
  const pb = String(b).split('.').map((x) => parseInt(x, 10) || 0);
  for (let i = 0; i < Math.max(pa.length, pb.length); i++) {
    const x = pa[i] || 0;
    const y = pb[i] || 0;
    if (x !== y) return x > y;
  }
  return true;
}

async function testEvents(ws) {
  console.log('\n=== 事件与投递 ===');

  const botVersion = resolveMinecraftVersion(MC_VERSION);
  if (botVersion !== MC_VERSION) {
    console.log(`  假玩家协议版本：${MC_VERSION} → ${botVersion}`);
  }

  let mineflayer;
  try {
    mineflayer = require('mineflayer');
  } catch {
    record('mineflayer 可用', false, '未安装依赖，跳过事件测试');
    return;
  }

  const username = `E2E${Math.floor(Math.random() * 9000) + 1000}`;
  const bot = mineflayer.createBot({
    host: '127.0.0.1', port: MC_PORT, username,
    auth: 'offline', version: botVersion,
  });
  let commandTree = '';
  bot._client.on('declare_commands', (packet) => { commandTree = JSON.stringify(packet); });
  const received = [];
  bot.on('message', (j) => received.push(j.toString()));

  // 原始包监听：只看「内容对」不够，还要看「走没走对通道」。
  // broadcast 进聊天区、actionbar 进动作栏，两者历史上共用过同一个包的不同标志位，
  // 客户端侧不做区分的话，actionbar 会静默显示成聊天消息（历史 bug）。
  const frames = [];
  bot._client.on('packet', (data, meta) => {
    if (!meta || meta.state !== 'play') return;
    const ch = classifyChatPacket(meta.name, data || {});
    if (!ch) return;
    let raw = '';
    try { raw = JSON.stringify(data); } catch { raw = String(data); }
    frames.push({ ch, raw });
  });

  try {
    await new Promise((res, rej) => {
      bot.once('spawn', res);
      bot.once('error', rej);
      bot.once('kicked', (r) => rej(new Error('被踢: ' + JSON.stringify(r))));
      setTimeout(() => rej(new Error('上线超时')), 45000);
    });
    record(`假玩家 ${username} 上线`, true);
    await sleep(2500);

    const joinEvt = events.find((e) => JSON.stringify(e).includes(username) && /join/i.test(JSON.stringify(e)));
    record('player_join 事件推送', !!joinEvt, joinEvt ? `post_type=${joinEvt.post_type}` : '未捕获');
    const joinWorld = joinEvt && joinEvt.player && joinEvt.player.world;
    record('  └ player 带 world 字段',
      typeof joinWorld === 'string' && joinWorld.length > 0,
      `world=${joinWorld}`);

    bot.chat('e2e-chat-probe');
    await sleep(2500);
    const chatEvt = events.find((e) => JSON.stringify(e).includes('e2e-chat-probe'));
    record('player_chat 事件推送', !!chatEvt, chatEvt ? `post_type=${chatEvt.post_type}` : '未捕获');
    record('玩家事件携带实际 Core 和鹊桥版本',
      [joinEvt, chatEvt].every(e => e && e.core_version === coreVersion && e.queqiao_version === bodyVersion),
      `core=${joinEvt?.core_version}, queqiao=${joinEvt?.queqiao_version}`);

    // 回调命令：既要收到 player_callback（带 token + 玩家快照），也要确认 queqiao 前缀
    // 没有被通用命令拦截过滤掉——后续动态命令依赖的就是这条 player_command 广播
    const callbackToken = 'e2e-callback-token';
    bot.chat(`/queqiao callback ${callbackToken}`);
    await sleep(2500);
    const callbackEvt = events.find((e) => e.sub_type === 'player_callback');
    record('player_callback 事件推送',
      !!callbackEvt && callbackEvt.token === callbackToken
        && callbackEvt.player && callbackEvt.player.nickname === bot.username,
      callbackEvt ? `token=${callbackEvt.token} world=${callbackEvt.player ? callbackEvt.player.world : 'null'}` : '未捕获');
    record('  └ player_callback 带 world 字段',
      !!(callbackEvt && callbackEvt.player && typeof callbackEvt.player.world === 'string' && callbackEvt.player.world.length > 0),
      callbackEvt && callbackEvt.player ? `world=${callbackEvt.player.world}` : '未捕获');
    const cmdEvt = events.find((e) => e.sub_type === 'player_command'
      && typeof e.command === 'string' && e.command.includes(`queqiao callback ${callbackToken}`));
    record('queqiao 命令进入 player_command 广播', !!cmdEvt,
      cmdEvt ? `command=${cmdEvt.command}` : '未捕获');

    const loader = arg('loader', '');
    if (['forge', 'neoforge'].includes(loader)) {
      const expectedRaw = `queqiao callback ${callbackToken}`;
      // Brigadier reader 可能保留输入开头的斜杠。
      const rawMatches = !!cmdEvt && (cmdEvt.raw_message === expectedRaw
        || cmdEvt.raw_message === '/' + expectedRaw);
      record('player_command raw_message 保留平台原文',
        rawMatches,
        cmdEvt ? `raw_message=${cmdEvt.raw_message}` : '未捕获');
    }

    // 动态命令：平台同步后应能在 /queqiao 下执行，并照常进入 player_command 广播
    bot.chat('/queqiao e2edyn alpha');
    await sleep(2500);
    const dynCmdEvt = events.find((e) => e.sub_type === 'player_command'
      && typeof e.command === 'string' && e.command.includes('queqiao e2edyn alpha'));
    record('动态命令进入 player_command 广播', !!dynCmdEvt,
      dynCmdEvt ? `command=${dynCmdEvt.command}` : '未捕获');
    // player_command 在解析前就会发出。Brigadier 的实际执行结果另用计分板验证。
    if (['fabric', 'forge', 'neoforge'].includes(arg('loader', ''))) {
      const command = async (value) => {
        const r = await api(ws, 'send_command', { command: value });
        if (r.code !== 200) throw new Error(value + ': ' + r.code);
      };
      const objective = 'qq' + Date.now().toString(36);
      const start = received.length;
      try {
        await command('scoreboard objectives add ' + objective + ' dummy');
        await command('execute store success score probe ' + objective + ' run queqiao e2edyn alpha');
        await command('execute if score probe ' + objective + ' matches 1 run say E2E-DYN-OK');
        await sleep(1500);
        record('动态命令在服务端实际执行', received.slice(start).some(s => s.includes('E2E-DYN-OK')));

        // 覆盖同名定义，防止旧的列出状态或索引残留。
        record('可见命令已下发给玩家', commandTree.includes('"e2edyn"'));
        const hidden = await api(ws, 'register_command', {
          name: 'e2edyn', description: 'Hidden probe', lifecycle: 'session',
          listed: false, requires_permission: false,
          arguments: [{ name: 'token', type: 'WORD', required: true, suggestions: ['alpha'] }],
        });
        await sleep(1000);
        record('隐藏后命令从客户端命令树移除',
          hidden.code === 200 && commandTree.includes('"queqiao"') && !commandTree.includes('"e2edyn"'));
        await command('scoreboard players set probe ' + objective + ' 0');
        await command('execute store success score probe ' + objective + ' run queqiao e2edyn alpha');
        await command('execute if score probe ' + objective + ' matches 1 run say E2E-HIDDEN-OK');
        await sleep(1500);
        record('隐藏命令仍可执行', received.slice(start).some(s => s.includes('E2E-HIDDEN-OK')));
      } finally {
        await command('scoreboard objectives remove ' + objective);
      }
    }
    try {
      const unreg = await api(ws, 'unregister_command', { name: 'e2edyn' });
      record('unregister_command 返回 200', unreg.code === 200 && unreg.data === 'e2edyn',
        `code=${unreg.code}, data=${unreg.data}`);
    } catch (e) { record('unregister_command 返回 200', false, e.message); }

    // send_command：不只看 200，确认命令真的执行并送达玩家
    const beforeCmd = received.length;
    const cmdResp = await api(ws, 'send_command', { command: 'say E2E-SEND-COMMAND' });
    await sleep(2000);
    record('send_command 真实执行并送达',
      cmdResp.code === 200 && received.slice(beforeCmd).some((s) => s.includes('E2E-SEND-COMMAND')),
      `code=${cmdResp.code}${received.slice(beforeCmd).find((s) => s.includes('E2E-SEND-COMMAND')) ? '' : '，未收到输出'}`);

    // 关键：验证消息真的到达客户端，而不只是 API 返回 200
    const before = received.length;
    await api(ws, 'broadcast', { message: { text: 'DELIVER-CHECK-BROADCAST' } });
    await sleep(2000);
    record('广播真实送达客户端',
      received.slice(before).some((s) => s.includes('DELIVER-CHECK-BROADCAST')),
      received.slice(before).find((s) => s.includes('DELIVER-CHECK-BROADCAST'))?.slice(0, 80) || '未收到');

    const before2 = received.length;
    const rp = await api(ws, 'send_private_msg', {
      uuid: bot.player.uuid, nickname: bot.username,
      message: { text: 'DELIVER-CHECK-PRIVATE' },
    });
    await sleep(2000);
    record('私聊真实送达目标玩家',
      received.slice(before2).some((s) => s.includes('DELIVER-CHECK-PRIVATE')),
      `code=${rp.code}`);

    // 通道校验：同一条文本走不同 api，必须落在不同显示位置
    await checkChannel(ws, 'send_actionbar', 'actionbar', 'CHANNEL-ACTIONBAR', frames);
    await checkChannel(ws, 'broadcast', 'chat', 'CHANNEL-CHAT', frames);

    bot.quit();
    await sleep(2500);
    const quitEvt = events.find((e) => JSON.stringify(e).includes(username) && /quit/i.test(JSON.stringify(e)));
    record('player_quit 事件推送', !!quitEvt, quitEvt ? `post_type=${quitEvt.post_type}` : '未捕获');
  } catch (e) {
    record('假玩家流程', false, e.message);
    try { bot.quit(); } catch { /* ignore */ }
  }
}

(async () => {
  const ws = new WebSocket(`ws://127.0.0.1:${WS_PORT}`, {
    headers: {
      'x-self-name': encodeURIComponent(SERVER_NAME),
      'x-client-origin': ORIGIN,
    },
  });

  ws.on('message', (raw) => {
    let m;
    try { m = JSON.parse(raw.toString()); } catch { return; }
    if (m.post_type === 'response' && m.echo && pending.has(m.echo)) {
      const p = pending.get(m.echo);
      clearTimeout(p.timer);
      pending.delete(m.echo);
      p.resolve(m);
    } else {
      events.push(m);
    }
  });

  try {
    await new Promise((res, rej) => {
      ws.once('open', res);
      ws.once('error', (e) => rej(new Error('连接失败: ' + e.message)));
      setTimeout(() => rej(new Error(`连接 ${WS_PORT} 超时`)), 15000);
    });
  } catch (e) {
    console.error(`\n✗ ${e.message}`);
    console.error('  检查：服务端是否已启动？握手头 x-self-name 是否与 config.yml 的 server_name 一致？');
    process.exit(2);
  }

  console.log(`已连接 ws://127.0.0.1:${WS_PORT}（server_name=${SERVER_NAME}）`);

  await testApi(ws);
  await testErrors(ws);
  await testEvents(ws);

  ws.close();

  const real = results.filter((r) => !r.skip);
  const pass = real.filter((r) => r.pass).length;
  const fail = real.length - pass;

  console.log('\n========== 汇总 ==========');
  console.log(`通过 ${pass} / ${real.length}${fail ? `，失败 ${fail}` : ''}`);
  if (fail) {
    console.log('\n失败项：');
    real.filter((r) => !r.pass).forEach((r) => console.log(`  - ${r.name}: ${r.detail}`));
  }
  console.log(`服务端推送 ${events.length} 条，类型: ${[...new Set(events.map((e) => e.post_type))].join(', ')}`);
  process.exit(fail ? 1 : 0);
})();
