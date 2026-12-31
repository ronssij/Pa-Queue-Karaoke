import test from 'node:test';
import assert from 'node:assert/strict';
import { songLines } from './songs.js';

const song = (no, name = `Singer ${no}`, title = `Song ${no}`) => ({ no, name, title });

test('the icon menu lists the current song and the next 10', () => {
  const queue = Array.from({ length: 13 }, (_, i) => song(i + 2));
  const lines = songLines({ current: song(1), queue });
  assert.equal(lines.now, 'Now singing: Singer 1, Song 1');
  assert.equal(lines.next.length, 11);
  assert.equal(lines.next[0], '02  Singer 2, Song 2');
  assert.equal(lines.next[9], '11  Singer 11, Song 11');
  assert.equal(lines.next[10], 'and 3 more');
});

test('the icon menu says so when nothing is playing or reserved', () => {
  assert.deepEqual(songLines({ current: null, queue: [] }), { now: 'The mic is free', next: ['No songs reserved'] });
});

test('long titles are cut, and & is shown as typed', () => {
  assert.equal(songLines({ current: song(1, 'Ana', 'Me & You'), queue: [] }).now, 'Now singing: Ana, Me && You');
  const [line] = songLines({ current: null, queue: [song(2, 'Ben', 'x'.repeat(200))] }).next;
  assert.ok(line.length <= 60 && line.endsWith('…'), line);
});
