package com.mingdai.toTool.screencast

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.header
import io.ktor.server.response.respondOutputStream
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.send
import java.io.OutputStream
import java.net.ServerSocket

/** 局域网投屏网页：MJPEG 视频 + WebSocket PCM 音频，无身份校验。 */
internal class ScreenCastServer {
    private var server: EmbeddedServer<*, *>? = null

    fun start(): Int? {
        for (port in 1027..1127) {
            if (!portFree(port)) continue
            val instance = runCatching {
                val engine = embeddedServer(CIO, port = port, host = "0.0.0.0") {
                    install(WebSockets)
                    routing {
                        get("/") {
                            call.response.header("Cache-Control", "no-store")
                            call.respondText(PAGE, ContentType.Text.Html)
                        }
                        get("/status") {
                            call.response.header("Cache-Control", "no-store")
                            val state = ScreenCastController.state.value
                            call.respondText(
                                """{"running":${state.running},"advanced":${state.advanced},"audio":${state.audio}}""",
                                ContentType.Application.Json,
                            )
                        }
                        get("/stream") {
                            call.response.header("Cache-Control", "no-store")
                            call.respondOutputStream(
                                ContentType.parse("multipart/x-mixed-replace; boundary=frame"),
                                HttpStatusCode.OK,
                            ) {
                                streamFrames(this)
                            }
                        }
                        webSocket("/audio") {
                            ScreenCastController.clientOpened()
                            try {
                                ScreenCastController.audioFrames.collect { pcm ->
                                    send(Frame.Binary(true, pcm))
                                }
                            } finally {
                                ScreenCastController.clientClosed()
                            }
                        }
                    }
                }
                engine.start(wait = false)
                engine
            }.getOrNull() ?: continue
            server = instance
            return port
        }
        return null
    }

    fun stop() {
        runCatching { server?.stop(0, 0) }
        server = null
    }

    private suspend fun streamFrames(out: OutputStream) {
        ScreenCastController.clientOpened()
        try {
            var last: ByteArray? = null
            ScreenCastController.frames.collect { frame ->
                if (frame == null || frame === last) return@collect
                last = frame
                out.write("--frame\r\n".toByteArray())
                out.write("Content-Type: image/jpeg\r\n".toByteArray())
                out.write("Content-Length: ${frame.size}\r\n\r\n".toByteArray())
                out.write(frame)
                out.write("\r\n".toByteArray())
                out.flush()
            }
        } finally {
            ScreenCastController.clientClosed()
        }
    }

    private fun portFree(port: Int): Boolean = runCatching {
        ServerSocket(port).use { true }
    }.getOrDefault(false)

