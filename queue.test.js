import test from 'node:test';
import assert from 'node:assert/strict';
import { parseVideoId, newState, addSong, moveSong, removeSong, advance, MAX_WAITING } from './queue.js';

const ID = 'dQw4w9WgXcQ';
const add = (s, name, title, owner = name) => addSong(s, { videoId: ID, title, name, owner });
const titles = (s) => s.queue.map((x) => x.title);

test('reads the video ID from every YouTube link style', () => {
  for (const link of [
    `https://www.youtube.com/watch?v=${ID}`,
    `https://m.youtube.com/watch?list=abc&v=${ID}&t=10s`,
    `https://music.youtube.com/watch?v=${ID}`,
    `https://youtu.be/${ID}?si=xyz`,
    `youtu.be/${ID}`,
    `https://youtube.com/shorts/${ID}`,
    `https://www.youtube.com/live/${ID}?feature=share`,
    `https://www.youtube.com/embed/${ID}`,
    `Sing this! https://youtu.be/${ID}`,
  ]) assert.equal(parseVideoId(link), ID, link);
});

test('rejects anything that is not a YouTube video link', () => {
  for (const link of [
    '', null, 42, 'hello', `https://evil.com/watch?v=${ID}`, `https://youtube.com.evil.com/watch?v=${ID}`,
    'https://www.youtube.com/watch?v=short', 'https://www.youtube.com/@channel', 'https://youtu.be/',
    `javascript:alert("${ID}")`,
  ]) assert.equal(parseVideoId(link), null, String(link));
});

test('first song starts at once, the rest wait', () => {
  const s = newState();
  add(s, 'Ana', 'a1');
  add(s, 'Ana', 'a2');
  assert.equal(s.current.title, 'a1');
  assert.deepEqual(titles(s), ['a2']);
});

test('songs are numbered in the order they were reserved, and keep their number', () => {
  const s = newState();
  for (const t of ['a1', 'a2']) add(s, 'Ana', t);
  add(s, 'Ben', 'b1');
  assert.equal(s.current.no, 1);
  assert.deepEqual(s.queue.map((x) => [x.title, x.no]), [['a2', 2], ['b1', 3]]);
});

test('first come, first served, whoever reserved', () => {
  const s = newState();
  for (const t of ['a1', 'a2', 'a3']) add(s, 'Ana', t);
  add(s, 'Ben', 'b1');
  add(s, 'Ana', 'x1', 'phone2');
  assert.deepEqual(titles(s), ['a2', 'a3', 'b1', 'x1']);
});

test('the shown order is the order that plays', () => {
  const s = newState();
  for (const t of ['a1', 'a2', 'a3']) add(s, 'Ana', t);
  for (const t of ['b1', 'b2']) add(s, 'Ben', t);
  add(s, 'Cy', 'c1');
  const shown = titles(s);
  const played = [];
  while (advance(s, s.current.id) && s.current) played.push(s.current.title);
  assert.deepEqual(played, shown);
});

test('only the owner can remove a waiting song', () => {
  const s = newState();
  add(s, 'Ana', 'a1');
  const song = add(s, 'Ben', 'b1');
  assert.equal(removeSong(s, song.id, 'Ana'), false);
  assert.equal(removeSong(s, song.id, undefined), false);
  assert.equal(removeSong(s, song.id, 'Ben'), true);
  assert.deepEqual(titles(s), []);
});

test('the host can rearrange the queue, and it plays in the order shown', () => {
  const s = newState();
  for (const t of ['a1', 'a2', 'a3']) add(s, 'Ana', t);
  for (const t of ['b1', 'b2']) add(s, 'Ben', t);
  const move = (title, by) => moveSong(s, s.queue.find((x) => x.title === title).id, by);
  assert.deepEqual(titles(s), ['a2', 'a3', 'b1', 'b2']);
  assert.equal(move('b2', -100), true); // straight to the top
  assert.deepEqual(titles(s), ['b2', 'a2', 'a3', 'b1']);
  move('b2', 1);
  assert.deepEqual(titles(s), ['a2', 'b2', 'a3', 'b1']);
  move('a2', -1); // already first
  assert.deepEqual(titles(s), ['a2', 'b2', 'a3', 'b1']);
  assert.equal(moveSong(s, 'gone', -1), false);

  const shown = titles(s);
  const played = [];
  while (advance(s, s.current.id) && s.current) played.push(s.current.title);
  assert.deepEqual(played, shown);
});

test('a new song goes to the end, also after the host moved one', () => {
  const s = newState();
  for (const t of ['a1', 'a2', 'a3']) add(s, 'Ana', t);
  moveSong(s, s.queue[1].id, -1);
  add(s, 'Ben', 'b1');
  assert.deepEqual(titles(s), ['a3', 'a2', 'b1']);
});

test('a repeated "ended" report does not skip a second song', () => {
  const s = newState();
  for (const t of ['a1', 'a2', 'a3']) add(s, 'Ana', t);
  const first = s.current.id;
  assert.equal(advance(s, first), true);
  assert.equal(advance(s, first), false);
  assert.equal(s.current.title, 'a2');
});

test('one phone cannot fill the queue', () => {
  const s = newState();
  for (let i = 0; i <= MAX_WAITING; i++) assert.ok(add(s, 'Ana', `a${i}`));
  assert.equal(add(s, 'Ana', 'too many'), null);
  assert.ok(add(s, 'Ben', 'b1'));
});
