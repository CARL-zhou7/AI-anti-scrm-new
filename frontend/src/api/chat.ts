import { http } from './http'
import { newChatUuid } from '../utils/chatUuid'

export type ChatUser = { userId: string; username: string }
export type Consent = {
  recording: boolean; transcription: boolean; analysis: boolean
  policyVersion: string; version: string; requiresReview: boolean
}
export type Processing = { analysis: boolean; transcription: boolean; analysisProvider: string; transcriptionProvider: string; rtcEnabled: boolean }
export type CallState = 'RINGING' | 'CONNECTING' | 'ACTIVE' | 'ENDED' | 'CANCELED' | 'REJECTED' | 'MISSED' | 'BUSY' | 'FAILED'
export type CallAction = 'ACCEPT' | 'REJECT' | 'CANCEL' | 'HANGUP' | 'STOP_RECORDING'
export type ChatCall = {
  callId: string; dialogId: string; callerId: string; calleeId: string; peerUsername: string; version: string
  status: CallState; recordingStatus: 'OFF' | 'PENDING' | 'STARTING' | 'RECORDING' | 'FINALIZING' | 'READY' | 'PARTIAL' | 'FAILED' | 'EXPIRED'; dialedAt: string; connectedAt?: string; endedAt?: string
  acceptedAt?: string; endReason?: string; durationMs: number; audioAvailable: boolean
  recordingEnabled?: boolean; recordingAgreed?: boolean; peerRecordingAgreed?: boolean
}
export type CallRecording = { callId: string; status: ChatCall['recordingStatus']; gaps: Gap[];
  slices: { sliceId: string; speakerId: string; startMs: number; endMs: number; text?: string; status: string }[] }
export type CallCredential = { appId: string; roomKey: string; rtcUid: string; remoteRtcUid: string; token: string; expiresAt: string }
export type CallDisclosure = { version: string; acknowledged: boolean }
export type Gap = { reason: string; retryable: boolean; messageId?: string; speakerId?: string; startMs?: number; endMs?: number }
export type Transcript = {
  transcriptId: string; status: 'QUEUED' | 'RUNNING' | 'READY' | 'FAILED' | 'PARTIAL' | 'EXPIRED'
  utterances: { utteranceId: string; text: string; startMs: number; endMs: number; quality: 'VERIFIED' | 'UNCERTAIN' }[]
  gaps: Gap[]
}
export type Selection = ({ sourceType: 'MESSAGES'; dialogId: string } & (
  { messageIds: string[] } | { fromAt: string; toAt: string })) | { sourceType: 'CALL'; callId: string }
export type Preview = { eligibleMessages: number; needsTranscription: number; excludedCalls: number }
export type Analysis = {
  analysisId: string; status: 'QUEUED' | 'PREPARING' | 'NEEDS_DECISION' | 'RUNNING' | 'COMPLETED' | 'FAILED' | 'CANCELED'
  version: string; partial: boolean; gaps: Gap[]; errorCode?: string
}
export type AnalysisAction = 'RETRY_MISSING' | 'CONTINUE_PARTIAL' | 'CANCEL'
export type Notice = {
  noticeId: string; reportId?: string; kind: 'RISK' | 'RECEIPT' | 'UNCERTAIN' | 'CLEAR'
  summary: string; read: boolean; createdAt: string; expiresAt: string
}
export type Evidence = { speakerId: string; messageId?: string; kind: 'TEXT' | 'VOICE' | 'CALL'; callId?: string; utteranceId?: string;
  startMs?: number; endMs?: number; quote: string; explanation: string }
