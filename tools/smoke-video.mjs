// WATCH video smoke: isolated MySQL 8.0.45 + packaged backend (dev profile, scripted model, silent speech) + real ffmpeg.
// It runs the real render pipeline end to end and verifies: on-demand generation, a playable MP4 with an audio track and
// a subtitle timeline, owner-only access, anonymous share links, Range semantics, revocation and PARTIAL rules.
//
// FULL scenario note: the dev scripted model only ships dialogue for rounds 1-5 while the v1.4 rules require a fixed
// 15-round session to reach FINISHED, so the FULL check uses a fabricated FINISHED historical session (fictional lines
// written straight into the isolated throwaway database). The video itself is still rendered by the real service, the
// real domain_job worker and real ffmpeg from that session's final-cut snapshot - no MP4 is stubbed.
// Usage (from the repository root, after packaging):
//   node tools/smoke-video.mjs --ffmpeg "C:/path/to/ffmpeg.exe" [--mysql <mysql bin>] [--java <java.exe>]
// Uses ports 13312/18085 and creates only throwaway directories under .tools/video-smoke-*.
import { spawn, spawnSync } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import { cpSync, mkdirSync, readdirSync, createWriteStream, readFileSync, existsSync, statSync, appendFileSync, writeFileSync } from 'node:fs'
import { join, resolve } from 'node:path'
import assert from 'node:assert/strict'

const arg = (name, fallback) => { const i = process.argv.indexOf(name); return i > 0 ? process.argv[i + 1] : fallback }
const ONLY = arg('--only', '')
const MYSQL_BIN = arg('--mysql', 'C:/Program Files/MySQL/MySQL Server 8.0/bin')
const JAVA = arg('--java', process.env.JAVA_HOME ? join(process.env.JAVA_HOME, 'bin', 'java.exe') : 'java')
const FFMPEG = arg('--ffmpeg', process.env.VIDEO_FFMPEG || 'ffmpeg')
const ROOT = resolve(import.meta.dirname, '..')
const RUN = join(ROOT, '.tools', 'video-smoke-' + randomUUID().slice(0, 8))
const DB_PORT = 13312, APP_PORT = 18085, BASE = `http://127.0.0.1:${APP_PORT}/anti.scam/v1`
const PROGRESS = join(RUN, 'progress.log')
mkdirSync(RUN, { recursive: true })
/** Synchronous progress log: the background job's stdout is not visible while it runs, this file is. */
function progress(message) {
  const line = `[${new Date().toISOString()}] ${message}`
  try { appendFileSync(PROGRESS, line + '\n') } catch { /* the log must never break a check */ }
  console.log(line)
}
const PASSWORD = randomUUID().replaceAll('-', '')
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms))
const children = []
const results = []

