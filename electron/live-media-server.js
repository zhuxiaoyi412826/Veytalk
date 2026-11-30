'use strict'
/**
 * 本机直播流媒体服务器（Nginx 的局域网自测替身）。
 *
 * 直播架构里控制面与媒体面彻底分离：Java 后端只管房间状态、播放地址签名、弹幕 WS，
 * 一个媒体字节都不碰；真正收发流媒体的是一个独立的 HTTP 文件服务器（生产用 Nginx，
 * 见 md/直播.md §10）。本机自测没有 Nginx 时，这个零依赖脚本顶上：
 *   - PUT /hls/{roomId}/{streamKey}/{file} → 落盘 live-data/hls/…（先写 .part 再原子 rename）
 *   - GET /hls/{roomId}/{streamKey}/{file} → 静态返回（带 CORS、Range，m3u8 不缓存）
 *
 * 与 Nginx 方案的差异：局域网自测**不校验签名**——后端下发的 ?expire=&sign= 被忽略，
 * 防盗链仍由路径里不可猜的 streamKey 兜底（每场随机、关播作废）。上生产请换回 §10 的 Nginx。
 *
 * 回放的画面寿命：本进程自带一个周期清理（见 live-retention.js），默认只留 1 天，
 * 可用 IM_LIVE_REPLAY_RETENTION_DAYS 覆盖——它与后端 im.live.replay.retention-days 是同一个数。
 *
 * 用法：node electron/live-media-server.js     （可选 PORT=xxxx 覆盖端口，默认 8088）
 * 配套：im.live.push-base-url=http://127.0.0.1:8088/hls（本机推流，与 DHCP 换 IP 无关）；
 *       play-base-url=/hls（相对路径，观众经前端同源代理拉流，IP 免配，见 md/直播.md §11）
 */
const http = require('http')
const fs = require('fs')
const path = require('path')
const { sweepExpired, DEFAULT_DAYS } = require('./live-retention')

const PORT = Number(process.env.PORT || 8088)
const ROOT = path.join(__dirname, 'live-data') // URI /hls/… → ROOT/hls/…（与 Nginx root /data 同构）
const URL_PREFIX = '/hls/'
const ROOMS_ROOT = path.join(ROOT, 'hls')      // {roomId} 那一层的父目录

// MediaMTX HLS 代理：camera/WHIP 房的播放地址是 /hls/live/{roomId}_{streamKey}/...，
// 需转发到 MediaMTX 的 HLS 口（默认 8888），而非查磁盘静态文件（磁盘上没有这些文件）。
// MTX_HLS_PORT 可通过环境变量覆盖；留空/0 则关闭代理（纯文件模式）。
const MTX_HLS_PORT = Number(process.env.MTX_HLS_PORT || 8888)
const MTX_HLS_PREFIX = '/hls/live/'            // 匹配前缀
const MTX_STRIP = '/hls'                       // 转发时剥掉此前缀，令 /hls/live/... → /live/...
const RETENTION_DAYS = Number(process.env.IM_LIVE_REPLAY_RETENTION_DAYS || DEFAULT_DAYS) || DEFAULT_DAYS
const SWEEP_INTERVAL_MS = 30 * 60 * 1000       // 每 30 分钟扫一轮过期回放

// 与 electron/live.js 的 contentTypeOf、Nginx 播放侧 types 保持一致
const MIME = {
  '.m3u8': 'application/vnd.apple.mpegurl',
  '.m4s': 'video/iso.segment',
  '.mp4': 'video/mp4',
  '.ts': 'video/mp2t',
  // 连麦合成流：主播端 liveComposer PUT 的 WebM 分片与轻量清单（观众端 webmPlayer 拉取）
  '.webm': 'video/webm',
  '.json': 'application/json'
}

function contentTypeOf(file) {
  return MIME[path.extname(file).toLowerCase()] || 'application/octet-stream'
}

// 观众端（hls.js / WebView）与播放口不同源，CORS 头必给；add_header 不跨层继承的道理在这里也一样
function setCors(res) {
  res.setHeader('Access-Control-Allow-Origin', '*')
  res.setHeader('Access-Control-Allow-Methods', 'GET, HEAD, PUT, OPTIONS')
  res.setHeader('Access-Control-Allow-Headers', 'Content-Type, Range')
  res.setHeader('Access-Control-Expose-Headers', 'Content-Length, Content-Range')
}

