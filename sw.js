const CACHE_VERSION = 'munajaat-maqbool-v60';
const PRECACHE = [
  './',
  'index.html',
  'privacy.html',
  'support.html',
  'styles.css',
  'app.js',
  'manifest.webmanifest',
  'assets/munajaat.json',
  'assets/bg_pattern.png',
  'assets/icon-192.png',
  'assets/icon-512.png',
  'assets/icon-maskable-192.png',
  'assets/icon-maskable-512.png',
  'assets/justquran-icon.png',
  'assets/mantlelibrary-icon.png',
  'assets/books/book-odes.jpg',
  'assets/books/book-garden-vol1.jpg',
  'assets/books/book-garden-vol2.jpg',
  'assets/books/book-garden-vol3.jpg',
  'assets/books/book-garden-vol4.jpg',
  'assets/books/book-signs-of-the-hour.jpg',
  'assets/books/book-noble-prophet.jpg',
  'assets/books/book-noble-companions.jpg',
  'assets/books/book-manners.jpg',
  'assets/books/book-softening-of-hearts.jpg',
  'assets/books/book-shield-vol1.jpg',
  'assets/books/book-seerah-colouring.jpg',
  'assets/books/book-prophets-colouring.jpg',
  'assets/books/book-sahabah-colouring.jpg',
  'assets/books/rf-5-star-seal.png',
  'fonts/DigitalKhattIndoPak.woff2',
  'fonts/Amiri-Regular.ttf',
  'fonts/NotoNastaliqUrdu-Regular.ttf'
];

self.addEventListener('install', (event) => {
  event.waitUntil(
    caches.open(CACHE_VERSION)
      .then((cache) => cache.addAll(PRECACHE))
      .then(() => self.skipWaiting())
  );
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches.keys()
      .then((keys) => Promise.all(
        keys.filter((k) => k !== CACHE_VERSION).map((k) => caches.delete(k))
      ))
      .then(() => self.clients.claim())
  );
});

self.addEventListener('fetch', (event) => {
  if (event.request.method !== 'GET') return;
  event.respondWith(
    caches.match(event.request, { ignoreSearch: true }).then((cached) => {
      if (cached) return cached;
      return fetch(event.request).then((response) => {
        if (response && response.ok && new URL(event.request.url).origin === self.location.origin) {
          const clone = response.clone();
          caches.open(CACHE_VERSION).then((cache) => cache.put(event.request, clone));
        }
        return response;
      }).catch(() => {
        if (event.request.mode === 'navigate') return caches.match('index.html');
        return Response.error();
      });
    })
  );
});