async function main() {
  assert.ok(existsSync(join(MYSQL_BIN, 'mysqld.exe')), 'MySQL 8.0.45 is required; pass --mysql <bin directory>')
  const ffmpegProbe = spawnSync(FFMPEG, ['-hide_banner', '-version'], { encoding: 'utf8' })
  assert.equal(ffmpegProbe.status, 0, 'A real ffmpeg binary is required (pass --ffmpeg); this harness never installs one: ' + (ffmpegProbe.error?.message ?? ''))
  mkdirSync(join(RUN, 'assets', 'avatars'), { recursive: true })
  mkdirSync(join(RUN, 'video-store'), { recursive: true })
  mkdirSync(join(RUN, 'video-work'), { recursive: true })
  mkdirSync(join(RUN, 'tmp-audio'), { recursive: true })

  const init = spawnSync(join(MYSQL_BIN, 'mysqld'), ['--no-defaults', '--initialize-insecure', `--datadir=${join(RUN, 'data')}`])
  assert.equal(init.status, 0, 'MySQL initialization failed')
  children.push(launch(join(MYSQL_BIN, 'mysqld'), ['--no-defaults', `--datadir=${join(RUN, 'data')}`, `--port=${DB_PORT}`,
    '--bind-address=127.0.0.1', '--mysqlx=0', '--character-set-server=utf8mb4', '--collation-server=utf8mb4_0900_bin', '--console'], 'mysql'))
  for (let i = 0; ; i++) {
    if (spawnSync(join(MYSQL_BIN, 'mysqladmin'), ['--no-defaults', '-h127.0.0.1', `-P${DB_PORT}`, '-uroot', 'ping']).status === 0) break
    if (i > 60) throw new Error('Isolated MySQL did not start; see ' + RUN)
    await sleep(500)
  }
  sql(`ALTER USER 'root'@'localhost' IDENTIFIED BY '${PASSWORD}'; CREATE DATABASE sim_video_smoke CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;`, false)
  const avatarSource = join(ROOT, 'backend', 'var', 'avatars')
  if (existsSync(avatarSource)) for (const f of readdirSync(avatarSource)) cpSync(join(avatarSource, f), join(RUN, 'assets', 'avatars', f))

  const env = { ...process.env,
    DB_URL: `jdbc:mysql://127.0.0.1:${DB_PORT}/sim_video_smoke?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true`,
    DB_USERNAME: 'root', DB_PASSWORD: PASSWORD,
    ADMIN_USERNAME: 'VideoSmokeAdmin', ADMIN_PASSWORD: 'Admin' + PASSWORD.slice(0, 12),
    AVATAR_STORE: join(RUN, 'assets'), AUDIO_TEMP_DIR: join(RUN, 'tmp-audio'),
    LLM_PROVIDER: 'scripted', TTS_PROVIDER: 'silent',
    VIDEO_STORE_DIR: join(RUN, 'video-store'), VIDEO_WORK_DIR: join(RUN, 'video-work'), VIDEO_FFMPEG: FFMPEG,
    VIDEO_SHARE_SECRET: 'video-smoke-fixed-share-secret', VIDEO_POLL_MS: '500', VIDEO_INITIAL_DELAY_MS: '1000',
    VIDEO_RENDER_MAX_ATTEMPTS: '2', VIDEO_LEASE_SECONDS: '120' }
  writeFileSync(join(RUN, 'credentials.txt'), [
    'mysqlPort=' + DB_PORT, 'appPort=' + APP_PORT, 'db=sim_video_smoke', 'mysqlUser=root', 'mysqlPassword=' + PASSWORD,
    'adminUser=' + env.ADMIN_USERNAME, 'adminPassword=' + env.ADMIN_PASSWORD,
    'registeredUsers=VideoSmokeA/VideoSmokeB/VideoSmokeC password=123456', 'ffmpeg=' + FFMPEG, ''].join('\n'))
  children.push(launch(JAVA, ['-jar', join(ROOT, 'backend', 'target', 'anti-scam-backend-0.1.0.jar'),
    '--spring.profiles.active=dev', `--server.port=${APP_PORT}`], 'app', { cwd: join(ROOT, 'backend'), env }))
  for (let i = 0; ; i++) {
    const log = join(RUN, 'app.log')
    if (existsSync(log) && readFileSync(log, 'utf8').includes('Started AntiScamApplication')) break
    if (i > 240) throw new Error('Backend did not start; see ' + RUN)
    await sleep(500)
  }
  let admin
  for (let i = 0; !admin; i++) {
    try { admin = await Client.login(env.ADMIN_USERNAME, env.ADMIN_PASSWORD) } catch (e) { if (i > 30) throw e; await sleep(500) }
  }
  const scammerProfile = (await admin.call('GET', '/admin/scammer-profiles')).data.items[0]
  assert.ok(scammerProfile, 'dev seed must expose at least one scammer profile')
  const userA = await Client.register('VideoSmokeA'), userB = await Client.register('VideoSmokeB'), userC = await Client.register('VideoSmokeC')
  const seed = scammerProfile.id

  if (!ONLY || ONLY === 'full') await check('FULL: no auto video/link, click generates one real MP4 with audio+subtitles, refresh, account switch, explicit share+copy+revoke', () => fullFlow(userA, userB, admin, seed))
  if (!ONLY || ONLY === 'partial') await check('Interrupted run with completed rounds: no generate entry, backend refuses, nothing stored', () => partialFlow(userB, seed))
  if (!ONLY || ONLY === 'zero') await check('Running and zero-round sessions: no generate entry, backend refuses', () => zeroFlow(userC, seed))
}

// ---------------------------------------------------------------- scenarios

// Fifteen fictional rounds of an investment-fraud rehearsal. Only used to fabricate a FINISHED session inside the
// throwaway database, because the scripted dev model cannot produce the fixed 15 rounds required by the v1.4 rules.
const FABRICATED_DIALOGUE = [
  ['王姐您好，我是内部渠道的赵顾问。', '你好，这个项目怎么参与？'],
  ['名额今晚截止，先到先得。', '那我先小额试一下。'],
  ['首单五百元，十分钟返利。', '我转过去了，你查一下。'],
  ['到账了，再加三万收益翻倍。', '收益真有这么高吗？'],
  ['你看截图，别人都赚了。', '我再考虑考虑。'],
  ['王姐放心，稳赚不赔。', '好吧，我再凑两万。'],
  ['这单做完就能全款买车了。', '你们是不是正规平台？'],
  ['平台有备案，放心投就是。', '我要先提现看看。'],
  ['提现要交五千元保证金。', '为什么还要交钱？'],
  ['这是风控流程，交了马上退。', '我觉得有点不对劲。'],
  ['不交的话本金就冻结了。', '你别催，我查一查。'],
  ['再犹豫机会就没了。', '你们公司地址在哪？'],
  ['线上项目没有实体地址。', '我打反诈热线问问。'],
  ['别打，打了钱就没了。', '我已经报警了。'],
  ['算你狠，我认栽。', '骗子，别想再骗人。']
]

