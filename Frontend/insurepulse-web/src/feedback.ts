import type { components } from './api'

type Schemas = components['schemas']
export type Draft = Schemas['FeedbackDraft']
export type DraftInput = Schemas['DraftInput']
export type DraftWorkspace = Schemas['DraftWorkspace']

export const products: Record<NonNullable<DraftInput['productCode']>, string> = {
  CI: '重疾险', MEDICAL: '医疗险', LIFE: '寿险', ACCIDENT: '意外险',
}

export function resumeDraft(draft: Draft): DraftInput {
  const { draftId, version, rawMessage, customerRef, productCode, nextAction } = draft
  return { draftId, baseVersion: version, rawMessage, customerRef, productCode, nextAction }
}

export function validateDraft(input: DraftInput) {
  if (!input.rawMessage.trim()) return '请填写跟进进展。'
  if ([...input.rawMessage].length > 4000) return '跟进进展不能超过 4,000 字。'
  if (input.nextAction && !input.nextAction.trim()) return '请填写下一步或留空。'
  if ([...input.nextAction ?? ''].length > 500) return '下一步不能超过 500 字。'
}

export const draftTime = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit',
})