    companion object {
        private val PAGE = """
            <!DOCTYPE html>
            <html lang="zh-CN">
            <head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
            <title>toTool 浏览器投屏</title>
            <style>
              html,body{margin:0;height:100%;background:#050505;color:#ddd;font-family:system-ui,sans-serif;overflow:hidden}
              #stage{position:fixed;inset:0;display:flex;align-items:center;justify-content:center}
              #screen{max-width:100%;max-height:100%;width:auto;height:auto;object-fit:contain;background:#000}
              #bar{position:fixed;left:50%;bottom:max(16px,env(safe-area-inset-bottom));transform:translateX(-50%);
                   display:flex;gap:8px;align-items:center;background:rgba(20,20,24,.72);backdrop-filter:blur(10px);
                   border:1px solid rgba(255,255,255,.12);border-radius:999px;padding:7px 8px;font-size:12px;z-index:5}
              #bar button{border:0;border-radius:999px;padding:9px 16px;background:#8a1f2b;color:#fff;font-size:13px}
              #bar span{opacity:.65;padding:0 8px;white-space:nowrap}
              #hint{position:fixed;inset:0;display:flex;align-items:center;justify-content:center;color:#777;font-size:14px;pointer-events:none}
            </style>
            </head>
            <body>
            <div id="stage"><img id="screen" alt="手机屏幕" src="/stream"></div>
            <div id="hint">正在等待手机画面…</div>
            <div id="bar"><span>toTool 投屏</span><button id="audio" style="display:none">激活音频</button></div>
            <script>
            (function(){
              var img=document.getElementById('screen');
              var hint=document.getElementById('hint');
              var button=document.getElementById('audio');
              var ctx=null, ws=null, nextTime=0, audioActive=false;
              var scheduled=[];
              var TARGET_LATENCY=0.03;
              var MAX_LATENCY=0.10;
              img.addEventListener('load', function(){ hint.style.display='none'; });
              img.addEventListener('error', function(){
                hint.style.display='flex';
                setTimeout(function(){ img.src='/stream?t='+Date.now(); }, 1200);
              });
              function ensureContext(){
                if (ctx) return ctx;
                try {
                  ctx=new (window.AudioContext||window.webkitAudioContext)({latencyHint:'interactive'});
                } catch(e) {
                  ctx=new (window.AudioContext||window.webkitAudioContext)();
                }
                ctx.onstatechange=function(){
                  if (ctx.state!=='running') {
                    audioActive=false;
                    if (ws) button.style.display='';
                  } else if (audioActive) {
                    button.style.display='none';
                  }
                };
                return ctx;
              }
              function trimFuture(now){
                var kept=[];
                var latest=now+TARGET_LATENCY;
                for (var i=0;i<scheduled.length;i++) {
                  var item=scheduled[i];
                  if (item.end<=now) continue;
                  if (item.start>now+0.005) {
                    try { item.node.stop(); } catch(e) {}
                    continue;
                  }
                  kept.push(item);
                  if (item.end>latest) latest=item.end;
                }
                scheduled=kept;
                nextTime=Math.max(now+TARGET_LATENCY,latest);
              }
              function playPcm(data){
                if (!ctx || ctx.state!=='running') {
                  if (ws) button.style.display='';
                  return;
                }
                var pcm=new Int16Array(data);
                var frames=pcm.length>>1;
                if (frames<=0) return;
                var buffer=ctx.createBuffer(2,frames,48000);
                var left=buffer.getChannelData(0);
                var right=buffer.getChannelData(1);
                for (var i=0;i<frames;i++) {
                  left[i]=pcm[i*2]/32768;
                  right[i]=pcm[i*2+1]/32768;
                }
                var now=ctx.currentTime;
                if (nextTime<now-0.02) {
                  nextTime=now+TARGET_LATENCY;
                } else if (nextTime>now+MAX_LATENCY) {
                  trimFuture(now);
                }
                var source=ctx.createBufferSource();
                source.buffer=buffer;
                source.connect(ctx.destination);
                source.start(nextTime);
                var item={node:source,start:nextTime,end:nextTime+buffer.duration};
                scheduled.push(item);
                source.onended=function(){
                  var index=scheduled.indexOf(item);
                  if (index>=0) scheduled.splice(index,1);
                };
                nextTime+=buffer.duration;
                audioActive=true;
                button.style.display='none';
              }
              function connectAudio(){
                if (ws) return;
                var context=ensureContext();
                var socket=new WebSocket((location.protocol==='https:'?'wss://':'ws://')+location.host+'/audio');
                socket.binaryType='arraybuffer';
                ws=socket;
                socket.onmessage=function(event){
                  if (socket===ws) playPcm(event.data);
                };
                socket.onclose=function(){
                  if (socket===ws) ws=null;
                  audioActive=false;
                };
                socket.onerror=function(){
                  if (socket===ws) {
                    audioActive=false;
                    button.style.display='';
                  }
                };
                var resumeTimer=setTimeout(function(){
                  if (context.state!=='running') button.style.display='';
                },300);
                context.resume().then(function(){
                  clearTimeout(resumeTimer);
                  if (context.state!=='running') button.style.display='';
                }).catch(function(){
                  clearTimeout(resumeTimer);
                  button.style.display='';
                });
              }
              function checkStatus(){
                fetch('/status',{cache:'no-store'}).then(function(r){return r.json();}).then(function(s){
                  if (!s.audio) {
                    button.style.display='none';
                    if (ws) {
                      try { ws.close(); } catch(e) {}
                      ws=null;
                    }
                    return;
                  }
                  if (!ws) connectAudio();
                }).catch(function(){});
              }
              button.addEventListener('click', function(){
                var context=ensureContext();
                context.resume().catch(function(){});
                if (!ws) connectAudio();
                setTimeout(function(){
                  if (context.state!=='running') button.style.display='';
                }, 250);
              });
              checkStatus();
              setInterval(checkStatus, 2000);
            })();
            </script>
            </body>
            </html>
        """.trimIndent()
    }
}
