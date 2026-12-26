import { createRequire } from 'node:module';
import test from 'node:test';
import assert from 'node:assert/strict';

const join = createRequire(import.meta.url)('../../main/resources/web/join.js');

test('the intent opens the app package and falls back to the install page with the invite kept', () => {
  const url = join.buildIntentUrl('v=1&k=ABC&n=Keres%27s%20laptop', 'http://192.168.1.20:4345');
  assert.ok(url.startsWith('intent://pair?v=1&k=ABC&n=Keres%27s%20laptop#Intent;scheme=qlipbod;package=dev.qlipbod.app.android;'));
  const fallback = decodeURIComponent(url.split('S.browser_fallback_url=')[1].split(';end')[0]);
  assert.equal(fallback, 'http://192.168.1.20:4345/join?install=1#v=1&k=ABC&n=Keres%27s%20laptop');
});

test('the direct app link carries the same query', () => {
  assert.equal(join.buildAppLink('v=1&k=ABC'), 'qlipbod://pair?v=1&k=ABC');
});

test('query parsing decodes values and ignores malformed ones', () => {
  const q = join.parseQuery('n=Keres%27s%20laptop&bad=%E0%A4%A&k=ABC&novalue');
  assert.equal(q.n, "Keres's laptop");
  assert.equal(q.k, 'ABC');
  assert.equal(q.bad, undefined);
});

test('the platform is told apart from the user agent', () => {
  assert.equal(join.platform('Mozilla/5.0 (Linux; Android 13; Pixel 7) Chrome/120'), 'android');
  assert.equal(join.platform('Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X)'), 'ios');
  assert.equal(join.platform('Mozilla/5.0 (X11; Linux x86_64) Firefox/120'), 'other');
});
