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
                            if (!ScreenCastController.state.value.audio) {
                                close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "audio-disabled"))
                                return@webSocket
                            }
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
            <div id="bar"><span>toTool 投屏</span><button id="audio">开启音频</button></div>
            <script>
            (function(){
              var img=document.getElementById('screen');
              var hint=document.getElementById('hint');
              var button=document.getElementById('audio');
              var ctx=null, ws=null, nextTime=0;
              img.addEventListener('load', function(){ hint.style.display='none'; });
              img.addEventListener('error', function(){
                hint.style.display='flex';
                setTimeout(function(){ img.src='/stream?t='+Date.now(); }, 1200);
              });
              button.addEventListener('click', async function(){
                if (ws) {
                  try { ws.close(); } catch(e) {}
                  ws=null;
                  button.textContent='开启音频';
                  return;
                }
                try {
                  ctx = new (window.AudioContext||window.webkitAudioContext)({sampleRate:48000});
                  await ctx.resume();
                  ws = new WebSocket((location.protocol==='https:'?'wss://':'ws://')+location.host+'/audio');
                  ws.binaryType='arraybuffer';
                  var audioContext=ctx, socket=ws;
                  socket.onmessage=function(event){
                    if (!audioContext || socket !== ws) return;
                    var pcm=new Int16Array(event.data);
                    var f32=new Float32Array(pcm.length);
                    for (var i=0;i<pcm.length;i++) f32[i]=pcm[i]/32768;
                    var buffer=audioContext.createBuffer(1,f32.length,48000);
                    buffer.copyToChannel(f32,0);
                    var source=audioContext.createBufferSource();
                    source.buffer=buffer;
                    source.connect(audioContext.destination);
                    var now=audioContext.currentTime;
                    if (nextTime<now) nextTime=now+0.05;
                    source.start(nextTime);
                    nextTime+=buffer.duration;
                  };
                  socket.onclose=function(){ if (socket===ws) { ws=null; button.textContent='开启音频'; } };
                  button.textContent='关闭音频';
                } catch(e) {
                  button.textContent='音频不可用';
                }
              });
            })();
            </script>
            </body>
            </html>
        """.trimIndent()
    }
}
