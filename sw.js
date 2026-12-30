/* ============================================================
 * sw.js — SHEEPGEAR 离线缓存（offline-cache，PWA）
 * 策略：
 *   - 页面导航 / HTML：网络优先，3 s 超时回退缓存（超时后网络结果仍在后台写回缓存）；
 *     缓存键规范化：去掉 ?query（扫码 ?seed= 也能离线打开），目录 '/' 与 '/index.html' 同一键。
 *   - 同源带 ?v= 的版本化静态资源：缓存优先（精确 URL）；离线且无精确命中时回退同路径旧版本（ignoreSearch）。
 *   - 同源无版本号静态资源：stale-while-revalidate。
 *   - 第三方库/字体（three 镜像、Google Fonts、Fontshare）：缓存优先，接受 opaque 响应（no-cors 字体 CSS）。
 *   - 天气/地理/瓦片 API 等其余请求不拦截（IndexedDB 已承载天气数据）。
 *   - respondWith 永不返回 undefined：兜底 504/503 Response。
 * 绝不缓存任何 key/私钥 URL（只处理静态资源与白名单库主机）。
 * CACHE_NAME / PRECACHE_MULTI 由 bundle-单文件.js 按构建内容哈希自动改写（多文件开发时用默认值）。
 * ============================================================ */
'use strict'

var CACHE_NAME = 'sheepgear-37b643953da7' // @build-cache-name（bundle 自动改写，勿手改格式）
var TILE_CACHE = 'sheepgear-tiles-v1'     // 用户手动打包的离线地形/DEM 瓦片库（跨版本保留，不被更新清空）
var CACHE_PREFIX = 'sheepgear-'
var NAV_TIMEOUT = 3000

/* 部署（单文件 index.html）与多文件版共用的核心资源 */
var PRECACHE_CORE = [
  './index.html',
  './manifest.webmanifest',
  './icons/icon-180.png',
  './icons/icon-192.png',
  './icons/icon-512.png',
  './js/html2canvas.min.js'
]
/* 多文件版（SHEEPGEAR.html 实际引用的 URL，含 ?v=）；仅当 ./SHEEPGEAR.html 存在时预缓存 */
/* @precache-multi-start */
var PRECACHE_MULTI = [
  './SHEEPGEAR.html',
  './js/vendor/leaflet.css?v=1.9.4',
  './css/app.css?v=10',
  './js/vendor/leaflet.js?v=1.9.4',
  './js/vendor/jszip.min.js?v=3.10.1',
  './js/vendor/qrcode.min.js?v=1.4.4',
  './js/libload.js?v=1',
  './js/store.js?v=1',
  './js/geo.js?v=2',
  './js/gpx.js?v=2',
  './js/geocode.js?v=4',
  './js/mapshot.js?v=2',
  './js/weather.js?v=4',
  './js/gear.js?v=2',
  './js/card.js?v=2',
  './js/sand-src.js?v=2',
  './js/sandwave.js?v=2',
  './js/decision.js?v=2',
  './js/qr.js?v=2',
  './js/terrain3d.js?v=2',
  './js/corridor.js?v=1',
  './js/mapforecast.js?v=1',
  './js/catalog.js?v=1',
  './js/weightsys.js?v=1',
  './js/app.js?v=5',
  './js/tripHub.js?v=1',
  './js/county-cn.js?v=1',
  './js/geoid-cn.js?v=1',
  './js/geoid.js?v=1',
  './js/altimeter.js?v=3'
]
/* @precache-multi-end */

/* 第三方白名单主机：缓存优先（含 opaque） */
var LIB_HOSTS = ['cdn.jsdelivr.net', 'registry.npmmirror.com', 'unpkg.com', 'fonts.googleapis.com', 'fonts.gstatic.com', 'api.fontshare.com', 'cdn.fontshare.com']
var TILE_HOSTS = ['server.arcgisonline.com', 'tile.opentopomap.org', 's3.amazonaws.com']
var STATIC_RE = /\.(html?|css|js|mjs|json|webmanifest|png|jpe?g|svg|gif|ico|webp|woff2?)$/i

function abs(u) { return new URL(u, self.location.href).href }

/* 导航/HTML 缓存键：去 query/hash，目录补 index.html */
function pageKey(url) {
  var u = new URL(url)
  var p = u.pathname
  if (p.charAt(p.length - 1) === '/') p += 'index.html'
  return u.origin + p
}

/* 带 redirected 标记的响应不能用于导航（Safari 报错）：复制为干净响应 */
function cleanResponse(res) {
  if (!res || !res.redirected) return Promise.resolve(res)
  return res.blob().then(function (b) {
    return new Response(b, { status: res.status, statusText: res.statusText, headers: res.headers })
  })
}

function cachePut(key, res) {
  return caches.open(CACHE_NAME).then(function (c) { return c.put(key, res) }).catch(function () {})
}

function fallback(status) {
  return new Response('', { status: status || 504, statusText: 'offline' })
}