/** 把 URL path 安全映射到磁盘绝对路径；越界（../ 目录穿越）返回 null */
function resolveSafe(pathname) {
  const rel = pathname.replace(/^\/+/, '')
  const abs = path.resolve(ROOT, rel)
  const rootAbs = path.resolve(ROOT)
  if (abs !== rootAbs && !abs.startsWith(rootAbs + path.sep)) return null
  return abs
}

/**
 * 将 MediaMTX HLS 请求代理到 http://127.0.0.1:MTX_HLS_PORT。
 * 请求路径剥掉 /hls 前缀（/hls/live/... → /live/...），响应中 Location 和 Set-Cookie
 * 的 Path=/live/ 反向改写回 /hls/live/，保证浏览器 cookie 与重定向能继续命中本代理。
 */
function proxyToMtx(req, res, pathname, search) {
  const targetPath = pathname.slice(MTX_STRIP.length) + (search || '')
  const fwdHeaders = {
    host: `127.0.0.1:${MTX_HLS_PORT}`,
    accept: req.headers.accept || '*/*',
    'user-agent': req.headers['user-agent'] || 'live-media-server/1.0'
  }
  if (req.headers.cookie) fwdHeaders.cookie = req.headers.cookie
  if (req.headers.range) fwdHeaders.range = req.headers.range
  if (req.headers['if-modified-since']) fwdHeaders['if-modified-since'] = req.headers['if-modified-since']

  const proxyReq = http.request(
    { hostname: '127.0.0.1', port: MTX_HLS_PORT, method: req.method, path: targetPath, headers: fwdHeaders },
    (proxyRes) => {
      const h = { ...proxyRes.headers }
      // 重写 302/301 Location：MediaMTX 跳 /live/... → 改为 /hls/live/... 才能回到本代理
      if (h.location && h.location.startsWith('/live/')) {
        h.location = MTX_STRIP + h.location
      }
      // 重写 Set-Cookie Path：/live/ → /hls/live/，否则浏览器不会在后续 /hls/live/ 请求中携带
      if (h['set-cookie']) {
        h['set-cookie'] = (Array.isArray(h['set-cookie']) ? h['set-cookie'] : [h['set-cookie']])
          .map((c) => c.replace(/Path=\/live(\/|;)/, `Path=${MTX_STRIP}/live$1`))
      }
      // CORS（代理后的响应同样需要跨域头）
      h['access-control-allow-origin'] = '*'
      h['access-control-allow-methods'] = 'GET, HEAD, OPTIONS'
      h['access-control-allow-headers'] = 'Content-Type, Range'
      h['access-control-expose-headers'] = 'Content-Length, Content-Range, Set-Cookie'
      res.writeHead(proxyRes.statusCode, h)
      proxyRes.pipe(res)
    }
  )
  proxyReq.on('error', (err) => {
    console.warn('[media] MediaMTX 代理失败（检查 MediaMTX 是否运行，HLS 端口是否为 ' + MTX_HLS_PORT + '）:', err.message)
    if (!res.headersSent) send(res, 502, 'MediaMTX unreachable: ' + err.message)
  })
  proxyReq.end()
}

function send(res, code, body) {
  res.writeHead(code, { 'Content-Type': 'text/plain; charset=utf-8' })
  res.end(body)
}

