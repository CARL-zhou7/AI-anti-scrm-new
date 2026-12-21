import { defineStore } from 'pinia'
import { ref, shallowRef } from 'vue'
import { csrf } from '../api/csrf'
import { apiUrl, ApiError } from '../api/http'
import type { ChatFrame } from '../api/chat'
import { newChatUuid } from '../utils/chatUuid'

type Pending = { requestKey: string; dialogId: string; text: string; error?: string }

export const useChatConnection = defineStore('chat-connection', () => {
  const status = ref<'offline' | 'connecting' | 'ready'>('offline')
  const frame = shallowRef<ChatFrame>()
  const pending = ref<Pending[]>([])
  let owner: string | undefined
  let socket: WebSocket | undefined
  let retry: ReturnType<typeof setTimeout> | undefined
  let heartbeat: ReturnType<typeof setInterval> | undefined
  let attempts = 0
  let lastPong = 0
  let epoch = 0
  let chatPresence = false

  function stop() {
    epoch++
    owner = undefined
    chatPresence = false
    clearTimeout(retry)
    clearInterval(heartbeat)
    const previous = socket
    socket = undefined
    previous?.close()
    status.value = 'offline'
    frame.value = undefined
    pending.value = []
  }

  function send(entry: Pending) {
    if (socket?.readyState !== WebSocket.OPEN || status.value !== 'ready') return
    const { requestKey, dialogId, text } = entry
    socket.send(JSON.stringify({ type: 'message.send', requestKey, dialogId, text }))
  }

  function sendPresence(active: boolean) {
    if (socket?.readyState !== WebSocket.OPEN || status.value !== 'ready') return
    socket.send(JSON.stringify({ type: active ? 'presence.active' : 'presence.inactive' }))
  }

  function setPresence(active: boolean) {
    if (chatPresence === active) return
    chatPresence = active
    sendPresence(active)
  }

  function schedule() {
    if (!owner) return
    status.value = 'offline'
    const delay = Math.min(30, 2 ** Math.min(5, attempts++))
    const generation = epoch
    clearTimeout(retry)
    retry = setTimeout(() => { if (epoch === generation) void connect(generation) }, (delay + Math.random()) * 1000)
  }

  async function connect(generation: number) {
    status.value = 'connecting'
    try {
      const token = await csrf.refresh()
      if (generation !== epoch) return
      const url = new URL(apiUrl('/chat/ws'), location.href)
      if (url.origin !== location.origin) throw new Error('聊天服务必须与网站同源')
      url.protocol = url.protocol === 'https:' ? 'wss:' : 'ws:'
      const next = new WebSocket(url)
      socket = next
      const deadline = setTimeout(() => { if (socket === next && status.value !== 'ready') next.close() }, 10_000)
      next.onopen = () => {
        if (socket === next) next.send(JSON.stringify({ type: 'session.bind', csrfToken: token }))
      }
      next.onmessage = message => {
        if (socket !== next) return
        const incoming = JSON.parse(message.data as string) as ChatFrame
        if (incoming.type === 'session.ready') {
          clearTimeout(deadline)
          status.value = 'ready'
          attempts = 0
          lastPong = Date.now()
          if (chatPresence) sendPresence(true)
          heartbeat = setInterval(() => {
            if (lastPong + 55_000 < Date.now()) next.close()
            else if (next.readyState === WebSocket.OPEN) {
              next.send(JSON.stringify({ type: 'ping', nonce: newChatUuid() }))
            }
          }, 25_000)
          pending.value.filter(entry => !entry.error).forEach(send)
        } else if (incoming.type === 'pong') {
          lastPong = Date.now()
          return
        } else if (incoming.type === 'message.ack' || incoming.type === 'message.created') {
          if (incoming.requestKey) pending.value = pending.value.filter(entry => entry.requestKey !== incoming.requestKey)
        } else if (incoming.type === 'error' && incoming.requestKey) {
          const entry = pending.value.find(item => item.requestKey === incoming.requestKey)
          if (entry) entry.error = incoming.message
        }
        frame.value = incoming
      }
      next.onclose = () => {
        clearTimeout(deadline)
        if (socket !== next) return
        clearInterval(heartbeat)
        socket = undefined
        schedule()
      }
    } catch (error) {
      if (generation !== epoch) return
      if (error instanceof ApiError && error.status === 401) stop()
      else schedule()
    }
  }

  function start(userId: string) {
    if (owner === userId) return
    stop()
    owner = userId
    attempts = 0
    void connect(epoch)
  }

  function enqueue(dialogId: string, text: string) {
    const entry = { dialogId, text, requestKey: newChatUuid() }
    pending.value.push(entry)
    send(entry)
  }

  function resend(entry: Pending) {
    entry.error = undefined
    send(entry)
  }

  function discard(requestKey: string) {
    pending.value = pending.value.filter(entry => entry.requestKey !== requestKey)
  }

  return { status, frame, pending, start, stop, setPresence, enqueue, resend, discard }
})