export type Report = {
  reportId: string; sourceAt: string; level: 'LOW' | 'MEDIUM' | 'HIGH'; score: number; peakScore: number
  decision: string; partial: boolean; gaps: Gap[]; reasons: string[]; evidence: Evidence[]
  trajectory: { evidenceIndex: number; score: number; reason: string }[]; advice: string[]
  citations: { title: string; summary: string; version: string; sourceLabel: string }[]
  recommendations: { kind: 'CASE' | 'TRAINING'; title: string; summary?: string; route?: '/configuration' }[]
}
export type Match = { user: ChatUser; relation: 'NONE' | 'INCOMING' | 'OUTGOING' | 'ACTIVE' }
export type Invite = {
  inviteId: string; applicant: ChatUser; recipient: ChatUser
  status: 'PENDING' | 'ACCEPTED' | 'REJECTED'; createdAt: string; dialogId?: string
}
export type Friend = { user: ChatUser; dialogId: string; requestNo: string; online: boolean }
export type ChatMessage = {
  messageId: string; dialogId: string; seq: string; authorId: string; sentAt: string
} & ({ kind: 'TEXT'; text: string } | { kind: 'VOICE'; durationMs: number; voicePlayed?: boolean } | { kind: 'CALL'; callId: string })
export type Dialog = {
  dialogId: string; peer: ChatUser; active: boolean; lastSeq: string; readSeq: string; peerReadSeq: string
  unreadCount: number; lastVisible?: ChatMessage
}
export type Page<T> = { items: T[]; hasMore: boolean; nextCursor?: string }
export type MessagePage = Page<ChatMessage> & { throughSeq: string; scannedThrough: string }
export type ChatFrame =
  | { type: 'session.ready'; serverAt: string }
  | { type: 'pong'; nonce: string }
  | { type: 'message.created'; message: ChatMessage; requestKey?: string }
  | { type: 'message.ack'; requestKey: string; dialogId: string; messageId: string; seq: string }
  | { type: 'voice.played'; dialogId: string; messageId: string }
  | { type: 'dialog.changed'; dialogId: string }
  | { type: 'dialog.read'; dialogId: string; readSeq: string }
  | { type: 'contact.changed'; inviteId?: string; inviteStatus?: Invite['status']; peerUsername?: string }
  | { type: 'call.changed'; callId: string; version: string }
  | { type: 'notice.changed'; noticeId?: string }
  | { type: 'source.changed'; sourceType: 'VOICE' | 'CALL'; sourceId: string }
  | { type: 'error'; code: string; message: string; requestKey?: string }

function params(values: Record<string, string | undefined>) {
  const query = new URLSearchParams()
  for (const [key, value] of Object.entries(values)) if (value !== undefined) query.set(key, value)
  return query.size ? '?' + query.toString() : ''
}