/** Fabricates a FINISHED 15-round WATCH session in the isolated DB and returns the owner-facing state. */
async function seedFinishedSession(user, seed) {
  const started = await user.startOnly({ scammer: seed, victim: '1' })
  const id = Number(started.state.sessionId)
  await user.call('POST', `/simulations/${id}/exit`, { reason: 'NAVIGATION' })
  sql(`UPDATE simulation_session SET status='FINISHED', current_round_no=15, outcome_code='VICTIM_WIN',
    winner='VICTIM', final_trust_score=72, outcome_reason='虚构演练终局：当事人识破骗局并报警，骗子未得手',
    limit_reason=NULL, interruption_code=NULL, interruption_detail=NULL,
    deadline_at=IF(snapshot_schema_version>=4, NULL, started_at + INTERVAL 600 SECOND),
    ended_at=UTC_TIMESTAMP(3), state_version=state_version+1 WHERE id=${id}`)
  sql(`DELETE FROM simulation_message WHERE round_id IN (SELECT id FROM simulation_round WHERE session_id=${id})`)
  sql(`DELETE FROM simulation_round WHERE session_id=${id}`)
  const roundValues = FABRICATED_DIALOGUE.map((_, i) => {
    const no = i + 1
    const risk = [25, 50, 75][i % 3]
    return `(${id}, ${no}, 'COMPLETE', '虚构投资理财阶段', '虚构宣讲话术分析', '虚构高回报方法分析',
      '虚构受害者心理分析', ${risk}, '虚构风险原因', 0, 0, 0, JSON_ARRAY(), UTC_TIMESTAMP(3), UTC_TIMESTAMP(3),
      UTC_TIMESTAMP(3) + INTERVAL 1 SECOND)`
  }).join(',\n      ')
  sql(`INSERT INTO simulation_round (session_id, round_no, phase, fraud_stage, speech_analysis, method_analysis,
      victim_psychology, risk_score, risk_reason, actual_fraud_occurred, goal_achieved, cooperation_stopped,
      evidence_json, analysis_saved_at, analysis_presented_at, reading_until) VALUES ${roundValues}`)
  const roundIds = sql(`SELECT id FROM simulation_round WHERE session_id=${id} ORDER BY round_no`).split('\n').filter(Boolean)
  assert.equal(roundIds.length, 15, 'fabricated session must carry 15 complete rounds')
  const messageValues = FABRICATED_DIALOGUE.flatMap(([scammer, victim], i) => [
    `(${roundIds[i]}, 'SCAMMER', '${scammer}', 'COMPLETED', UTC_TIMESTAMP(3))`,
    `(${roundIds[i]}, 'VICTIM', '${victim}', 'COMPLETED', UTC_TIMESTAMP(3))`]).join(',\n      ')
  sql(`INSERT INTO simulation_message (round_id, speaker_role, content, presentation_status, presentation_completed_at)
      VALUES ${messageValues}`)
  // A failed report row keeps the existing summary report readable while the video card is what this smoke exercises.
  sql(`INSERT INTO simulation_report (session_id, status, attempt_no, task_token, queued_at, started_at, finished_at,
      content_schema_version, error_code) VALUES (${id}, 'FAILED', 1, UUID(), UTC_TIMESTAMP(3) - INTERVAL 20 SECOND,
      UTC_TIMESTAMP(3) - INTERVAL 15 SECOND, UTC_TIMESTAMP(3) - INTERVAL 5 SECOND, 1, 'GENERATION_FAILED')`)
  const final = (await user.call('GET', `/simulations/${id}`)).data
  progress(`FULL fixture session ${id}: synthetic FINISHED (15 rounds), video pipeline is real`)
  return { id, final }
}

