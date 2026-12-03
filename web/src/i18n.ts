import type { AnchoringMode, ComputeTier, ProviderId } from './types/holovoice'

export type Locale = 'zh-CN' | 'en'

export interface Translations {
  appName: string
  navSpatial: string
  navGalgame: string
  navFeishu: string
  navSettings: string
  expandRail: string
  collapseRail: string
  bilingualOn: string
  bilingualOff: string
  micStart: string
  micLive: string
  reconnect: string
  connecting: string
  connected: string
  offline: string
  reconnecting: string
  langToggle: string
  computeTier: Record<ComputeTier, string>
  providerShort: Record<ProviderId, string>
  anchoringModes: Record<AnchoringMode, string>
  setupTitle: string
  setupSubtitle: string
  setupStep1Title: string
  setupStep1Cmd: string
  setupStep2Title: string
  setupStep2Desc: string
  setupStep3Title: string
  setupStep3Desc: string
  setupConnectNow: string
  setupOpenSettings: string
  listeningTitle: string
  listeningSubtitle: string
  pinHere: string
  pinned: string
  unpin: string
  rememberVoice: string
  renamePlaceholder: string
  save: string
  cancel: string
  radialSeatTitle: string
  radialSeatHint: string
  seatLabels: Record<string, string>
  selfName: string
  selfDockRole: string
  selfEnrolled: string
  selfNotEnrolled: string
  selfWaiting: string
  streaming: string
  locked: string
  dragToPin: string
  galgameTitle: string
  galgameWaiting: string
  galgamePinQuote: string
  galgameQuoted: string
  galgameBacklog: string
  galgameCloseBacklog: string
  galgameEmptyBacklog: string
  feishuTitle: string
  feishuTurns: string
  feishuDetach: string
  feishuSearchPlaceholder: string
  feishuFilterAll: string
  feishuFilterSelf: string
  feishuFilterOthers: string
  feishuHideTranscript: string
  feishuEmpty: string
  exportSrt: string
  exportVtt: string
  exportMd: string
  modalTitle: string
  modalSubtitle: string
  modalClose: string
  modalDaemonUrl: string
  modalPairingToken: string
  modalPairingPlaceholder: string
  modalTest: string
  modalChecking: string
  modalAudioMic: string
  modalStopMic: string
  modalEnrollStart: string
  modalEnrollCancel: string
  modalEnrollHint: string
  modalResetVoice: string
  modalSaveApply: string
  modalStatusConnected: string
  modalStatusOffline: string
  micErrorPrefix: string
  micErrors: {
    NO_MEDIA_DEVICES: string
    PERMISSION_DENIED: string
    NO_AUDIO_WORKLET: string
    INSUFFICIENT_SPEECH: string
    UNKNOWN: string
  }
  controlsAria: string
  anchoringModeAria: string
  filterRoleAria: string
  filterSpeakerAria: string
  micLevelAria: string
  speakerCardAriaSuffix: string
}

