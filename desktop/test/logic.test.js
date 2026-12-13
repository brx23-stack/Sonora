const test = require('node:test');
const assert = require('node:assert');
const L = require('../renderer/logic');

const song = (path, title, extra = {}) => ({ path, title, artist: 'Art', album: 'Alb', track: 0, disc: 0, duration: 100, ...extra });

test('albums are in track order', () => {
  const groups = L.groupSongs([song('/m/a.mp3', 'A', { track: 2 }), song('/m/b.mp3', 'B', { track: 1 })], 'album');
  assert.deepStrictEqual(groups[0].ids, ['/m/b.mp3', '/m/a.mp3']);
});

test('windows paths group by folder', () => {
  const [g] = L.groupSongs([song('C:\\Music\\Rock\\a.mp3', 'A')], 'folder');
  assert.strictEqual(g.name, 'Rock');
});

test('lrc parsing', () => {
  assert.deepStrictEqual(L.parseLrc('[00:01.50][01:00]hi'), [{ time: 1.5, text: 'hi' }, { time: 60, text: 'hi' }]);
});

test('backup restores onto different paths', () => {
  const data = L.emptyData();
  data.favourites = ['/old/a.mp3'];
  data.playCounts = { '/old/a.mp3': 4 };
  data.playlists = [{ name: 'P', songs: ['/old/a.mp3'], added: { '/old/a.mp3': 5 }, sort: 'NAME', created: 1 }];
  const backup = JSON.parse(JSON.stringify(L.makeBackup(data, [song('/old/a.mp3', 'A')])));
  const target = L.emptyData();
  const result = L.restoreBackup(target, [song('D:\\x\\a.mp3', 'A')], backup);
  assert.deepStrictEqual(result, { playlists: 1, favourites: 1, missing: 0 });
  assert.deepStrictEqual(target.playlists[0].songs, ['D:\\x\\a.mp3']);
  assert.strictEqual(target.playlists[0].added['D:\\x\\a.mp3'], 5);
  assert.strictEqual(target.playCounts['D:\\x\\a.mp3'], 4);
});

test('other files are rejected', () => {
  assert.throws(() => L.restoreBackup(L.emptyData(), [], { app: 'other' }));
});

test('replaygain only turns down', () => {
  assert.strictEqual(L.replayVolume(3), 1);
  assert.ok(Math.abs(L.replayVolume(-6.0206) - 0.5) < 0.001);
});