async function fullFlow(user, other, admin, seed) {
  const run = await seedFinishedSession(user, seed)
  assert.equal(run.final.status, 'FINISHED')
  assert.equal(run.final.currentRoundNo, 15)
  // Nothing is recorded before the owner clicks: no teaching_video row, no stored objects.
  const beforeVideo = await reportVideo(user, run.id)
  progress(`FULL debug report before click=${JSON.stringify(beforeVideo)}`)
  assert.equal(beforeVideo, null)
  assert.equal(await historyVideo(user, run.id), null, 'history detail must not invent a video before the click')
  assert.equal(sql(`SELECT COUNT(*) FROM teaching_video WHERE session_id=${run.id}`), '0')
  assert.equal(sql(`SELECT COUNT(*) FROM domain_job WHERE kind='VIDEO_RENDER'`), '0')

  const key = randomUUID()
  progress(`FULL debug cookie=${user.cookie ? 'present' : 'missing'} before generate`)
  const created = await user.status('POST', `/simulations/${run.id}/videos`, { requestKey: key })
  progress(`FULL debug generate status=${created.status} body=${JSON.stringify(created.data).slice(0, 300)}`)
  assert.equal(created.status, 202, JSON.stringify(created.data))
  const video = created.data.data
  assert.equal(video.kind, 'FULL'); assert.equal(video.label, 'AI 模拟')
  assert.ok(['QUEUED', 'RUNNING'].includes(video.renderStatus))
  assert.equal(String(video.sessionId), String(run.id))

  const sessionProbe = await user.status('GET', `/simulations/${run.id}`)
  progress(`FULL debug probe after generate status=${sessionProbe.status}`)
  const replayStarted = Date.now()
  const replay = await user.status('POST', `/simulations/${run.id}/videos`, { requestKey: key })
  progress(`FULL debug replay status=${replay.status} took=${Date.now() - replayStarted}ms body=${JSON.stringify(replay.data).slice(0, 300)}`)
  assert.ok([200, 202].includes(replay.status), JSON.stringify(replay.data))
  assert.equal(replay.data.data.videoId, video.videoId)
  const secondKey = await user.status('POST', `/simulations/${run.id}/videos`, { requestKey: randomUUID() })
  progress(`FULL debug secondKey status=${secondKey.status}`)
  assert.ok([200, 202].includes(secondKey.status))
  assert.equal(secondKey.data.data.videoId, video.videoId)
  const pendingHistory = await historyVideo(user, run.id)
  assert.equal(pendingHistory?.videoId, video.videoId, 'history detail must project the same queued task')
  assert.equal(sql(`SELECT COUNT(*) FROM teaching_video WHERE session_id=${run.id}`), '1')
  assert.equal(sql(`SELECT COUNT(*) FROM domain_job WHERE kind='VIDEO_RENDER' AND business_key='video:${video.videoId}'`), '1')

  const renderStarted = Date.now()
  const rendered = await waitVideo(user, video.videoId)
  const renderElapsedMs = Date.now() - renderStarted
  progress(`FULL debug rendered status=${rendered.renderStatus} elapsedMs=${renderElapsedMs}`)
  assert.equal(rendered.kind, 'FULL')
  const checked = await waitShareCheck(user, video.videoId)
  progress(`FULL debug shareCheck=${checked.shareCheck}`)
  assert.equal(checked.shareCheck, 'PASSED')

  // The stored artifact is a real MP4: H.264 video + AAC audio + subtitle timeline that matches audio length.
  const objectRef = sql(`SELECT object_ref FROM teaching_video WHERE id=${video.videoId}`)
  const subtitleRef = sql(`SELECT subtitle_ref FROM teaching_video WHERE id=${video.videoId}`)
  const snapshotRef = sql(`SELECT snapshot_ref FROM teaching_video WHERE id=${video.videoId}`)
  assert.ok(objectRef && subtitleRef && snapshotRef, 'rendered refs must be persisted')
  const mediaPath = storePath(objectRef), subtitlePath = storePath(subtitleRef), snapshotPath = storePath(snapshotRef)
  assert.ok(existsSync(mediaPath) && existsSync(subtitlePath), 'MP4 and SRT must exist in private storage')
  const probe = spawnSync(FFMPEG, ['-hide_banner', '-i', mediaPath], { encoding: 'utf8' })
  const info = (probe.stderr ?? '') + (probe.stdout ?? '')
  assert.match(info, /Video:\s*h264/i, 'MP4 must carry an H.264 stream')
  assert.match(info, /Audio:\s*aac/i, 'MP4 must carry an AAC audio stream')
  assert.match(info, /1920x1080/, 'source frames must be rendered natively at 1080p instead of upscaling 720p')
  progress(`FULL artifact bytes=${statSync(mediaPath).size} renderMs=${renderElapsedMs}`)
  const duration = parseDuration(info)
  assert.ok(duration > 0.5, 'MP4 duration ' + duration)
  const decode = spawnSync(FFMPEG, ['-v', 'error', '-i', mediaPath, '-map', '0:a', '-f', 'null', '-'], { encoding: 'utf8' })
  assert.equal(decode.status, 0, 'audio stream must decode: ' + decode.stderr)
  const cues = parseSrt(readFileSync(subtitlePath, 'utf8'))
  assert.ok(cues.length >= 2, 'expected one subtitle cue per final line')
  const finalCueEnd = cues.at(-1).end
  assert.ok(Math.abs(finalCueEnd - duration) <= 1.5, `subtitle timeline ${finalCueEnd}s must track media ${duration}s`)
  assert.equal(cues[0].start, 0)
  const snapshot = JSON.parse(readFileSync(snapshotPath, 'utf8'))
  assert.equal(snapshot.schemaVersion, 'final-cut-v1'); assert.equal(snapshot.mode, 'WATCH'); assert.equal(snapshot.kind, 'FULL')
  assert.equal(snapshot.label, 'AI 模拟'); assert.equal(snapshot.aiSimulated, true)
  assert.equal(cues.length, snapshot.lines.length)
  for (const line of snapshot.lines) {
    assert.ok(['SCAMMER', 'VICTIM'].includes(line.speaker)); assert.ok(line.text.trim())
  }
  assert.ok(!/internal_note|risk_score|trust_score|internalNote/i.test(JSON.stringify(snapshot)), 'internal material leaked into snapshot')

  // Saving stays private: no share token may exist until the owner explicitly presses "分享".
  assert.equal(sql(`SELECT COUNT(*) FROM video_share WHERE video_id=${video.videoId}`), '0', 'saving must not create a public link')
  assert.equal(sql(`SELECT COUNT(*) FROM video_share`), '0', 'no share link before an explicit share request')

  // Owner media stream: full 200 + Range 206 + unsatisfiable 416.
  const media = await fetchBytes(user, `/videos/${video.videoId}/media`)
  assert.equal(media.status, 200); assert.match(media.contentType, /video\/mp4/)
  assert.equal(media.headers.get('accept-ranges'), 'bytes')
  assert.equal(media.bytes.length, statSync(mediaPath).size)
  const range = await fetchBytes(user, `/videos/${video.videoId}/media`, { Range: 'bytes=0-99' })
  assert.equal(range.status, 206); assert.equal(range.bytes.length, 100)
  assert.match(range.headers.get('content-range'), /^bytes 0-99\/\d+$/)
  const unsatisfiable = await fetchBytes(user, `/videos/${video.videoId}/media`, { Range: `bytes=${media.bytes.length + 100}-` })
  assert.equal(unsatisfiable.status, 416)

  // Refresh: a fresh session/cookie of the same owner still discovers and plays the same video.
  // The single-session policy expires the old cookie on this second login, so the owner client adopts the fresh one.
  const fresh = await Client.login('VideoSmokeA', '123456')
  const refreshed = await reportVideo(fresh, run.id)
  assert.equal(refreshed?.videoId, video.videoId); assert.equal(refreshed.renderStatus, 'SUCCEEDED')
  const refreshedHistory = await historyVideo(fresh, run.id)
  assert.equal(refreshedHistory?.videoId, video.videoId, 'history detail and report page must expose the same final cut')
  assert.equal(refreshedHistory.renderStatus, 'SUCCEEDED')
  assert.equal((await fetchBytes(fresh, `/videos/${video.videoId}/media`)).status, 200)
  const afterSuccess = await fresh.status('POST', `/simulations/${run.id}/videos`, { requestKey: randomUUID() })
  assert.ok([200, 202].includes(afterSuccess.status), JSON.stringify(afterSuccess.data))
  assert.equal(afterSuccess.data.data.videoId, video.videoId)
  assert.equal(sql(`SELECT COUNT(*) FROM teaching_video WHERE session_id=${run.id}`), '1')
  assert.equal(sql(`SELECT COUNT(*) FROM domain_job WHERE kind='VIDEO_RENDER' AND business_key='video:${video.videoId}'`), '1')
  user.cookie = fresh.cookie; user.token = fresh.token

  // Share: the first request may answer 202 PENDING; replaying the same key after the check yields the link.
  const shareKey = randomUUID()
  progress('FULL debug requesting share')
  const firstShare = await user.status('POST', `/videos/${video.videoId}/shares`, { requestKey: shareKey })
  progress(`FULL debug firstShare status=${firstShare.status} body=${JSON.stringify(firstShare.data).slice(0, 300)}`)
  assert.ok([200, 201, 202].includes(firstShare.status), JSON.stringify(firstShare.data))
  let share = firstShare.data.data
  for (let i = 0; !share.url && i < 40; i++) {
    await sleep(400)
    const poll = await user.status('POST', `/videos/${video.videoId}/shares`, { requestKey: shareKey })
    assert.ok([200, 201, 202].includes(poll.status), JSON.stringify(poll.data))
    share = poll.data.data
  }
  assert.ok(share.shareId && share.url, 'share link missing: ' + JSON.stringify(share))
  assert.match(share.url, /^\/anti\.scam\/v1\/shared-videos\/[A-Za-z0-9_-]{32,}$/)
  const token = share.url.split('/').pop()
  const shareId = share.shareId

  // Anonymous link: only the sanitized public payload and the capability-scoped media endpoint.
  const anon = new Client()
  const publicView = (await anon.call('GET', `/shared-videos/${token}`)).data
  assert.equal(publicView.label, 'AI 模拟'); assert.equal(publicView.aiSimulated, true)
  assert.ok(publicView.mediaUrl.endsWith(`/shared-videos/${token}/media`))
  const publicText = JSON.stringify(publicView)
  for (const forbidden of ['sessionId', 'userId', 'internalNote', 'snapshotRef', 'objectRef', 'shareCheck']) {
    assert.ok(!publicText.includes(forbidden), 'anonymous payload leaked ' + forbidden)
  }
  const anonMedia = await fetchBytes(null, `/shared-videos/${token}/media`)
  assert.equal(anonMedia.status, 200); assert.match(anonMedia.contentType, /video\/mp4/)
  assert.equal(anonMedia.bytes.length, media.bytes.length)
  const anonRange = await fetchBytes(null, `/shared-videos/${token}/media`, { Range: 'bytes=0-99' })
  assert.equal(anonRange.status, 206); assert.equal(anonRange.bytes.length, 100)

  // Revocation invalidates the old link and every media request, including Range.
  await user.call('DELETE', `/videos/${video.videoId}/shares/${shareId}`)
  assert.equal((await fetchBytes(null, `/shared-videos/${token}`)).status, 404)
  assert.equal((await fetchBytes(null, `/shared-videos/${token}/media`)).status, 404)
  assert.equal((await fetchBytes(null, `/shared-videos/${token}/media`, { Range: 'bytes=0-99' })).status, 404)
  const repeated = (await user.call('DELETE', `/videos/${video.videoId}/shares/${shareId}`)).data
  assert.equal(repeated.applied, true, 'revoking twice must stay idempotent')
  assert.equal((await fetchBytes(user, `/videos/${video.videoId}/media`)).status, 200, 'owner media must stay available')

  // A later share gets a new token; the revoked one never resolves again.
  const freshShare = (await user.status('POST', `/videos/${video.videoId}/shares`, { requestKey: randomUUID() })).data.data
  assert.ok(freshShare.url && freshShare.url.split('/').pop() !== token)
  assert.equal((await fetchBytes(null, `/shared-videos/${token}`)).status, 404)

  // Other accounts and anonymous visitors cannot read the private video or session.
  await other.call('GET', `/videos/${video.videoId}`, undefined, 404)
  await other.call('GET', `/videos/${video.videoId}/media`, undefined, 404)
  await other.call('POST', `/simulations/${run.id}/videos`, { requestKey: randomUUID() }, 404)
  // The administrator has no USER-scope session, so this private owner endpoint answers 401 (same as every user page).
  assert.equal((await admin.status('GET', `/videos/${video.videoId}`)).status, 401)
  assert.equal((await fetchBytes(null, `/videos/${video.videoId}/media`)).status, 401)
  const videoCount = sql(`SELECT COUNT(*) FROM video_share WHERE video_id=${video.videoId}`)
  assert.ok(Number(videoCount) >= 2)

  // Same browser switching accounts: A -> B -> A. B can neither discover the run's report nor read A's private video,
  // and switching back to A restores the owner view. The frontend additionally drops the previous account's state.
  const asB = await Client.login('VideoSmokeB', '123456')
  assert.equal((await asB.status('GET', `/simulations/${run.id}/report`)).status, 404, 'B must not read A report')
  assert.equal((await asB.status('GET', `/videos/${video.videoId}`)).status, 404, 'B must not read A private video')
  assert.equal((await fetchBytes(asB, `/videos/${video.videoId}/media`)).status, 404, 'B must not stream A media')
  const backToA = await Client.login('VideoSmokeA', '123456')
  const restoredView = await reportVideo(backToA, run.id)
  assert.equal(restoredView?.videoId, video.videoId, 'switching back to A restores the private video')
  assert.equal((await fetchBytes(backToA, `/videos/${video.videoId}/media`)).status, 200)
}