export const TRANSLATIONS: Record<Locale, Translations> = {
  'zh-CN': {
    appName: 'HoloVoice XR',
    navSpatial: '空间字幕',
    navGalgame: '剧情视图',
    navFeishu: '会议纪要',
    navSettings: '引擎设置',
    expandRail: '展开导航栏',
    collapseRail: '收起导航栏',
    bilingualOn: '双语实时',
    bilingualOff: '仅原文',
    micStart: '开启收音',
    micLive: '收音中',
    reconnect: '重连引擎',
    connecting: '连接中…',
    connected: '已连接',
    offline: '未连接',
    reconnecting: '重连中…',
    langToggle: 'EN',
    computeTier: {
      on_device: '离线端侧',
      mac_lan: 'Mac 算力',
      phone_companion: '手机伴侣',
      cloud_realtime: '云端实时',
    },
    providerShort: {
      local: 'sherpa-onnx',
      openai: 'OpenAI RT',
      doubao: '豆包 v3',
      deepgram: 'Deepgram',
    },
    anchoringModes: {
      face_stage: '人脸追踪',
      gaze_pin: '注视钉选',
      radial_seat: '径向座次',
      peripheral_hud: '底部跟随',
    },
    setupTitle: '连接 HoloVoice 实时语音引擎',
    setupSubtitle:
      '本端不显示虚构演示字幕。请连接 Mac/本机 holovoice-daemon（默认 :9488）或佩戴 PICO Space Pro 使用端侧离线模型。',
    setupStep1Title: '1. 启动本机或 Mac 语音引擎',
    setupStep1Cmd: './engine/holovoice-daemon --provider local --addr 127.0.0.1:9488',
    setupStep2Title: '2. 允许浏览器麦克风或连接头显隧道',
    setupStep2Desc: '在下方开启真实 AudioWorklet 16kHz 收音，或通过无线 ADB 隧道接入 PICO Space Pro。',
    setupStep3Title: '3. 声纹识别与多模式 3D 锚定',
    setupStep3Desc: '说话人实时出现在空间卡片中，支持一键「记住声音」命名、注视钉选与圆桌 10/12/2 点位分配。',
    setupConnectNow: '立即连接 :9488',
    setupOpenSettings: '配置引擎与令牌',
    listeningTitle: '引擎已就绪，正在等待真实人声',
    listeningSubtitle: '点击底部「开启收音」或直接对着麦克风说话，字幕将实时附着在说话人下方。',
    pinHere: '钉在此处',
    pinned: '已钉住',
    unpin: '取消钉住',
    rememberVoice: '记住声音',
    renamePlaceholder: '输入姓名（如 张三）',
    save: '保存',
    cancel: '取消',
    radialSeatTitle: '径向座次快速分配',
    radialSeatHint: '无摄像头或共享空间下，点选说话人并分配 9/10/12/2/3 点钟方向：',
    seatLabels: {
      '9': '9点 · 左远',
      '10': '10点 · 左前',
      '12': '12点 · 正前',
      '2': '2点 · 右前',
      '3': '3点 · 右远',
    },
    selfName: '我',
    selfDockRole: '佩戴者 · 底部停靠',
    selfEnrolled: '声纹已录入',
    selfNotEnrolled: '未录入声纹',
    selfWaiting: '你自己的发言会柔和停靠在底部边缘，不遮挡对面说话人的空间字幕。',
    streaming: '实时识别中…',
    locked: '已定稿',
    dragToPin: '拖动卡片即可锁定位置',
    galgameTitle: '沉浸式双语字幕',
    galgameWaiting: '等待房间内真实语音输入，实时双语对话将在此呈现。',
    galgamePinQuote: '收藏金句',
    galgameQuoted: '已收藏',
    galgameBacklog: '历史回看',
    galgameCloseBacklog: '收起回看',
    galgameEmptyBacklog: '暂无已定稿的对话记录。',
    feishuTitle: '实时会议纪要',
    feishuTurns: '条发言',
    feishuDetach: '独立窗口',
    feishuSearchPlaceholder: '搜索原文、译文或说话人…',
    feishuFilterAll: '全部',
    feishuFilterSelf: '仅自己',
    feishuFilterOthers: '仅他人',
    feishuHideTranscript: '收起纪要',
    feishuEmpty: '暂无匹配的实时转录记录。',
    exportSrt: '导出 SRT',
    exportVtt: '导出 VTT',
    exportMd: '导出 Markdown',
    modalTitle: '语音识别引擎与声纹设置',
    modalSubtitle: '云端 API Key 仅由本地 holovoice-daemon 环境变量读取，浏览器不保存密钥。',
    modalClose: '关闭',
    modalDaemonUrl: 'holovoice-daemon 地址',
    modalPairingToken: '配对令牌（可选 Bearer Token）',
    modalPairingPlaceholder: '如引擎启用鉴权请粘贴令牌',
    modalTest: '检测连接',
    modalChecking: '检测中…',
    modalAudioMic: '开启真实麦克风',
    modalStopMic: '停止收音',
    modalEnrollStart: '3 秒录入我的声纹',
    modalEnrollCancel: '取消录入',
    modalEnrollHint: '请使用真实麦克风清晰朗读 3 秒，用于区分你与对面说话人。',
    modalResetVoice: '清除声纹',
    modalSaveApply: '保存并连接',
    modalStatusConnected: '已连接',
    modalStatusOffline: '未连接',
    micErrorPrefix: '麦克风不可用：',
    micErrors: {
      NO_MEDIA_DEVICES: '当前环境不支持浏览器麦克风接口。',
      PERMISSION_DENIED: '未授予麦克风权限，请在浏览器设置中允许麦克风访问。',
      NO_AUDIO_WORKLET: '当前浏览器不支持 AudioWorklet 16kHz 低延迟采音。',
      INSUFFICIENT_SPEECH: '未检测到足够有效人声，请对着麦克风清晰朗读至少 3 秒。',
      UNKNOWN: '无法开启麦克风，请检查音频设备与权限。',
    },
    controlsAria: '实时字幕快捷控制栏',
    anchoringModeAria: '空间锚定模式',
    filterRoleAria: '按说话人角色筛选',
    filterSpeakerAria: '按具体说话人筛选',
    micLevelAria: '麦克风实时音量',
    speakerCardAriaSuffix: '空间字幕卡片',
  },
  en: {
    appName: 'HoloVoice XR',
    navSpatial: 'Spatial MR',
    navGalgame: 'Dialogue',
    navFeishu: 'Transcript',
    navSettings: 'Engine',
    expandRail: 'Expand navigation rail',
    collapseRail: 'Collapse navigation rail',
    bilingualOn: 'Bilingual',
    bilingualOff: 'Original',
    micStart: 'Start Mic',
    micLive: 'Mic Live',
    reconnect: 'Reconnect',
    connecting: 'Connecting…',
    connected: 'Connected',
    offline: 'Offline',
    reconnecting: 'Reconnecting…',
    langToggle: '中文',
    computeTier: {
      on_device: 'On-Device',
      mac_lan: 'Mac LAN',
      phone_companion: 'Phone Mic',
      cloud_realtime: 'Cloud RT',
    },
    providerShort: {
      local: 'sherpa-onnx',
      openai: 'OpenAI RT',
      doubao: 'Doubao v3',
      deepgram: 'Deepgram',
    },
    anchoringModes: {
      face_stage: 'Face Track',
      gaze_pin: 'Gaze Pin',
      radial_seat: 'Seat Map',
      peripheral_hud: 'Follow HUD',
    },
    setupTitle: 'Connect to HoloVoice Live Speech Engine',
    setupSubtitle:
      'No fabricated demo subtitles are shown. Connect to your local/Mac holovoice-daemon (:9488) or run on-device offline ASR on PICO Space Pro.',
    setupStep1Title: '1. Start local or Mac speech daemon',
    setupStep1Cmd: './engine/holovoice-daemon --provider local --addr 127.0.0.1:9488',
    setupStep2Title: '2. Grant real microphone or pair headset tunnel',
    setupStep2Desc: 'Enable live 16kHz AudioWorklet capture below or stream from PICO Space Pro.',
    setupStep3Title: '3. Diarization & Multi-Mode 3D Anchoring',
    setupStep3Desc: 'Live speakers appear automatically with 1-click voice naming, Gaze-Pin, and 10/12/2 o’clock Seat Map.',
    setupConnectNow: 'Connect :9488 Now',
    setupOpenSettings: 'Configure Engine & Token',
    listeningTitle: 'Engine Connected — Listening for Live Speech',
    listeningSubtitle: 'Start microphone capture or speak naturally; bilingual captions anchor beneath each speaker.',
    pinHere: 'Pin Here',
    pinned: 'Pinned',
    unpin: 'Unpin',
    rememberVoice: 'Remember Voice',
    renamePlaceholder: 'Enter name (e.g. Alex)',
    save: 'Save',
    cancel: 'Cancel',
    radialSeatTitle: 'Radial Seat Map Assignment',
    radialSeatHint: 'When camera tracking is off, place each active speaker at 9 / 10 / 12 / 2 / 3 o’clock:',
    seatLabels: {
      '9': '9:00 · Far Left',
      '10': '10:00 · Front Left',
      '12': '12:00 · Center',
      '2': '2:00 · Front Right',
      '3': '3:00 · Far Right',
    },
    selfName: 'Me',
    selfDockRole: 'Wearer · Peripheral Dock',
    selfEnrolled: 'Voiceprint Enrolled',
    selfNotEnrolled: 'Not Enrolled',
    selfWaiting: 'Your own voice stays calmly docked at the lower edge so interlocutor captions stay clear.',
    streaming: 'Streaming…',
    locked: 'Final',
    dragToPin: 'Drag card to pin in space',
    galgameTitle: 'Bilingual Dialogue HUD',
    galgameWaiting: 'Listening for live room speech — real-time bilingual dialogue will flow here.',
    galgamePinQuote: 'Pin Quote',
    galgameQuoted: 'Pinned',
    galgameBacklog: 'History Backlog',
    galgameCloseBacklog: 'Hide Backlog',
    galgameEmptyBacklog: 'No finalized dialogue lines recorded yet.',
    feishuTitle: 'Live Transcript',
    feishuTurns: 'turns',
    feishuDetach: 'Detach Window',
    feishuSearchPlaceholder: 'Search original text, translation, or speaker…',
    feishuFilterAll: 'All',
    feishuFilterSelf: 'Self',
    feishuFilterOthers: 'Others',
    feishuHideTranscript: 'Hide Transcript',
    feishuEmpty: 'No transcript segments match your current filter.',
    exportSrt: 'Export SRT',
    exportVtt: 'Export VTT',
    exportMd: 'Export Markdown',
    modalTitle: 'ASR Engine & Voiceprint Settings',
    modalSubtitle: 'Cloud API keys stay exclusively in local holovoice-daemon environment variables.',
    modalClose: 'Close',
    modalDaemonUrl: 'holovoice-daemon URL',
    modalPairingToken: 'Pairing Token (optional Bearer)',
    modalPairingPlaceholder: 'Paste Bearer token if daemon auth is enabled',
    modalTest: 'Test',
    modalChecking: 'Checking…',
    modalAudioMic: 'Start Real Mic',
    modalStopMic: 'Stop Mic',
    modalEnrollStart: 'Enroll My Voice (3s)',
    modalEnrollCancel: 'Cancel',
    modalEnrollHint: 'Speak naturally into a real microphone for 3 seconds to build your CAM++ voiceprint.',
    modalResetVoice: 'Reset Voiceprint',
    modalSaveApply: 'Save & Connect',
    modalStatusConnected: 'Connected',
    modalStatusOffline: 'Disconnected',
    micErrorPrefix: 'Microphone unavailable: ',
    micErrors: {
      NO_MEDIA_DEVICES: 'Browser microphone API is unavailable in this environment.',
      PERMISSION_DENIED: 'Microphone permission denied. Please grant mic access in browser settings.',
      NO_AUDIO_WORKLET: 'AudioWorklet is required for low-latency 16kHz PCM16 capture.',
      INSUFFICIENT_SPEECH: 'Not enough live speech detected. Speak clearly for 3 seconds and retry.',
      UNKNOWN: 'Unable to start microphone capture. Check audio device permissions.',
    },
    controlsAria: 'Live Captions Controls',
    anchoringModeAria: 'Spatial Anchoring Mode',
    filterRoleAria: 'Filter by speaker role',
    filterSpeakerAria: 'Filter by speaker',
    micLevelAria: 'Microphone input level',
    speakerCardAriaSuffix: 'spatial subtitle card',
  },
}
