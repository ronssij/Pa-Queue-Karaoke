import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createContext, runInContext } from 'node:vm';

const answer = '{"videoDetails":{"videoId":"abc"},"adPlacements":[1],"adSlots":[2],"playerAds":[3]}';

test('the experimental ad blocker drops only the ads', async () => {
  const page = createContext({ Response: class { json() { return Promise.resolve(JSON.parse(answer)); } } });
  runInContext(readFileSync(new URL('../experimental/adblock.js', import.meta.url), 'utf8'), page);
  const wanted = { videoDetails: { videoId: 'abc' } };
  const copy = (value) => JSON.parse(JSON.stringify(value));
  assert.deepEqual(copy(runInContext(`JSON.parse('${answer}')`, page)), wanted);
  assert.deepEqual(copy(await runInContext('new Response().json()', page)), wanted);
  assert.deepEqual(copy(runInContext(`[JSON.parse('null'), JSON.parse('1'), JSON.parse('[1,{"a":2}]', (k, v) => v === 2 ? 3 : v)]`, page)), [null, 1, [1, { a: 3 }]]);
});

test('a normal build leaves the ad blocker out', () => {
  const build = readFileSync(new URL('../build.sh', import.meta.url), 'utf8');
  assert.match(build, /\$\{ADBLOCK:\+-A experimental\}/);
  assert.equal(build.match(/-A experimental/g).length, 1);
});
