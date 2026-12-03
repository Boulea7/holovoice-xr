package api

// companionPageHTML is a lightweight zero-dependency mobile HTML5 web app served at GET /companion.
// Scanning the Space Pro QR opens /companion?code=XXXXXX, auto-claims a LAN Bearer token,
// captures 16kHz mono PCM from the phone mic as source_role="interlocutor_mic", and mirrors live bilingual subtitles.
const companionPageHTML = `<!doctype html>
<html lang="zh-CN">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no" />
  <title>HoloVoice XR · 手机伴侣麦</title>
  <style>
    :root {
      color-scheme: dark;
      --bg: #070b14;
      --card: rgba(17, 25, 40, 0.78);
      --border: rgba(148, 163, 184, 0.22);
      --accent: #38bdf8;
      --ok: #34d399;
      --warn: #fbbf24;
      --danger: #f87171;
      --text: #f8fafc;
      --muted: #94a3b8;
    }
    * { box-sizing: border-box; }
    body {
      margin: 0;
      min-height: 100dvh;
      font-family: -apple-system, BlinkMacSystemFont, "PingFang SC", "Segoe UI", sans-serif;
      background: radial-gradient(circle at top, #0f172a 0%, var(--bg) 65%);
      color: var(--text);
      display: flex;
      flex-direction: column;
      padding: 16px;
      gap: 12px;
    }
    header {
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: 8px;
    }
    .brand { font-weight: 700; font-size: 18px; letter-spacing: -0.01em; }
    .pill {
      font-size: 12px;
      padding: 4px 10px;
      border-radius: 999px;
      border: 1px solid var(--border);
      background: var(--card);
      color: var(--muted);
    }
    .pill.live { border-color: rgba(52, 211, 153, 0.5); color: var(--ok); }
    .card {
      background: var(--card);
      border: 1px solid var(--border);
      border-radius: 16px;
      padding: 14px;
      backdrop-filter: blur(16px);
    }
    .row { display: flex; gap: 8px; align-items: center; }
    input {
      flex: 1;
      background: rgba(15, 23, 42, 0.9);
      border: 1px solid var(--border);
      color: var(--text);
      border-radius: 10px;
      padding: 10px 12px;
      font-size: 15px;
      outline: none;
    }
    input:focus { border-color: var(--accent); }
    button {
      border: none;
      border-radius: 12px;
      padding: 11px 16px;
      font-size: 15px;
      font-weight: 600;
      cursor: pointer;
      color: #04111d;
      background: var(--accent);
      transition: transform 0.12s ease, opacity 0.15s ease;
    }
    button:active { transform: scale(0.97); }
    button.secondary {
      background: rgba(148, 163, 184, 0.18);
      color: var(--text);
    }
    button.recording {
      background: var(--danger);
      color: #fff;
      width: 100%;
      padding: 16px;
      font-size: 16px;
    }
    button.mic-idle {
      background: linear-gradient(135deg, #38bdf8, #34d399);
      color: #04111d;
      width: 100%;
      padding: 16px;
      font-size: 16px;
    }
    .meter-wrap {
      height: 8px;
      border-radius: 999px;
      background: rgba(148, 163, 184, 0.16);
      overflow: hidden;
      margin-top: 10px;
    }
    .meter-fill {
      height: 100%;
      width: 0%;
      background: linear-gradient(90deg, #38bdf8, #34d399);
      transition: width 80ms linear;
    }
    #captions {
      flex: 1;
      overflow-y: auto;
      display: flex;
      flex-direction: column;
      gap: 8px;
      min-height: 220px;
    }
    .seg {
      padding: 10px 12px;
      border-radius: 12px;
      background: rgba(15, 23, 42, 0.72);
      border: 1px solid rgba(148, 163, 184, 0.16);
    }
    .seg-head {
      display: flex;
      justify-content: space-between;
      font-size: 12px;
      color: var(--accent);
      margin-bottom: 4px;
    }
    .seg-text { font-size: 15px; line-height: 1.4; }
    .seg-trans { font-size: 13px; color: var(--muted); margin-top: 4px; }
    .hint { font-size: 12px; color: var(--muted); margin-top: 8px; }
  </style>
</head>
<body>
  <header>
    <div class="brand" id="title">HoloVoice 手机伴侣麦</div>
    <div class="row">
      <button id="langToggle" class="secondary" style="padding:6px 10px;font-size:12px;">EN</button>
      <span id="statusPill" class="pill">未连接</span>
    </div>
  </header>

  <section class="card" id="pairCard">
    <div class="row" style="margin-bottom:8px;">
      <input id="speakerName" placeholder="发言人名称（如：张三 / Guest）" />
    </div>
    <div class="row" id="codeRow">
      <input id="pairCode" inputmode="numeric" maxlength="6" placeholder="6位配对码（扫码自动填入）" />
      <button id="pairBtn">配对连接</button>
    </div>
    <div class="hint" id="pairHint">音频以 interlocutor_mic 角色直传至 HoloVoice 引擎，实时同步双语字幕。</div>
  </section>

  <section class="card">
    <button id="micBtn" class="mic-idle">开启手机伴侣麦</button>
    <div class="meter-wrap"><div id="meter" class="meter-fill"></div></div>
    <div class="hint" id="micHint">点击后将采集 16kHz 单声道语音并实时推送至空间字幕。</div>
  </section>

  <section class="card" style="flex:1;display:flex;flex-direction:column;">
    <div style="font-size:13px;color:var(--muted);margin-bottom:8px;" id="mirrorLabel">实时双语字幕镜像</div>
    <div id="captions"></div>
  </section>

  <script>
    const STR = {
      zh: {
        title: "HoloVoice 手机伴侣麦",
        langBtn: "EN",
        disconnected: "未连接",
        connected: "已连接",
        pairing: "配对中...",
        pairBtn: "配对连接",
        namePh: "发言人名称（如：张三 / Guest）",
        codePh: "6位配对码（扫码自动填入）",
        pairHint: "音频以 interlocutor_mic 角色直传至 HoloVoice 引擎，实时同步双语字幕。",
        startMic: "开启手机伴侣麦",
        stopMic: "停止采集",
        micHint: "点击后将采集 16kHz 单声道语音并实时推送至空间字幕。",
        mirror: "实时双语字幕镜像",
        pairedOk: "已通过配对认证，正在连接伴侣音频通道...",
        pairFail: "配对失败：",
        micErr: "麦克风权限或 HTTPS 限制："
      },
      en: {
        title: "HoloVoice Phone Companion",
        langBtn: "中文",
        disconnected: "Disconnected",
        connected: "Connected",
        pairing: "Pairing...",
        pairBtn: "Pair & Connect",
        namePh: "Speaker name (e.g. Guest)",
        codePh: "6-digit pairing code",
        pairHint: "Streams audio as interlocutor_mic directly into HoloVoice with live bilingual subtitles.",
        startMic: "Start Companion Mic",
        stopMic: "Stop Companion Mic",
        micHint: "Captures 16kHz mono PCM16 audio for real-time spatial subtitles.",
        mirror: "Live Bilingual Subtitle Mirror",
        pairedOk: "Paired! Connecting companion stream...",
        pairFail: "Pairing failed: ",
        micErr: "Microphone unavailable: "
      }
    };

    let lang = (navigator.language || "zh").toLowerCase().startsWith("en") ? "en" : "zh";
    let bearerToken = sessionStorage.getItem("hv_companion_token") || "";
    let ws = null;
    let audioCtx = null;
    let mediaStream = null;
    let processor = null;
    let recording = false;
    const segments = new Map();

    const $ = (id) => document.getElementById(id);

    function applyI18n() {
      const t = STR[lang];
      $("title").textContent = t.title;
      $("langToggle").textContent = t.langBtn;
      $("pairBtn").textContent = t.pairBtn;
      $("speakerName").placeholder = t.namePh;
      $("pairCode").placeholder = t.codePh;
      $("pairHint").textContent = t.pairHint;
      $("micBtn").textContent = recording ? t.stopMic : t.startMic;
      $("micHint").textContent = t.micHint;
      $("mirrorLabel").textContent = t.mirror;
      if (!ws || ws.readyState !== WebSocket.OPEN) {
        $("statusPill").textContent = t.disconnected;
      }
    }

    $("langToggle").onclick = () => {
      lang = lang === "zh" ? "en" : "zh";
      applyI18n();
    };

    function setStatus(ok, text) {
      const el = $("statusPill");
      el.textContent = text;
      el.className = ok ? "pill live" : "pill";
    }

    function renderCaptions() {
      const box = $("captions");
      const list = Array.from(segments.values()).slice(-20).reverse();
      box.innerHTML = "";
      for (const s of list) {
        const div = document.createElement("div");
        div.className = "seg";
        const head = document.createElement("div");
        head.className = "seg-head";
        head.textContent = (s.speaker_name || s.speaker_id || "Speaker") + (s.is_final ? "" : " · ...");
        const txt = document.createElement("div");
        txt.className = "seg-text";
        txt.textContent = s.text || "";
        div.appendChild(head);
        div.appendChild(txt);
        if (s.translation) {
          const tr = document.createElement("div");
          tr.className = "seg-trans";
          tr.textContent = s.translation;
          div.appendChild(tr);
        }
        box.appendChild(div);
      }
    }

    async function claimCode(code) {
      const t = STR[lang];
      setStatus(false, t.pairing);
      const res = await fetch("/api/v1/pair/claim", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ code })
      });
      const data = await res.json();
      if (!res.ok || !data.bearer_token) {
        throw new Error(data.error || ("HTTP " + res.status));
      }
      bearerToken = data.bearer_token;
      sessionStorage.setItem("hv_companion_token", bearerToken);
      $("pairHint").textContent = t.pairedOk;
      connectWS();
    }

    function connectWS() {
      if (ws) {
        try { ws.close(); } catch (_) {}
      }
      const proto = location.protocol === "https:" ? "wss:" : "ws:";
      const params = new URLSearchParams({
        source_role: "interlocutor_mic",
        sample_rate: "16000"
      });
      const name = $("speakerName").value.trim();
      if (name) params.set("speaker_name", name);
      if (bearerToken) params.set("token", bearerToken);

      ws = new WebSocket(proto + "//" + location.host + "/ws/companion?" + params.toString());
      ws.binaryType = "arraybuffer";
      ws.onopen = () => setStatus(true, STR[lang].connected);
      ws.onclose = () => setStatus(false, STR[lang].disconnected);
      ws.onerror = () => setStatus(false, STR[lang].disconnected);
      ws.onmessage = (ev) => {
        try {
          const msg = JSON.parse(ev.data);
          if (msg.type === "snapshot" && Array.isArray(msg.segments)) {
            segments.clear();
            for (const s of msg.segments) segments.set(s.utterance_id || s.id, s);
            renderCaptions();
          } else if ((msg.type === "caption.partial" || msg.type === "caption.final") && msg.segment) {
            segments.set(msg.segment.utterance_id || msg.segment.id, msg.segment);
            renderCaptions();
          }
        } catch (_) {}
      };
    }

    function downsampleTo16kPCM16(float32, inputRate) {
      const targetRate = 16000;
      const ratio = inputRate / targetRate;
      const outLen = Math.max(1, Math.floor(float32.length / ratio));
      const out = new Int16Array(outLen);
      for (let i = 0; i < outLen; i++) {
        const idx = Math.min(float32.length - 1, Math.floor(i * ratio));
        const s = Math.max(-1, Math.min(1, float32[idx]));
        out[i] = s < 0 ? s * 32768 : s * 32767;
      }
      return out;
    }

    async function toggleMic() {
      const t = STR[lang];
      if (recording) {
        recording = false;
        if (processor) { processor.disconnect(); processor = null; }
        if (audioCtx) { await audioCtx.close(); audioCtx = null; }
        if (mediaStream) { mediaStream.getTracks().forEach((tr) => tr.stop()); mediaStream = null; }
        $("meter").style.width = "0%";
        $("micBtn").className = "mic-idle";
        $("micBtn").textContent = t.startMic;
        return;
      }
      try {
        if (!ws || ws.readyState !== WebSocket.OPEN) connectWS();
        mediaStream = await navigator.mediaDevices.getUserMedia({
          audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true, channelCount: 1 }
        });
        audioCtx = new (window.AudioContext || window.webkitAudioContext)();
        const src = audioCtx.createMediaStreamSource(mediaStream);
        processor = audioCtx.createScriptProcessor(4096, 1, 1);
        processor.onaudioprocess = (e) => {
          if (!recording) return;
          const ch = e.inputBuffer.getChannelData(0);
          let sum = 0;
          for (let i = 0; i < ch.length; i++) sum += ch[i] * ch[i];
          const rms = Math.sqrt(sum / ch.length);
          $("meter").style.width = Math.min(100, Math.round(rms * 350)) + "%";
          if (ws && ws.readyState === WebSocket.OPEN) {
            const pcm16 = downsampleTo16kPCM16(ch, audioCtx.sampleRate);
            ws.send(pcm16.buffer);
          }
        };
        src.connect(processor);
        processor.connect(audioCtx.destination);
        recording = true;
        $("micBtn").className = "recording";
        $("micBtn").textContent = t.stopMic;
      } catch (err) {
        $("micHint").textContent = t.micErr + (err && err.message ? err.message : String(err));
      }
    }

    $("pairBtn").onclick = async () => {
      const code = $("pairCode").value.trim();
      if (code) {
        try {
          await claimCode(code);
        } catch (err) {
          $("pairHint").textContent = STR[lang].pairFail + (err.message || err);
        }
      } else {
        connectWS();
      }
    };
    $("micBtn").onclick = toggleMic;

    applyI18n();
    const qs = new URLSearchParams(location.search);
    const urlCode = qs.get("code");
    const urlName = qs.get("speaker_name") || qs.get("name");
    if (urlName) $("speakerName").value = urlName;
    if (urlCode) {
      $("pairCode").value = urlCode;
      claimCode(urlCode).catch((err) => {
        $("pairHint").textContent = STR[lang].pairFail + (err.message || err);
      });
    } else if (bearerToken || location.hostname === "127.0.0.1" || location.hostname === "localhost") {
      connectWS();
    }
  </script>
</body>
</html>
`