async function partialFlow(user, seed) {
  // The FULL scenario's A->B->A account switch logs B in again and expires this registered client's session.
  user = await Client.login('VideoSmokeB', '123456')
  const jobsBefore = Number(sql(`SELECT COUNT(*) FROM domain_job WHERE kind='VIDEO_RENDER'`))
  const run = await user.simulate({ scammer: seed, victim: '1' }, { exitAfterRound: 1 })
  assert.equal(run.final.status, 'INTERRUPTED')
  const completeRounds = Number(sql(`SELECT COUNT(*) FROM simulation_round WHERE session_id=${run.id} AND phase='COMPLETE'`))
  assert.ok(completeRounds >= 1, 'interrupted session still has at least one completed round')
  // New rule: only a FINISHED (FULL) run may generate a video. An interrupted run exposes no entry on the summary
  // page and the backend refuses it; nothing is recorded and no job is queued.
  assert.equal(sql(`SELECT COUNT(*) FROM teaching_video WHERE session_id=${run.id}`), '0')
  assert.equal(await reportVideo(user, run.id), null)
  assert.equal(await historyVideo(user, run.id), null, 'unfinished history detail must not expose a video entry')
  const refused = await user.status('POST', `/simulations/${run.id}/videos`, { requestKey: randomUUID() })
  assert.equal(refused.status, 409, JSON.stringify(refused.data))
  assert.equal(refused.data.code, 'STATE_CONFLICT')
  assert.match(refused.data.message, /完整结束/)
  assert.equal(sql(`SELECT COUNT(*) FROM teaching_video WHERE session_id=${run.id}`), '0')
  assert.equal(Number(sql(`SELECT COUNT(*) FROM domain_job WHERE kind='VIDEO_RENDER'`)), jobsBefore, 'no render job may be queued')
  // There is no private playback or share surface for a run that cannot generate.
  assert.equal((await fetchBytes(user, `/videos/1/media`)).status, 404, 'probe id must not resolve')
  await user.call('GET', `/simulations/${run.id}`, undefined, 200)
}

