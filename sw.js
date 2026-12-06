/* Offline režim sandboxu Meridian (jen složka meridian/). Stránka se bere ze sítě, bez sítě z paměti. */
const CACHE = 'meridian-4.3.5-b1';
const FILES = ['./', 'index.html', 'dtc-cs.js', 'manifest.webmanifest', 'assets/wallpaper.jpg', 'assets/lion.png', 'assets/peugeot.png', 'assets/meridian.png', 'icons/icon-180.png', 'icons/icon-192.png', 'icons/icon-512.png', 'assets/car_407sw_top.png', 'assets/car_407sw_vert.png', 'assets/lion_a.png', 'assets/peugeot_a.png', 'fonts/fonts.css', 'fonts/inter-latin-300-normal.woff2', 'fonts/inter-latin-400-normal.woff2', 'fonts/inter-latin-500-normal.woff2', 'fonts/inter-latin-600-normal.woff2', 'fonts/inter-latin-ext-300-normal.woff2', 'fonts/inter-latin-ext-400-normal.woff2', 'fonts/inter-latin-ext-500-normal.woff2', 'fonts/inter-latin-ext-600-normal.woff2'];
self.addEventListener('install', e => { e.waitUntil(caches.open(CACHE).then(c => c.addAll(FILES)).then(() => self.skipWaiting())); });
self.addEventListener('activate', e => { e.waitUntil(caches.keys().then(ks => Promise.all(ks.filter(k => k !== CACHE && k.startsWith('meridian-')).map(k => caches.delete(k)))).then(() => self.clients.claim())); });
self.addEventListener('fetch', e => {
  const u = new URL(e.request.url);
  if (e.request.method !== 'GET' || u.origin !== location.origin) return;
  e.respondWith(fetch(e.request, { cache: 'no-cache' }).then(r => { if (r.ok) { const cp = r.clone(); caches.open(CACHE).then(c => c.put(e.request, cp)); } return r; })
    .catch(() => caches.match(e.request, { ignoreSearch: true })));
});
