import { http } from './http'

export interface CommunityExperience {
  id: string
  topicId: string
  scenarioId: string
  title: string
  introduction: string
  modes: ('WATCH' | 'REVERSE')[]
}

export const communityExperienceApi = {
  list: (topicId?: string) => http.get<CommunityExperience[]>(`/community-experiences${topicId ? `?topicId=${encodeURIComponent(topicId)}` : ''}`),
  get: (id: string) => http.get<CommunityExperience>(`/community-experiences/${encodeURIComponent(id)}`),
}