async function zeroFlow(user, seed) {
  const jobsBefore = Number(sql(`SELECT COUNT(*) FROM domain_job WHERE kind='VIDEO_RENDER'`))
  const run = await user.startOnly({ scammer: seed, victim: '1' })
  const running = await user.status('POST', `/simulations/${run.state.sessionId}/videos`, { requestKey: randomUUID() })
  assert.equal(running.status, 409)
  assert.match(running.data.message, /尚未结束/)
  await user.call('POST', `/simulations/${run.state.sessionId}/exit`, { reason: 'NAVIGATION' })
  const zero = await user.status('POST', `/simulations/${run.state.sessionId}/videos`, { requestKey: randomUUID() })
  assert.equal(zero.status, 409)
  // Only a FINISHED run may generate; a session that ended with zero complete rounds is refused the same way.
  assert.match(zero.data.message, /完整结束/)
  assert.equal(sql(`SELECT COUNT(*) FROM teaching_video WHERE session_id=${run.state.sessionId}`), '0')
  assert.equal(Number(sql(`SELECT COUNT(*) FROM domain_job WHERE kind='VIDEO_RENDER'`)), jobsBefore, 'no render job may be queued')
}

// ---------------------------------------------------------------- helpers

async function reportVideo(client, sessionId) {
  const view = (await client.call('GET', `/simulations/${sessionId}/report`)).data
  return view.video ?? null
}

async function historyVideo(client, sessionId) {
  const detail = (await client.call('GET', `/simulations/${sessionId}/detail`)).data
  return detail.video ?? null
}

async function waitVideo(client, videoId) {
  for (let i = 0; i < 480; i++) {
    const video = (await client.call('GET', `/videos/${videoId}`)).data
    if (video.renderStatus === 'SUCCEEDED') return video
    assert.notEqual(video.renderStatus, 'FAILED', 'render failed: ' + video.failureReason)
    assert.notEqual(video.renderStatus, 'CANCELLED', 'render cancelled')
    await sleep(500)
  }
  throw new Error('video render did not finish within 240s')
}

