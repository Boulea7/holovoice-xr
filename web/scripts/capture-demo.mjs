#!/usr/bin/env node
import { spawn } from 'node:child_process'
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { chromium } from 'playwright'

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const WEB_ROOT = path.resolve(__dirname, '..')

function parseArgs(argv) {
  let outDir = process.env.CAPTURE_OUT_DIR || path.join(os.tmpdir(), 'holovoice-xr-capture')
  let port = Number(process.env.CAPTURE_PORT || 4176)
  for (let i = 0; i < argv.length; i += 1) {
    if (argv[i] === '--out-dir' && argv[i + 1]) {
      outDir = path.resolve(argv[i + 1])
      i += 1
    } else if (argv[i] === '--port' && argv[i + 1]) {
      port = Number(argv[i + 1])
      i += 1
    }
  }
  return { outDir, port }
}

function findCachedChromiumExecutable() {
  const candidates = []
  const roots = [
    path.join(os.homedir(), 'Library', 'Caches', 'ms-playwright'),
    path.join(os.homedir(), '.cache', 'ms-playwright'),
  ]

  for (const root of roots) {
    if (!fs.existsSync(root)) continue
    const entries = fs.readdirSync(root).sort().reverse()
    for (const entry of entries) {
      if (entry.startsWith('chromium-')) {
        const macPath = path.join(
          root,
          entry,
          'chrome-mac-arm64',
          'Google Chrome for Testing.app',
          'Contents',
          'MacOS',
          'Google Chrome for Testing',
        )
        const macX64 = path.join(
          root,
          entry,
          'chrome-mac',
          'Google Chrome for Testing.app',
          'Contents',
          'MacOS',
          'Google Chrome for Testing',
        )
        const linuxPath = path.join(root, entry, 'chrome-linux', 'chrome')
        candidates.push(macPath, macX64, linuxPath)
      }
    }
  }

  for (const bin of candidates) {
    if (fs.existsSync(bin)) return bin
  }
  return undefined
}

async function waitForServer(url, timeoutMs = 15000) {
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    try {
      const res = await fetch(url)
      if (res.ok) return
    } catch {
      // Wait for preview server
    }
    await new Promise((r) => setTimeout(r, 200))
  }
  throw new Error(`Timed out waiting for preview server at ${url}`)
}

