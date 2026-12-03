package api

// companionPageHTML is a lightweight zero-dependency mobile HTML5 web app served at GET /companion.
// Scanning the Space Pro QR opens /companion?code=XXXXXX, auto-claims a LAN Bearer token,
// captures 16kHz mono PCM from the phone mic as source_role="interlocutor_mic", and mirrors live bilingual subtitles.
const companionPageHTML = `<!doctype html>
<html lang="zh-CN">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover" />
  <title>HoloVoice XR · 手机伴侣麦</title>
  <style>
    :root {
      color-scheme: light;
      --ink: #202b31;
      --secondary: #4a5961;
      --accent: #255c50;
      --focus: #326776;
      --surface: linear-gradient(142deg, rgba(255,255,255,.97), rgba(255,255,255,.74) 51%, rgba(242,248,247,.78));
      --lift: inset 1px 1px 0 rgba(255,255,255,.94), inset -1px -1px 0 rgba(255,255,255,.27), 0 10px 32px -17px rgba(54,78,82,.28);
    }
    * { box-sizing: border-box; }
    body {
      margin: 0; min-height: 100vh; min-height: 100svh;
      color: var(--ink); background: linear-gradient(132deg,#fafaf7,#e9efef 55%,#e3e9e8);
      font: 16px/1.5 -apple-system,BlinkMacSystemFont,"PingFang SC","Segoe UI",sans-serif;
      -webkit-font-smoothing: antialiased;
    }
    main { width: min(100%, 900px); margin: 0 auto; padding: 44px 28px max(36px,env(safe-area-inset-bottom)); }
    header,.row,.control-title,.status { display: flex; align-items: center; gap: 10px; }
    header { justify-content: space-between; margin: 0 2px 28px; }
    .brand { font-size: 18px; font-weight: 650; letter-spacing: -.035em; }
    .status { color: var(--secondary); font-size: 13px; }
    .pill { white-space: nowrap; }
    .pill::before { content: ""; display: inline-block; vertical-align: .05em; width: 7px; height: 7px; border-radius: 50%; margin-inline-end: 6px; background: #859095; }
    .pill.live::before { background: #3d7667; }
    .layout { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 1.18fr); gap: 16px; align-items: start; }
    .stack { display: grid; gap: 16px; }
    .card {
      min-width: 0; padding: 24px; border-radius: 24px; background: var(--surface);
      box-shadow: var(--lift); backdrop-filter: blur(22px) saturate(112%); -webkit-backdrop-filter: blur(22px) saturate(112%);
    }
    h1,h2,p { margin: 0; }
    h1 { font-size: clamp(26px, 4vw, 32px); line-height: 1.2; font-weight: 650; letter-spacing: -.045em; }
    h2 { font-size: 18px; line-height: 1.36; font-weight: 650; letter-spacing: -.025em; }
    .control-title { gap: 13px; margin-bottom: 19px; }
    .mic-mark { width: 42px; height: 42px; flex: 0 0 auto; padding: 10px; border-radius: 15px; color: #37534e; background: linear-gradient(145deg,#fff,#e6eeeb); box-shadow: var(--lift); }
    .hint,.seg-trans { font-size: 14px; line-height: 1.55; color: var(--secondary); overflow-wrap: anywhere; }
    .hint { margin: 10px 0 0; }
    .pair-actions:has(button:not([hidden])) { margin-top: 12px; }
    label { display: block; margin: 13px 0 4px; font-size: 13px; font-weight: 600; color: var(--secondary); }
    input,button { font: inherit; }
    input {
      min-width: 0; width: 100%; height: 46px; padding: 0 12px; border: 0; border-radius: 12px;
      color: var(--ink); background: rgba(223,232,231,.66);
    }
    input::placeholder { color: #53656a; opacity: 1; }
    button {
      cursor: pointer; min-height: 44px; border: 0; padding: 8px 15px; border-radius: 99px;
      font-weight: 600; color: var(--ink); background: rgba(225,233,232,.9); white-space: nowrap;
    }
    button:focus-visible,input:focus-visible { outline: 3px solid var(--focus); outline-offset: 3px; }
    button:active { transform: translateY(1px); }
    button:disabled { cursor: default; transform: none; color: #586368; background: #e0e5e5; }
    #langToggle { padding: 5px 11px; font-size: 13px; background: rgba(255,255,255,.70); box-shadow: var(--lift); }
    #pairBtn,.mic-idle,.recording { background: var(--ink); color: #fff; }
    .mic-idle,.recording { width: 100%; }
    .recording { background: #803936; }
    .meter-wrap { margin: 14px 0 0; height: 4px; border-radius: 4px; overflow: hidden; background: rgba(125,151,145,.20); }
    .meter-fill { height: 100%; width: 0; background: #397463; transition: width 80ms linear; }
    #captions { display: grid; align-content: start; gap: 7px; max-height: 56vh; overflow-y: auto; }
    .captions-card { background: rgba(250,252,251,.95); }
    .captions-card h2 { margin-bottom: 12px; }
    .seg { padding: 9px 0; }
    .seg + .seg { box-shadow: 0 -1px 0 rgba(53,80,73,.10); }
    .seg-head { color: var(--accent); font-size: 13px; font-weight: 600; }
    .seg-text { font-size: 17px; line-height: 1.55; overflow-wrap: anywhere; }
    .seg-trans { margin-top: 3px; }
    [hidden] { display: none !important; }
    @media (max-width: 670px) {
      main { max-width: 500px; padding: 22px 15px max(28px,env(safe-area-inset-bottom)); }
      header { margin-bottom: 19px; }
      .layout { grid-template-columns: minmax(0,1fr); gap: 13px; }
      .stack { gap: 13px; }
      .card { padding: 20px; border-radius: 21px; }
    }
    @media (prefers-contrast: more) {
      .card { background: #fff; outline: 1px solid #6d7e80; }
      input { outline: 1px solid #68787a; }
      .hint,.seg-trans,.status { color: #28373a; }
    }
    @media (prefers-reduced-transparency: reduce) { .card { background: #fafcfb; backdrop-filter: none; -webkit-backdrop-filter: none; } }
    @media (prefers-reduced-motion: reduce) { .meter-fill { transition: none; } }
  </style>
</head>
<body>
  <main>
    <header>
      <span class="brand">HoloVoice XR</span>
      <div class="status"><span id="statusPill" class="pill" role="status">待配对</span><button id="langToggle" type="button">EN</button></div>
    </header>
    <div class="layout">
      <div class="stack">
        <section class="card" id="pairCard">
          <div class="control-title">
            <svg class="mic-mark" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true"><rect x="9" y="2.5" width="6" height="12" rx="3"/><path d="M5.5 11a6.5 6.5 0 0 0 13 0M12 17.5V21M9 21h6"/></svg>
            <h1 id="title">手机麦克风</h1>
          </div>
          <form id="pairForm">
            <label id="nameLabel" for="speakerName">发言人</label>
            <input id="speakerName" autocomplete="off" placeholder="可选" />
            <label id="codeLabel" for="pairCode">头显配对码</label>
            <div class="row" id="codeRow">
              <input id="pairCode" autocomplete="one-time-code" inputmode="numeric" maxlength="6" placeholder="6 位数字" />
              <button id="pairBtn" type="submit">连接</button>
            </div>
          </form>
          <div class="row pair-actions">
            <button id="retryBtn" type="button" hidden>重新连接</button>
            <button id="changeBtn" type="button" hidden>更换配对</button>
          </div>
          <p class="hint" id="pairHint" role="status">在头显的手机麦克风页面查看配对码。</p>
        </section>
        <section class="card">
          <button id="micBtn" type="button" class="mic-idle" disabled>开始收音</button>
          <div class="meter-wrap" aria-hidden="true"><div id="meter" class="meter-fill"></div></div>
          <p class="hint" id="micHint" role="status">连接后，允许使用手机麦克风即可开始。</p>
        </section>
      </div>
      <section class="card captions-card" aria-labelledby="mirrorLabel">
        <h2 id="mirrorLabel">实时字幕</h2>
        <p class="hint" id="emptyCaption">开始收音后，说话内容会在这里显示。</p>
        <div id="captions" role="log" aria-live="polite"></div>
      </section>
    </div>
  </main>

  <script>
    const STR = {
      zh: {
        title: "手机麦克风", langBtn: "EN", unpaired: "待配对", disconnected: "已断开", paired: "已配对", connecting: "正在连接", pairing: "正在配对",
        retry: "重新连接", change: "更换配对", cancelChange: "取消更换", connectedHint: "已连接至配对的语音引擎。", disconnectedHint: "连接已断开。可重新连接，或使用新的头显配对码。",
        pairBtn: "连接", nameLabel: "发言人", codeLabel: "头显配对码", namePh: "可选", codePh: "6 位数字",
        pairHint: "扫描头显上的二维码，或输入其配对码。", startMic: "开始收音", stopMic: "停止收音",
        micHint: "连接后，允许使用手机麦克风即可开始。", micReady: "点按开始后，手机才会收音。",
        micLive: "正在使用手机麦克风。", mirror: "实时字幕", empty: "开始收音后，说话内容会在这里显示。",
        pairedOk: "配对成功，正在连接。", pairFail: "连接失败。", invalid: "请输入六位配对码。",
        denied: "麦克风未获授权。请在浏览器的网站设置中允许使用麦克风后重试。",
        insecure: "此 HTTP 页面可配对和阅读字幕。手机收音需要通过配对电脑的可信 HTTPS 地址打开本页。",
        unsupported: "当前浏览器不支持收音。可继续配对和阅读字幕，或在支持麦克风的浏览器中打开同一地址。", micErr: "麦克风暂不可用，请检查设备后重试。"
      },
      en: {
        title: "Phone microphone", langBtn: "中文", unpaired: "Awaiting pairing", disconnected: "Disconnected", paired: "Paired", connecting: "Connecting", pairing: "Pairing",
        retry: "Reconnect", change: "Change pairing", cancelChange: "Cancel change", connectedHint: "Connected to your paired speech engine.", disconnectedHint: "Connection lost. Reconnect or enter a new headset pairing code.",
        pairBtn: "Connect", nameLabel: "Speaker name", codeLabel: "Headset pairing code", namePh: "Optional", codePh: "6 digits",
        pairHint: "Scan the code on your headset or enter its pairing code.", startMic: "Start microphone", stopMic: "Stop microphone",
        micHint: "Connect to your headset to use this microphone.", micReady: "Your microphone starts when you tap the button.",
        micLive: "Using this phone’s microphone.", mirror: "Live captions", empty: "Speech will appear here after you start the microphone.",
        pairedOk: "Paired. Connecting to the headset.", pairFail: "Connection failed.", invalid: "Enter a six-digit pairing code.",
        denied: "Microphone access was denied. Allow microphone access in this site’s browser settings, then try again.",
        insecure: "You can pair and read captions over HTTP. To use this phone’s microphone, open the paired computer’s trusted HTTPS address.",
        unsupported: "This browser cannot capture audio. You can still pair and read captions, or open this address in a browser that supports microphones.", micErr: "Microphone unavailable. Check the device and try again."
      }
    };

    let lang = (navigator.language || "zh").toLowerCase().startsWith("en") ? "en" : "zh";
    let bearerToken = sessionStorage.getItem("hv_companion_token") || "";
    let ws = null;
    let connection = bearerToken ? "connecting" : "unpaired";
    let editingPair = false;
    let pairingError = "";
    let pairAttempt = 0;
    let audioCtx = null;
    let mediaStream = null;
    let processor = null;
    let recording = false;
    let micRequest = 0;
    let micBusy = false;
    let micError = "";
    const segments = new Map();

    const $ = (id) => document.getElementById(id);

    function applyI18n() {
      const t = STR[lang];
      document.documentElement.lang = lang === "zh" ? "zh-CN" : "en";
      document.title = t.title + " · HoloVoice XR";
      $("title").textContent = t.title;
      $("nameLabel").textContent = t.nameLabel;
      $("codeLabel").textContent = t.codeLabel;
      $("emptyCaption").textContent = t.empty;
      $("langToggle").textContent = t.langBtn;
      $("pairBtn").textContent = t.pairBtn;
      $("speakerName").placeholder = t.namePh;
      $("pairCode").placeholder = t.codePh;
      $("mirrorLabel").textContent = t.mirror;
      renderConnection();
    }

    $("langToggle").onclick = () => {
      lang = lang === "zh" ? "en" : "zh";
      applyI18n();
    };

    function renderConnection() {
      const t = STR[lang];
      const connected = connection === "paired";
      $("statusPill").textContent = t[connection];
      $("statusPill").className = connected ? "pill live" : "pill";
      $("pairForm").hidden = !!bearerToken && !editingPair && connection !== "disconnected";
      $("retryBtn").hidden = !bearerToken || connection !== "disconnected";
      $("retryBtn").textContent = t.retry;
      $("changeBtn").hidden = !connected;
      $("changeBtn").textContent = editingPair ? t.cancelChange : t.change;
      $("pairHint").textContent = pairingError ? t[pairingError] : editingPair ? t.pairHint :
        connected ? t.connectedHint : connection === "disconnected" ? t.disconnectedHint : t.pairHint;
      $("pairBtn").disabled = connection === "pairing";
      updateMic();
    }

    function microphoneBlock() {
      if (!window.isSecureContext) return "insecure";
      if (!navigator.mediaDevices || typeof navigator.mediaDevices.getUserMedia !== "function") return "unsupported";
      return "";
    }

    function updateMic() {
      const t = STR[lang];
      const block = microphoneBlock();
      const connected = bearerToken && !editingPair && connection === "paired" && ws && ws.readyState === WebSocket.OPEN;
      $("micBtn").disabled = micBusy || (!recording && (!!block || !connected));
      $("micBtn").className = recording ? "recording" : "mic-idle";
      $("micBtn").textContent = recording ? t.stopMic : t.startMic;
      $("micBtn").setAttribute("aria-pressed", String(recording));
      const hint = block || micError;
      $("micHint").textContent = hint ? t[hint] : recording ? t.micLive : connected ? t.micReady : t.micHint;
    }

    function renderCaptions() {
      const box = $("captions");
      const list = Array.from(segments.values()).slice(-20).reverse();
      box.replaceChildren();
      $("emptyCaption").hidden = list.length > 0;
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
      const attempt = ++pairAttempt;
      pairingError = "";
      connection = "pairing";
      stopMic();
      renderConnection();
      try {
        const res = await fetch("/api/v1/pair/claim", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ code })
        });
        const data = await res.json();
        if (!res.ok || !data.bearer_token) {
          throw new Error(data.error || ("HTTP " + res.status));
        }
        if (attempt !== pairAttempt) return;
        bearerToken = data.bearer_token;
        sessionStorage.setItem("hv_companion_token", bearerToken);
        segments.clear();
        renderCaptions();
        editingPair = false;
        $("pairCode").value = "";
        connectWS();
      } catch (_) {
        if (attempt !== pairAttempt) return;
        connection = ws && ws.readyState === WebSocket.OPEN && bearerToken ? "paired" : bearerToken ? "disconnected" : "unpaired";
        pairingError = "pairFail";
        renderConnection();
      }
    }

    function connectWS() {
      if (!bearerToken) return;
      connection = "connecting";
      micError = "";
      pairingError = "";
      stopMic();
      renderConnection();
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
      const socket = ws;
      socket.binaryType = "arraybuffer";
      socket.onopen = () => {
        if (ws !== socket) return;
        connection = "paired";
        renderConnection();
      };
      socket.onclose = socket.onerror = () => {
        if (ws !== socket) return;
        connection = "disconnected";
        editingPair = false;
        micError = "";
        stopMic();
        renderConnection();
      };
      socket.onmessage = (ev) => {
        if (ws !== socket) return;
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

    function stopMic() {
      micRequest++;
      micBusy = false;
      recording = false;
      if (mediaStream) { mediaStream.getTracks().forEach((track) => track.stop()); mediaStream = null; }
      if (processor) { processor.disconnect(); processor = null; }
      if (audioCtx) { audioCtx.close().catch(() => {}); audioCtx = null; }
      $("meter").style.width = "0%";
      updateMic();
    }

    async function toggleMic() {
      if (recording) { stopMic(); return; }
      if (micBusy || editingPair || !bearerToken || connection !== "paired" || !ws || ws.readyState !== WebSocket.OPEN) return;
      if (microphoneBlock()) { updateMic(); return; }
      const request = ++micRequest;
      micBusy = true;
      micError = "";
      updateMic();
      try {
        const stream = await navigator.mediaDevices.getUserMedia({
          audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true, channelCount: 1 }
        });
        if (request !== micRequest) { stream.getTracks().forEach((track) => track.stop()); return; }
        mediaStream = stream;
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
        micBusy = false;
        updateMic();
      } catch (err) {
        if (request !== micRequest) return;
        micError = err && err.name === "NotAllowedError" ? "denied" : "micErr";
        stopMic();
      }
    }

    $("pairForm").onsubmit = async (event) => {
      event.preventDefault();
      const code = $("pairCode").value.trim();
      if (!/^\d{6}$/.test(code)) {
        pairingError = "invalid";
        renderConnection();
        return;
      }
      await claimCode(code);
    };
    $("retryBtn").onclick = connectWS;
    $("changeBtn").onclick = () => {
      editingPair = !editingPair;
      pairingError = "";
      stopMic();
      renderConnection();
      if (editingPair) $("pairCode").focus();
    };
    window.addEventListener("pagehide", stopMic);
    $("micBtn").onclick = toggleMic;

    applyI18n();
    const qs = new URLSearchParams(location.search);
    const urlCode = qs.get("code");
    const urlName = qs.get("speaker_name") || qs.get("name");
    if (urlName) $("speakerName").value = urlName;
    if (urlCode !== null) {
      const cleanUrl = new URL(location.href);
      cleanUrl.searchParams.delete("code");
      history.replaceState(null, "", cleanUrl);
      $("pairCode").value = urlCode;
    }
    if (urlCode && /^\d{6}$/.test(urlCode)) {
      claimCode(urlCode);
    } else if (bearerToken) {
      connectWS();
    } else if (urlCode !== null) {
      pairingError = "invalid";
      renderConnection();
    }
  </script>
</body>
</html>
`
