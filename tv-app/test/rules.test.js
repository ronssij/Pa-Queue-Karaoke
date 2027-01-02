// The queue rules exist twice: queue.js for the laptop and Queue.java for the TV. This gives both the
// same random evenings and links, and expects the same answers. Run with tv-app/test.sh.
import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { addSong, advance, moveSong, newState, parseVideoId, removeSong, upcoming } from '../../queue.js';

const JAVA = process.env.KARAOKE_JAVA;
const skip = !JAVA && 'run tv-app/test.sh';

function askJava(lines) {
  const { stdout, stderr, status } = spawnSync('java', ['-cp', JAVA, 'local.karaoke.tv.RulesOnMac'], {
    input: lines.map((line) => JSON.stringify(line)).join('\n'), encoding: 'utf8', maxBuffer: 1e9,
  });
  assert.equal(status, 0, stderr);
  const answers = stdout.trimEnd().split('\n').map((line) => JSON.parse(line));
  assert.equal(answers.length, lines.length);
  return answers;
}

// Repeatable random numbers, so a failure can be run again.
function dice(seed) {
  return (n) => { seed = (Math.imul(seed, 1103515245) + 12345) >>> 0; return (seed >>> 8) % n; };
}

test('both servers put the same evening in the same order', { skip }, () => {
  const steps = [];
  for (let evening = 1; evening <= 200; evening++) {
    const roll = dice(evening);
    steps.push({ op: 'new' });
    for (let i = 0; i < 60; i++) {
      const at = roll(12);
      const owner = `phone${roll(4)}`;
      steps.push([
        { op: 'add', owner, name: ['Ana', 'ana', 'Ben', 'Ñora'][roll(4)] },
        { op: 'add', owner, name: 'Cy' },
        { op: 'add', owner, name: 'Di' },
        { op: 'move', at, by: roll(25) - 12 },
        { op: 'remove', at, owner },
        { op: 'next', right: roll(4) > 0 },
        { op: 'reload' },
      ][roll(7)]);
    }
  }
  // One phone filling the queue, and a lone song moved nowhere.
  steps.push({ op: 'new' }, ...Array.from({ length: 23 }, () => ({ op: 'add', owner: 'x', name: 'X' })));

  let state;
  const expected = steps.map((step) => {
    let result = null;
    if (step.op === 'new') state = newState();
    if (step.op === 'add') result = addSong(state, { videoId: 'v', title: 't', name: step.name, owner: step.owner })?.no ?? null;
    if (step.op === 'move') result = moveSong(state, upcoming(state)[step.at]?.id, step.by);
    if (step.op === 'remove') result = removeSong(state, upcoming(state)[step.at]?.id, step.owner);
    if (step.op === 'next') result = advance(state, step.right ? state.current?.id : 'other');
    if (step.op === 'reload') state = JSON.parse(JSON.stringify(state));
    return { result, current: state.current?.no ?? null, queue: upcoming(state).map((song) => song.no), turn: state.turn };
  });
  askJava(steps).forEach((answer, i) => assert.deepEqual(answer, expected[i], `step ${i}: ${JSON.stringify(steps[i])}`));
});

test('both servers read the same links', { skip }, () => {
  const ID = 'dQw4w9WgXcQ';
  const links = [
    `https://www.youtube.com/watch?v=${ID}`, `https://m.youtube.com/watch?list=abc&v=${ID}&t=10s`, `https://music.youtube.com/watch?v=${ID}`,
    `https://youtu.be/${ID}?si=xyz`, `youtu.be/${ID}`, `  youtu.be/${ID}  `, `https://youtube.com/shorts/${ID}`, `https://www.youtube.com/live/${ID}?feature=share`,
    `https://www.youtube.com/embed/${ID}#x`, `Sing this! https://youtu.be/${ID}`, `Kantahin mo 🎤 https://youtu.be/${ID}\nsalamat`,
    `HTTPS://YOUTU.BE/${ID}`, `http://youtube.com/watch?v=${ID}`, `https://youtube.com:443/watch?v=${ID}`, `https://youtu.be/${ID}/`,
    `https://youtube.com/watch?v=${ID}&v=short`, `https://youtube.com/watch?v=short&v=${ID}`, `https://youtube.com/watch?v=dQw4w9WgXc%51`,
    `https://youtube.com/watch?V=${ID}`, `https://youtube.com/watch#?v=${ID}`, `https://youtube.com@evil.com/watch?v=${ID}`, `https://evil.com@youtube.com/watch?v=${ID}`,
    `https://youtube.com.evil.com/watch?v=${ID}`, `https://evil.com/watch?v=${ID}`, `https://evil.com/?u=https://youtu.be/${ID}`, `ftp://youtu.be/${ID}`,
    `https://youtu.be/${ID}x`, 'https://youtu.be/', 'https://youtu.be', 'https://', 'http://?v=', 'https://www.youtube.com/@channel', `javascript:alert("${ID}")`,
    `https://youtube.com/watch?v=${ID}%0A`, `https://youtube.com/watch?v=%`, '', ' ', 'hello', null, 42, true, [`https://youtu.be/${ID}`], { a: 1 },
  ];
  askJava(links.map((link) => ({ op: 'link', link })))
    .forEach((answer, i) => assert.equal(answer.result, parseVideoId(links[i]), JSON.stringify(links[i])));
});

test('the TV reads and writes JSON like a browser', { skip }, () => {
  const good = ['{}', ' { "a" : [ 1 , -2.5e3, 0, true, false, null ] } ', '{"a":"\\u00d1\\n\\"\\\\\\/\\t🎤\\ud83c\\udfa4"}', '{"a":1,"a":2}', '[]', '"x"', '12345678901'];
  const bad = ['', '{', '{"a"}', '{"a":}', '{a:1}', "{'a':1}", '[1,]', '{"a":1,}', '01', '+1', '1.', '.5', 'NaN', 'nul', '"\n"', '"\\x"', '"\\u12"', '{} x', '[', '"', '['.repeat(2000)];
  const answers = askJava([...good, ...bad].map((text) => ({ op: 'json', text })));
  good.forEach((text, i) => assert.deepEqual(answers[i].result, JSON.parse(text), text));
  bad.forEach((text, i) => assert.equal(answers[good.length + i].result, 'refused', text.slice(0, 20)));
});
