'use strict';
// Проверка без ключа и интернета: node test.js. Вместо Gemini отвечает поддельный сервер.
const assert = require('assert');
const fs = require('fs');
const http = require('http');
const { spawn } = require('child_process');

const html = fs.readFileSync(__dirname + '/public/index.html', 'utf8');
const src = html.slice(html.indexOf('function sentencesOf('), html.indexOf('function fetchSpeech('));
const chunksOf = new Function(src + 'return chunksOf;')();
assert.deepStrictEqual(chunksOf('Молоко 1.5 литра. Цена 450 тенге.'), ['Молоко 1.5 литра.', 'Цена 450 тенге.']);
const long = 'слово '.repeat(300).trim();
assert(chunksOf(long).every((c) => c.length <= 600));
assert.strictEqual(chunksOf(long).join(' '), long);
assert.strictEqual(chunksOf('я'.repeat(1000)).join('').length, 1000);

// Звонки: кого найдёт «позвони …»
const norm = html.match(/function norm\(s\)\{.*\}/)[0];
const callSrc = html.slice(html.indexOf('var CALL_WORDS='), html.indexOf('function tell('));
const { callTarget, findContact } = new Function(norm + callSrc + 'return {callTarget, findContact};')();
assert.strictEqual(callTarget('позвони маме'), 'маме');
assert.strictEqual(callTarget('анама қоңырау шал'), 'анама');
assert.strictEqual(callTarget('call mom'), 'mom');
assert.strictEqual(callTarget('кто мне звонил'), null);
const book = [['Мама', '1000001'], ['Мама Асхата', '1000002'], ['Асхат Петров', '1000003'], ['Асхат Ким', '1000004'], ['Марат', '1000005'],
  ['Марина', '1000006'], ['Мария', '1000007'], ['Әкешім ❤️', '1000008'], ['Aigul', '1000009'], ['Асқар', '1000010'], ['Мамед', '1000011']];
const who = (s) => { const r = findContact(s, book); return (r.sure ? '' : '?') + r.hits.map((c) => c[0]).join('|'); };
assert.strictEqual(who('маме'), 'Мама');
assert.strictEqual(who('марине'), 'Марина');
assert.strictEqual(who('марату'), 'Марат');
assert.strictEqual(who('марии'), 'Мария');
assert.strictEqual(who('мамеду'), 'Мамед');
assert.strictEqual(who('папе'), 'Әкешім ❤️');
assert.strictEqual(who('анама'), 'Мама');
assert.strictEqual(who('айгүлге'), 'Aigul');
assert.strictEqual(who('асқарға'), 'Асқар');
assert.strictEqual(who('асхату'), '?Мама Асхата|Асхат Петров|Асхат Ким');
assert.strictEqual(who('асхату петрову'), 'Асхат Петров');
assert.strictEqual(who('асхату иванову'), '?Мама Асхата|Асхат Петров|Асхат Ким');
assert.strictEqual(who('начальнику'), '?');

let seen = 0; // сколько картинок дошло до ИИ в последнем запросе
const fake = http.createServer(async (req, res) => {
  let sent = '';
  for await (const d of req) sent += d;
  if (!/tts/.test(req.url)) seen = sent.split('inline_data').length - 1;
  const parts = /tts/.test(req.url)
    ? [{ inlineData: { mimeType: 'audio/L16;rate=24000', data: Buffer.alloc(4800).toString('base64') } }]
    : [{ text: 'Впереди дверь.' }];
  res.end(JSON.stringify({ candidates: [{ content: { parts } }] }));
});
fake.listen(0, async () => {
  const port = 3999, base = 'http://localhost:' + port;
  const app = spawn(process.execPath, ['server.js'], { cwd: __dirname, stdio: ['ignore', 'pipe', 'inherit'], env: { ...process.env,
    PORT: port, PROVIDER: 'gemini', GEMINI_API_KEY: 'test', MODEL: '', GEMINI_BASE_URL: 'http://localhost:' + fake.address().port, RATE_LIMIT_PER_MIN: '5' } });
  const post = (p, body) => fetch(base + p, { method: 'POST', body: JSON.stringify(body) });
  try {
    await new Promise((ok, no) => { app.stdout.once('data', ok); app.once('exit', () => no(new Error('сервер не запустился'))); });
    const look = { image: 'A'.repeat(200), mode: 'around', lang: 'ru' };
    assert.strictEqual((await (await post('/api/look', look)).json()).text, 'Впереди дверь.');
    assert.strictEqual((await post('/api/look', { image: 'x' })).status, 400);
    assert.strictEqual((await post('/api/look', look)).status, 200);
    assert.strictEqual((await post('/api/look', { images: Array(8).fill(look.image), mode: 'room', lang: 'ru' })).status, 200);
    assert.strictEqual(seen, 8);
    assert.strictEqual((await post('/api/look', { images: Array(9).fill(look.image), mode: 'room' })).status, 400);
    assert.strictEqual((await post('/api/look', look)).status, 429);
    const wav = Buffer.from(await (await post('/api/speak', { text: 'Привет', lang: 'ru' })).arrayBuffer());
    assert.strictEqual(wav.toString('latin1', 0, 4), 'RIFF');
    console.log('Все проверки прошли');
  } catch (e) { console.error(e); process.exitCode = 1; } finally { app.kill(); fake.close(); }
});