async function main() {
  const { outDir, port } = parseArgs(process.argv.slice(2))
  fs.mkdirSync(outDir, { recursive: true })

  const baseUrl = `http://127.0.0.1:${port}`
  const previewProc = spawn(
    'npx',
    ['vite', 'preview', '--host', '127.0.0.1', '--port', String(port), '--strictPort'],
    {
      cwd: WEB_ROOT,
      stdio: ['ignore', 'pipe', 'pipe'],
    },
  )

  const serverLogs = []
  previewProc.stdout.on('data', (d) => serverLogs.push(d.toString()))
  previewProc.stderr.on('data', (d) => serverLogs.push(d.toString()))

  const consoleErrors = []
  const pageErrors = []

  let browser
  try {
    await waitForServer(baseUrl)

    const defaultExec = chromium.executablePath()
    const executablePath =
      defaultExec && fs.existsSync(defaultExec)
        ? defaultExec
        : findCachedChromiumExecutable()

    browser = await chromium.launch({
      headless: true,
      executablePath,
    })

    const videoTempDir = path.join(outDir, '.video-tmp')
    fs.mkdirSync(videoTempDir, { recursive: true })

    const context = await browser.newContext({
      viewport: { width: 1440, height: 860 },
      deviceScaleFactor: 2,
      recordVideo: {
        dir: videoTempDir,
        size: { width: 1280, height: 760 },
      },
    })

    const page = await context.newPage()
    page.on('console', (msg) => {
      if (msg.type() === 'error') {
        consoleErrors.push(msg.text())
      }
    })
    page.on('pageerror', (err) => {
      pageErrors.push(err.message)
    })

    await page.goto(baseUrl, { waitUntil: 'networkidle' })
    await page.waitForSelector('[data-testid="spatial-stage"]')
    await page.waitForTimeout(850)

    // Verify zero autoFocus & >=60px hit targets on rail and ornament controls
    const ergonomics = await page.evaluate(() => {
      const autofocusCount = document.querySelectorAll('[autofocus]').length
      const controls = Array.from(
        document.querySelectorAll('.hv-rail-btn, .hv-pill-btn, .hv-compass-btn'),
      )
      const minDimension = controls.reduce((min, el) => {
        const rect = el.getBoundingClientRect()
        return Math.min(min, Math.round(rect.width), Math.round(rect.height))
      }, 999)
      return { autofocusCount, minDimension, controlCount: controls.length }
    })

    if (ergonomics.autofocusCount > 0) {
      throw new Error(`Found ${ergonomics.autofocusCount} forbidden autoFocus elements`)
    }
    if (ergonomics.minDimension < 60) {
      throw new Error(`Spatial hit target below 60px: ${ergonomics.minDimension}px`)
    }

    // 1. Spatial Per-Speaker MR Mode screenshot (Alice + Kenji + docked Me + off-FOV Mina chip)
    const shot1 = path.join(outDir, '01-spatial-mr-stage.png')
    await page.screenshot({ path: shot1 })

    // Interact: click Mina's off-FOV chip to pan her into view, then recenter
    const minaChip = page.locator('[data-testid="off-fov-chip-mina"]')
    if (await minaChip.isVisible()) {
      await minaChip.click()
      await page.waitForSelector('[data-testid="speaker-card-mina"]')
      await page.waitForTimeout(650)
    }

    // 2. Galgame Visual-Novel MR Mode + Backlog
    await page.click('[data-testid="rail-mode-galgame"]')
    await page.waitForSelector('[data-testid="galgame-dialogue-box"]')
    await page.waitForTimeout(600)
    await page.click('[data-testid="galgame-backlog-toggle"]')
    await page.waitForSelector('[data-testid="galgame-backlog-panel"]')
    await page.waitForTimeout(500)
    const shot2 = path.join(outDir, '02-galgame-vn-mode.png')
    await page.screenshot({ path: shot2 })
    await page.click('[data-testid="galgame-backlog-toggle"]')
    await page.waitForTimeout(250)

    // 3. Feishu Calm Live-Captions & Transcript Drawer + Rename + Filter
    await page.click('[data-testid="rail-mode-feishu"]')
    await page.waitForSelector('[data-testid="feishu-transcript-drawer"]')
    await page.waitForTimeout(450)
    await page.locator('[data-testid="rename-speaker-alice"]').first().click()
    await page.fill('[data-testid="rename-speaker-input"]', 'Alice Lin')
    await page.click('[data-testid="rename-speaker-save"]')
    await page.waitForTimeout(450)
    const shot3 = path.join(outDir, '03-feishu-transcript-drawer.png')
    await page.screenshot({ path: shot3 })

    // 4. Provider & 3s Voiceprint Switcher Modal (full CE-011 lifecycle)
    await page.click('[data-testid="ornament-provider-btn"]')
    await page.waitForSelector('[data-testid="provider-modal"]')
    await page.click('[data-testid="provider-option-openai"]')
    await page.waitForTimeout(300)
    await page.click('[data-testid="enroll-voice-btn"]')
    await page.waitForTimeout(3300)
    const shot4 = path.join(outDir, '04-provider-voiceprint-modal.png')
    await page.screenshot({ path: shot4 })
    await page.click('[data-testid="provider-option-demo"]')
    await page.click('[data-testid="provider-modal-save"]')
    await page.waitForTimeout(400)

    // Finalize video
    const video = page.video()
    await context.close()
    let videoPath = null
    if (video) {
      const recordedPath = await video.path()
      videoPath = path.join(outDir, 'holovoice-xr-demo.webm')
      fs.copyFileSync(recordedPath, videoPath)
      fs.unlinkSync(recordedPath)
    }
    try {
      fs.rmdirSync(videoTempDir)
    } catch {
      // Non-fatal if directory already removed
    }

    if (consoleErrors.length > 0 || pageErrors.length > 0) {
      throw new Error(
        `Runtime errors detected: consoleErrors=${JSON.stringify(consoleErrors)} pageErrors=${JSON.stringify(pageErrors)}`,
      )
    }

    const summary = {
      ok: true,
      consoleErrors: consoleErrors.length,
      pageErrors: pageErrors.length,
      ergonomics,
      screenshots: [shot1, shot2, shot3, shot4],
      video: videoPath,
    }
    console.log(JSON.stringify(summary, null, 2))
  } finally {
    if (browser) await browser.close()
    previewProc.kill('SIGTERM')
  }
}

main().catch((err) => {
  console.error('[capture-demo] FAILED:', err)
  process.exit(1)
})