export const chatApi = {
  consent: () => http.get<Consent>('/chat/consent'),
  processing: () => http.get<Processing>('/chat/processing'),
  confirm: (consent: Consent, transcription = false, analysis = false) => http.put<Consent>('/chat/consent', {
    recording: false, transcription, analysis, policyVersion: consent.policyVersion,
    expectedVersion: consent.version, requestKey: newChatUuid(),
  }),
  lookup: (username: string) => http.get<{ matches: Match[] }>('/chat/users' + params({ username })),
  invites: (cursor?: string) => http.get<Page<Invite>>('/chat/friend-requests' + params({ cursor, limit: '100' })),
  requestFriend: (userId: string) => http.post<Invite>('/chat/friend-requests', { userId, requestKey: newChatUuid() }),
  decide: (inviteId: string, action: 'ACCEPT' | 'REJECT') =>
    http.post<Invite>('/chat/friend-requests/' + inviteId + '/decision', { action, requestKey: newChatUuid() }),
  friends: (cursor?: string) => http.get<Page<Friend>>('/chat/friends' + params({ cursor, limit: '100' })),
  removeFriend: ({ user, dialogId, requestNo }: Friend) => http.remove('/chat/friends/' + user.userId + params({ dialogId, requestNo })),
  dialogs: (cursor?: string) => http.get<Page<Dialog>>('/chat/dialogs' + params({ cursor, limit: '100' })),
  messages: (dialogId: string, query: { cursor?: string; afterSeq?: string; throughSeq?: string } = {}) =>
    http.get<MessagePage>('/chat/dialogs/' + dialogId + '/messages' + params(query)),
  sendVoice: (dialogId: string, requestKey: string, blob: Blob) => {
    const body = new FormData()
    body.append('requestKey', requestKey)
    const extension = blob.type.startsWith('audio/mp4') ? 'mp4' : blob.type.startsWith('audio/ogg') ? 'ogg' : 'webm'
    body.append('audio', blob, 'voice.' + extension)
    return http.postForm<ChatMessage>('/chat/dialogs/' + dialogId + '/voice-messages', body)
  },
  read: (dialogId: string, readSeq: string) => http.put('/chat/dialogs/' + dialogId + '/read', { readSeq }),
  markVoicePlayed: (messageId: string) => http.put('/chat/messages/' + messageId + '/played', undefined),
  hide: (messageId: string) => http.remove('/chat/messages/' + messageId),
  message: (messageId: string) => http.get<ChatMessage>('/chat/messages/' + messageId),
  transcribe: (sourceId: string, retryMissing = false) => http.post<Transcript>('/chat/transcripts', {
    sourceType: 'VOICE', sourceId, retryMissing, requestKey: newChatUuid(),
  }),
  transcript: (id: string) => http.get<Transcript>('/chat/transcripts/' + id),
  preview: (selection: Selection) => http.post<Preview>('/conversation-analyses/preview', selection),
  analyze: (selection: Selection) => http.post<Analysis>('/conversation-analyses', { ...selection, requestKey: newChatUuid() }),
  analysis: (id: string) => http.get<Analysis>('/conversation-analyses/' + id),
  analysisAction: (item: Analysis, action: AnalysisAction) => http.post<Analysis>(
    '/conversation-analyses/' + item.analysisId + '/actions',
    { action, expectedVersion: item.version, requestKey: newChatUuid() },
  ),
  notices: (cursor?: string) => http.get<Page<Notice> & { unreadCount: number }>('/chat/notices' + params({ cursor })),
  readNotice: (id: string) => http.put('/chat/notices/' + id + '/read', {}),
  report: (id: string) => http.get<Report>('/chat/reports/' + id),
  calls: (query: { dialogId?: string; activeOnly?: string; cursor?: string } = {}) =>
    http.get<Page<ChatCall>>('/chat/calls' + params(query)),
  call: (id: string) => http.get<ChatCall>('/chat/calls/' + id),
  callRecording: (id: string) => http.get<CallRecording>('/chat/calls/' + id + '/recording'),
  callAnalysis: (id: string) => http.get<Analysis | null>('/chat/calls/' + id + '/analysis'),
  recordingChoice: (call: ChatCall, deviceKey: string, agreed: boolean, requestKey: string) =>
    http.put<ChatCall>('/chat/calls/' + call.callId + '/recording-consent', { deviceKey, agreed, requestKey, expectedVersion: call.version }),
  disclosure: () => http.get<CallDisclosure>('/chat/calls/disclosure'),
  updateDisclosure: (version: string, acknowledged: boolean) =>
    http.put<CallDisclosure>('/chat/calls/disclosure', { version, acknowledged }),
  dial: (dialogId: string, deviceKey: string, requestKey: string) =>
    http.post<ChatCall>('/chat/calls', { dialogId, deviceKey, requestKey }),
  callAction: (call: ChatCall, action: CallAction, deviceKey: string, requestKey: string) =>
    http.post<ChatCall>('/chat/calls/' + call.callId + '/actions', { action, deviceKey, requestKey, expectedVersion: call.version }),
  callCredential: (id: string, deviceKey: string) => http.post<CallCredential>('/chat/calls/' + id + '/credentials', { deviceKey }),
  callReady: (id: string, deviceKey: string, ready: boolean) =>
    http.put<ChatCall>('/chat/calls/' + id + '/media-readiness', { deviceKey, ready }),
}