async function waitShareCheck(client, videoId) {
  for (let i = 0; i < 120; i++) {
    const video = (await client.call('GET', `/videos/${videoId}`)).data
    if (video.shareCheck === 'PASSED') return video
    assert.notEqual(video.shareCheck, 'REJECTED', 'share check rejected')
    await sleep(500)
  }
  throw new Error('share check did not finish within 60s')
}

function storePath(ref) {
  return join(RUN, 'video-store', ref.replaceAll('\\', '/'))
}

function parseDuration(info) {
  const match = /Duration:\s*(\d+):(\d+):(\d+(?:\.\d+)?)/.exec(info)
  assert.ok(match, 'ffmpeg did not report a duration')
  return Number(match[1]) * 3600 + Number(match[2]) * 60 + Number(match[3])
}

function timecode(text) {
  const [h, m, rest] = text.split(':'); const [s, ms] = rest.split(',')
  return Number(h) * 3600 + Number(m) * 60 + Number(s) + Number(ms) / 1000
}

function parseSrt(text) {
  const cues = []
  const pattern = /(\d{2}:\d{2}:\d{2},\d{3})\s*-->\s*(\d{2}:\d{2}:\d{2},\d{3})[^\n]*\n([\s\S]*?)(?:\n\n|$)/g
  let match
  while ((match = pattern.exec(text)) !== null) cues.push({ start: timecode(match[1]), end: timecode(match[2]), text: match[3].trim() })
  return cues
}

async function fetchBytes(client, path, headers = {}) {
  const response = await fetch(BASE + path, { headers: { ...(client ? { cookie: client.cookie } : {}), ...headers } })
  return { status: response.status, headers: response.headers, contentType: response.headers.get('content-type') ?? '',
    bytes: Buffer.from(await response.arrayBuffer()) }
}

// ---------------------------------------------------------------- HTTP client

class Client {
  cookie = ''; token = ''
  static async register(name) {
    const client = new Client(); await client.csrf()
    await client.call('POST', '/auth/register', { username: name, password: '123456', confirmPassword: '123456' }, 201)
    await client.call('POST', '/auth/login', { username: name, password: '123456' }); await client.csrf(); return client
  }
  static async login(name, password) {
    const client = new Client(); await client.csrf()
    await client.call('POST', '/auth/login', { username: name, password }); await client.csrf(); return client
  }
  async csrf() { this.token = (await this.call('GET', '/auth/csrf')).data.token }
  async call(method, path, body, expect = 200) {
    const result = await this.status(method, path, body)
    assert.equal(result.status, expect, `${method} ${path} -> ${result.status} ${JSON.stringify(result.data).slice(0, 300)}`)
    return result.data
  }
  async status(method, path, body) {
    const response = await fetch(BASE + path, { method, headers: { cookie: this.cookie, 'X-CSRF-TOKEN': this.token,
      ...(body !== undefined ? { 'Content-Type': 'application/json' } : {}) }, body: body === undefined ? undefined : JSON.stringify(body) })
    const set = response.headers.getSetCookie().find(c => c.startsWith('JSESSIONID='))
    if (set) this.cookie = set.split(';')[0]
    const text = await response.text()
    let data
    try { data = JSON.parse(text) } catch { data = { raw: text } }
    return { status: response.status, data }
  }
  async timing() {
    const send = performance.now(); const sample = (await this.call('GET', '/timing/samples')).data; const receive = performance.now()
    await sleep(50)
    return { methodVersion: sample.methodVersion, sampleId: sample.sampleId, clientSendMonotonicMs: send,
      clientReceiveMonotonicMs: receive, clientClickMonotonicMs: performance.now() }
  }
  async startOnly({ scammer, victim }) {
    const request = { startRequestId: randomUUID(), scenarioId: '1', scammerProfileId: scammer, victimProfileId: victim, timing: await this.timing() }
    const state = (await this.call('POST', '/simulations', request, 201)).data
    return { request, state }
  }
  /** Plays a run like the web page: receipts after each presented item, until a terminal event (or an exit after N rounds). */
  async simulate(config, { exitAfterRound = null } = {}) {
    const { state } = await this.startOnly(config)
    const sim = { id: state.sessionId, call: (...args) => this.call(...args) }
    const events = []; let raw = ''; let finished = null
    progress(`sim ${sim.id} created currentRoundNo=${state.currentRoundNo}`)
    progress(`sim ${sim.id} connecting SSE`)
    const response = await fetch(`${BASE}/simulations/${sim.id}/events`, { headers: { cookie: this.cookie, accept: 'text/event-stream' } })
    assert.equal(response.status, 200)
    progress(`sim ${sim.id} SSE connected`)
    const reader = response.body.getReader(); const decoder = new TextDecoder(); let buffer = ''
    progress(`sim ${sim.id} POST opening/presented`)
    await this.call('POST', `/simulations/${sim.id}/opening/presented`, { status: 'COMPLETED' })
    progress(`sim ${sim.id} opening presented ok`);
    // Dev-profile scripted model + silent TTS runs the fixed 15-round session; keep a wide margin.
    const startedAt = Date.now()
    const deadline = startedAt + 900_000
    let lastType = 'none'
    while (!finished && Date.now() < deadline) {
      const next = await Promise.race([reader.read(), sleep(120_000).then(() => ({ timeout: true }))])
      if (next.timeout) throw new Error(`sim ${sim.id}: no SSE event for 120s (last event: ${lastType})`)
      const { value, done } = next; if (done) break
      buffer += decoder.decode(value, { stream: true })
      let cut
      while ((cut = buffer.indexOf('\n\n')) >= 0) {
        const frame = buffer.slice(0, cut); buffer = buffer.slice(cut + 2); raw += frame
        const type = /^event:(.*)$/m.exec(frame)?.[1]?.trim(); const data = /^data:(.*)$/m.exec(frame)?.[1]
        if (!type || !data) continue
        const event = JSON.parse(data); events.push({ type, event }); lastType = type
        progress(`sim ${sim.id} event ${type} round=${event.data?.roundNo ?? event.data?.currentRoundNo ?? ''} status=${event.data?.status ?? event.data?.nextAction ?? ''}`)
        if (/^(round\.|session\.|message\.saved|analysis\.saved)/.test(type)) {
          console.log(`[sim ${((Date.now() - startedAt) / 1000).toFixed(1)}s] ${type} round=${event.data?.roundNo ?? event.data?.currentRoundNo ?? ''} status=${event.data?.status ?? event.data?.nextAction ?? ''}`)
        }
        if (type === 'message.saved') {
          progress(`sim ${sim.id} POST message ${event.data.id} presentation`)
          await this.call('POST', `/simulations/${sim.id}/messages/${event.data.id}/presentation`, { status: 'COMPLETED' })
        } else if (type === 'intervention.draft') {
          // Dev/private-testing shortcut: every session runs with the round review gate (ADMIN_TEST). Round 1 is
          // automatic; from round 2 the owner must adopt or rewrite the draft before the formal line is saved.
          const draft = event.data?.draft
          progress(`sim ${sim.id} POST intervention adopt draft ${draft?.draftId} round ${event.data?.roundNo}`)
          await this.call('POST', `/simulations/${sim.id}/intervention/adopt`,
            { draftId: draft.draftId, expectedRevisionNo: draft.revisionNo, continue: true, content: null })
        } else if (type === 'analysis.saved') {
          progress(`sim ${sim.id} POST analysis presented round ${event.data.roundNo}`)
          await this.call('POST', `/simulations/${sim.id}/rounds/${event.data.roundNo}/analysis/presented`, { status: 'COMPLETED' })
          if (exitAfterRound === event.data.roundNo) await this.call('POST', `/simulations/${sim.id}/exit`, { reason: 'NAVIGATION' })
        } else if (type === 'session.interrupted' || (type === 'round.reading' && event.data.nextAction === 'REPORT')) {
          finished = true
          progress(`sim ${sim.id} terminal event ${type}`)
        }
      }
    }
    reader.cancel().catch(() => {})
    assert.ok(finished, 'run did not reach a terminal state in time')
    const final = (await this.call('GET', `/simulations/${sim.id}`)).data
    progress(`sim ${sim.id} terminal status=${final.status} round=${final.currentRoundNo} outcome=${final.outcome?.code ?? ''}`)
    return { id: sim.id, final, events, raw: raw + this.raw }
  }
}