const server = http.createServer((req, res) => {
  setCors(res)
  // 只取 pathname：播放地址带的 ?expire=&sign= 在自测下被忽略（不校验签名）
  const url = new URL(req.url, `http://${req.headers.host || 'localhost'}`)
  const pathname = url.pathname

  if (!pathname.startsWith(URL_PREFIX)) return send(res, 404, 'not found')

  // MediaMTX HLS 代理（camera/WHIP 房）：/hls/live/... → 转发到 MediaMTX 8888
  if (MTX_HLS_PORT > 0 && pathname.startsWith(MTX_HLS_PREFIX)) {
    if (req.method === 'OPTIONS') { res.writeHead(204); return res.end() }
    if (req.method === 'GET' || req.method === 'HEAD') return proxyToMtx(req, res, pathname, url.search)
    return send(res, 405, 'method not allowed')
  }

  const abs = resolveSafe(pathname)
  if (!abs) return send(res, 403, 'forbidden')

  // 预检
  if (req.method === 'OPTIONS') {
    res.writeHead(204)
    return res.end()
  }

  // 推流口：PUT 落盘。先写 {file}.part 收完再 rename，保证 GET 永远看到完整文件或 404，不会读到半截
  if (req.method === 'PUT') {
    const part = abs + '.part'
    fs.mkdirSync(path.dirname(abs), { recursive: true })
    const ws = fs.createWriteStream(part)
    req.pipe(ws)
    ws.on('finish', () => {
      fs.rename(part, abs, (err) => {
        if (err) {
          console.warn('[media] rename 失败:', err.message)
          return send(res, 500, 'write failed')
        }
        console.log('[media] PUT', pathname)
        res.writeHead(201) // electron/live.js 判 ok||201||204 为成功
        res.end()
      })
    })
    ws.on('error', (err) => {
      console.warn('[media] 写盘失败:', err.message)
      send(res, 500, 'write failed')
    })
    return
  }

  // 播放口：GET/HEAD 静态返回，支持单段 Range（MSE/部分播放器会发）
  if (req.method === 'GET' || req.method === 'HEAD') {
    fs.stat(abs, (err, stat) => {
      if (err || !stat.isFile()) return send(res, 404, 'not found')
      const type = contentTypeOf(abs)
      // m3u8 清单与连麦 manifest.json 滚动更新绝不缓存；分片（.m4s/.webm）不可变可长缓存
      const rolling = abs.endsWith('.m3u8') || abs.endsWith('manifest.json')
      res.setHeader('Cache-Control', rolling ? 'no-store, must-revalidate' : 'public, max-age=3600')
      const range = req.headers.range
      if (range) {
        const m = /bytes=(\d*)-(\d*)/.exec(range)
        let start = m && m[1] ? parseInt(m[1], 10) : 0
        let end = m && m[2] ? parseInt(m[2], 10) : stat.size - 1
        if (isNaN(start) || start < 0) start = 0
        if (isNaN(end) || end >= stat.size) end = stat.size - 1
        if (start > end) {
          res.writeHead(416, { 'Content-Range': `bytes */${stat.size}` })
          return res.end()
        }
        res.writeHead(206, {
          'Content-Type': type,
          'Content-Range': `bytes ${start}-${end}/${stat.size}`,
          'Accept-Ranges': 'bytes',
          'Content-Length': end - start + 1
        })
        if (req.method === 'HEAD') return res.end()
        fs.createReadStream(abs, { start, end }).pipe(res)
        return
      }
      res.writeHead(200, { 'Content-Type': type, 'Content-Length': stat.size, 'Accept-Ranges': 'bytes' })
      if (req.method === 'HEAD') return res.end()
      fs.createReadStream(abs).pipe(res)
    })
    return
  }

  return send(res, 405, 'method not allowed')
})

// 监听 0.0.0.0：局域网里的手机/别的电脑才连得进来（只听 localhost 就只能本机看）
server.listen(PORT, '0.0.0.0', () => {
  console.log('[media] 直播流媒体服务器已启动（Nginx 局域网自测替身）')
  console.log(`[media] 监听 http://0.0.0.0:${PORT}   落盘根目录 ${ROOT}`)
  console.log(`[media] 后端 im.live：push-base-url=http://127.0.0.1:${PORT}/hls、play-base-url=/hls（前端同源，IP 免配）`)
  if (MTX_HLS_PORT > 0) {
    console.log(`[media] MediaMTX HLS 代理已启用：/hls/live/... → http://127.0.0.1:${MTX_HLS_PORT}/live/...（camera/WHIP 房播放）`)
  }
  console.log('[media] 仅局域网自测：不校验签名、无 HTTPS；生产请改用 md/直播.md §10 的 Nginx')
  console.log(`[media] 回放源文件保留 ${RETENTION_DAYS} 天，每 ${SWEEP_INTERVAL_MS / 60000} 分钟清理一次过期房间`)
})

// 画面寿命不靠人记着删：启动后补一轮（上一次进程没跑时积下来的），之后周期扫。
// 口径是「整个房间目录里最新文件的 mtime」，正在直播的房间永远不会被误删（见 live-retention.js 头注释）
const runSweep = () => {
  try {
    const s = sweepExpired({ root: ROOMS_ROOT, days: RETENTION_DAYS })
    if (s.deleted || s.failed) {
      console.log(`[media] 过期回放清理：删 ${s.deleted} 个房间，释放约 ${(s.freedBytes / 1024 / 1024).toFixed(1)}MB`)
    }
  } catch (err) {
    console.warn('[media] 回放清理异常（不影响收流）:', err.message)
  }
}
setTimeout(runSweep, 5000)
setInterval(runSweep, SWEEP_INTERVAL_MS)
