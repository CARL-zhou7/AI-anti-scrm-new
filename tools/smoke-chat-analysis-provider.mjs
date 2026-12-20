import http from 'node:http'
import assert from 'node:assert/strict'

const port = Number(process.argv[2] || 18450)
const calls = { model: 0, audio: 0, delayed: 0 }
let failAudio = false

http.createServer(async (request, response) => {
  const reply = (body, status = 200) => {
    response.writeHead(status, { 'Content-Type': 'application/json' })
    response.end(JSON.stringify(body))
  }
  try {
    if (request.url === '/fixtures' && request.method === 'GET') return reply(calls)
    const bytes = []
    for await (const chunk of request) bytes.push(chunk)
    const body = JSON.parse(Buffer.concat(bytes).toString() || '{}')
    if (request.url === '/fixtures' && request.method === 'POST') {
      failAudio = body.failAudio === true
      return reply(calls)
    }
    if (request.url === '/api/v1/services/aigc/multimodal-generation/generation') {
      calls.audio++
      const audio = body.input.messages[0].content[0].input_audio.data
      const wav = Buffer.from(audio.split(',')[1], 'base64')
      assert.equal(wav.subarray(0, 4).toString(), 'RIFF')
      const sample = wav.readInt16LE(44)
      const text = sample === 1000 ? '先付保证金才可以提现。' : sample === 2000 ? '我现在准备付款。' : '这是合成语音转写。'
      return failAudio ? reply({ code: 'TEST_TIMEOUT' }, 503) : reply({ output: { text } })
    }
    if (request.url !== '/chat/completions') return reply({}, 404)
    calls.model++
    const prompt = JSON.parse(body.messages[1].content)
    const turns = prompt.turns
    assert.ok(!JSON.stringify(prompt).includes('00000000000'), 'A phone fixture was sent without masking')
    assert.ok(!JSON.stringify(prompt).includes('AnalysisA_'), 'An account fixture was sent without masking')
    if (turns.some(turn => turn.text.includes('等待撤回测试'))) {
      calls.delayed++
      await new Promise(resolve => setTimeout(resolve, 4000))
    }
    const quote = signal => {
      const options = {
        MONEY_REQUEST: '先付保证金才可以提现',
        CONDITIONAL_GAIN: '先付保证金才可以提现',
        PRESSURE: '今天之内必须办好',
        ACTION_INTENT: '我现在准备付款',
        CANCEL_ACTION: '我取消付款，先找官方客服',
      }
      const term = options[signal]
      const turn = turns.find(item => item.text.includes(term))
      return turn ? { ref: turn.ref, quote: term, signal } : null
    }
    const events = ['CONDITIONAL_GAIN', 'MONEY_REQUEST', 'PRESSURE', 'ACTION_INTENT', 'CANCEL_ACTION'].map(quote).filter(Boolean)
    const requestTurn = turns.find(turn => turn.text.includes('先付保证金才可以提现'))
    const result = requestTurn ? {
      outcome: 'TARGETED', target: requestTurn.speaker === 'A' ? 'B' : 'A',
      riskType: 'FAKE_INVESTMENT', events,
    } : { outcome: 'CLEAR', events: [] }
    reply({ choices: [{ finish_reason: 'stop', message: { content: JSON.stringify(result) } }] })
  } catch (error) {
    console.error(error.message)
    reply({ code: 'FIXTURE_INVALID' }, 400)
  }
}).listen(port, '127.0.0.1', () => console.log('Synthetic providers listening on ' + port))