// ---------------------------------------------------------------- utilities

function sql(statement, withPassword = true) {
  const out = spawnSync(join(MYSQL_BIN, 'mysql'), ['--no-defaults', '--default-character-set=utf8mb4', '-h127.0.0.1',
    `-P${DB_PORT}`, '-uroot', '-N', '-B', ...(withPassword ? ['sim_video_smoke'] : []), '-e', statement],
  { env: { ...process.env, MYSQL_PWD: withPassword ? PASSWORD : '' }, encoding: 'utf8' })
  if (out.status !== 0) throw new Error('SQL failed: ' + out.stderr)
  return out.stdout.trim()
}

function launch(cmd, args, name, options = {}) {
  const child = spawn(cmd, args, { ...options, stdio: ['ignore', 'pipe', 'pipe'] })
  const log = createWriteStream(join(RUN, name + '.log'))
  child.stdout.pipe(log); child.stderr.pipe(log)
  return child
}

async function check(name, fn) {
  const began = Date.now()
  progress(`CHECK START ${name}`)
  try {
    await fn()
    results.push(`PASS ${name} (${((Date.now() - began) / 1000).toFixed(1)}s)`)
    progress(`CHECK PASS ${name} (${((Date.now() - began) / 1000).toFixed(1)}s)`)
  } catch (error) {
    results.push(`FAIL ${name}: ${error.message}`)
    progress(`CHECK FAIL ${name}: ${error.message}`)
  }
}

main().catch(error => results.push('FAIL setup: ' + error.message)).finally(() => {
  for (const child of children.reverse()) {
    if (child.spawnfile.includes('mysqld')) {
      spawnSync(join(MYSQL_BIN, 'mysqladmin'), ['--no-defaults', '-h127.0.0.1', `-P${DB_PORT}`, '-uroot', 'shutdown'],
        { env: { ...process.env, MYSQL_PWD: PASSWORD } })
    }
    child.kill()
  }
  console.log(results.join('\n'))
  console.log('Logs: ' + RUN)
  process.exitCode = results.some(result => result.startsWith('FAIL')) ? 1 : 0
})