function precacheList(cache, list) {
  return Promise.all(list.map(function (u) {
    var key = /\.html?$/i.test(new URL(u, self.location.href).pathname) ? pageKey(abs(u)) : abs(u)
    return fetch(u, { cache: 'reload' }).then(function (r) {
      if (r && r.ok) return cleanResponse(r).then(function (cr) { return cache.put(key, cr) })
    }).catch(function () {})
  }))
}

self.addEventListener('install', function (event) {
  event.waitUntil(
    caches.open(CACHE_NAME).then(function (cache) {
      // 预缓存失败不阻塞安装（部分文件在某种部署形态下不存在）
      return precacheList(cache, PRECACHE_CORE).then(function () {
        return fetch('./SHEEPGEAR.html', { method: 'HEAD', cache: 'reload' }).then(function (r) {
          if (r && r.ok) return precacheList(cache, PRECACHE_MULTI)
        }).catch(function () {})
      })
    }).then(function () { return self.skipWaiting() })
  )
})

self.addEventListener('activate', function (event) {
  event.waitUntil(
    caches.keys().then(function (keys) {
      // 只清理本应用的旧静态缓存；保留用户手动缓存的离线地形包 TILE_CACHE
      return Promise.all(keys.filter(function (k) { return k !== CACHE_NAME && k !== TILE_CACHE && k.indexOf(CACHE_PREFIX) === 0 }).map(function (k) { return caches.delete(k) }))
    }).then(function () { return self.clients.claim() })
  )
})

/* 导航：网络优先 + 超时回退缓存 */
function handlePage(req) {
  var key = pageKey(req.url)
  var net = fetch(req, { cache: 'no-cache' }).then(function (res) {
    if (res && res.ok) {
      return cleanResponse(res).then(function (cr) {
        cachePut(key, cr.clone())
        return cr
      })
    }
    return res
  })
  var cached = function () {
    return caches.match(key).then(function (m) {
      return m || caches.match(req, { ignoreSearch: true })
    }).then(function (m) {
      return m || caches.match(pageKey(abs('./')))
    })
  }
  return new Promise(function (resolve) {
    var done = false
    function finish(r) { if (!done && r) { done = true; resolve(r) } }
    var timer = setTimeout(function () {
      cached().then(function (m) { if (m) finish(m) })
    }, NAV_TIMEOUT)
    net.then(function (res) {
      clearTimeout(timer)
      if (res && (res.ok || res.status < 500)) { finish(res); return }
      return cached().then(function (m) { finish(m || res) })
    }).catch(function () {
      clearTimeout(timer)
      return cached().then(function (m) { finish(m || fallback(503)) })
    })
  })
}

/* 同源版本化资源：缓存优先（精确），离线回退同路径旧版本 */
function handleVersioned(req) {
  return caches.match(req).then(function (m) {
    if (m) return m
    return fetch(req).then(function (res) {
      if (res && res.ok) cachePut(req, res.clone())
      return res
    }).catch(function () {
      return caches.match(req, { ignoreSearch: true }).then(function (m2) { return m2 || fallback() })
    })
  })
}

/* 同源无版本资源：stale-while-revalidate */
function handleSWR(req) {
  return caches.match(req).then(function (m) {
    var net = fetch(req, { cache: 'no-cache' }).then(function (res) {
      if (res && res.ok) cachePut(req, res.clone())
      return res
    })
    if (m) { net.catch(function () {}); return m }
    return net.catch(function () {
      return caches.match(req, { ignoreSearch: true }).then(function (m2) { return m2 || fallback() })
    })
  })
}

/* 第三方库/字体：缓存优先，接受 opaque（status 0） */
function handleLib(req) {
  return caches.match(req).then(function (m) {
    if (m) return m
    return fetch(req).then(function (res) {
      if (res && (res.ok || res.type === 'opaque')) cachePut(req, res.clone())
      return res
    }).catch(function () { return fallback() })
  })
}

self.addEventListener('fetch', function (event) {
  var req = event.request
  if (req.method !== 'GET') return
  var url = new URL(req.url)
  if (url.protocol !== 'http:' && url.protocol !== 'https:') return

  if (url.origin === self.location.origin) {
    if (req.mode === 'navigate' || /\.html?$/i.test(url.pathname) || url.pathname.charAt(url.pathname.length - 1) === '/') {
      event.respondWith(handlePage(req))
      return
    }
    if (url.pathname.indexOf('/sw.js') >= 0) return
    if (STATIC_RE.test(url.pathname)) {
      event.respondWith(url.search ? handleVersioned(req) : handleSWR(req))
    }
    return
  }

  if (LIB_HOSTS.indexOf(url.hostname) >= 0) {
    event.respondWith(handleLib(req))
    return
  }

  if (TILE_HOSTS.indexOf(url.hostname) >= 0 || /\.is\.autonavi\.com$/i.test(url.hostname)) {
    event.respondWith(
      caches.open(TILE_CACHE).then(function (c) { return c.match(req) }).then(function (hit) {
        if (hit) return hit
        return fetch(req)
      }).catch(function () { return fallback(504) })
    )
  }
  // 其余（天气/地理 API 等）不拦截：保持在线语义，由应用层 IndexedDB 兜底
})
