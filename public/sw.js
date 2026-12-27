/* Raiko-Your Eye: служебный файл, чтобы приложение ставилось на главный экран
   и открывалось даже при слабой связи. Запросы к ИИ (/api/...) не кешируются. */
const CACHE = 'raiko-shell-v6';
const SHELL = ['/', '/index.html', '/manifest.webmanifest', '/icon-192.png', '/icon-512.png'];

self.addEventListener('install', (event) => {
  event.waitUntil(caches.open(CACHE).then((c) => c.addAll(SHELL)).then(() => self.skipWaiting()));
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches.keys()
      .then((keys) => Promise.all(keys.filter((k) => k !== CACHE).map((k) => caches.delete(k))))
      .then(() => self.clients.claim())
  );
});

self.addEventListener('fetch', (event) => {
  const req = event.request;
  const url = new URL(req.url);
  if (req.method !== 'GET' || url.origin !== self.location.origin || url.pathname.startsWith('/api/')) return;
  // Сначала сеть, чтобы всегда была свежая версия; кеш только когда сети нет
  const net = fetch(req).then((res) => {
    if (res.ok) { const copy = res.clone(); caches.open(CACHE).then((c) => c.put(req, copy)); }
    return res;
  });
  const answer = net.catch(() => caches.match(req).then((hit) => hit || caches.match('/index.html')));
  if (req.mode !== 'navigate') { event.respondWith(answer); return; }
  // Сервер на Render просыпается до минуты: через 4 секунды открываем страницу из кеша, она сама скажет «Подключаюсь»
  const cached = new Promise((r) => setTimeout(r, 4000)).then(() => caches.match(req)).then((hit) => hit || answer);
  event.respondWith(Promise.race([answer, cached]));
});
