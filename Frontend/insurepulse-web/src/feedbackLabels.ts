import type { components } from './api'

type Suggestion = components['schemas']['FeedbackSuggestion']

export const stages: Record<NonNullable<Suggestion['customerStage']>, string> = {
  LEAD: '初次接触', NEEDS_CONFIRMED: '需求已确认', SOLUTION: '方案沟通', PROPOSAL: '建议书',
  APPLICATION: '投保申请', WON: '已成交', LOST: '已失单', ON_HOLD: '暂缓跟进',
}
export const intent: Record<NonNullable<Suggestion['intentLevel']>, string> = {
  A: 'A · 高', B: 'B · 中', C: 'C · 低 / 培育', D: 'D · 待判断',
}
export const objections: Record<NonNullable<Suggestion['objectionCode']>, string> = {
  PRICE: '价格', COVERAGE: '保障范围', EXCLUSION: '免责条款', TRUST: '信任',
  UNDERWRITING: '核保', SERVICE: '服务', COMPETITOR: '竞品', OTHER: '其他',
}
export const dateTime = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', dateStyle: 'medium', timeStyle: 'short', hour12: false,
})
