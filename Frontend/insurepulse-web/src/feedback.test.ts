import { expect, it } from 'vitest'
import { resumeDraft, validateDraft } from './feedback'

it('requires a meaningful progress note and no other fields', () => {
  expect(validateDraft({ rawMessage: '　\n' })).toBeTruthy()
  expect(validateDraft({ rawMessage: '已电话回访' })).toBeUndefined()
})

it('counts Unicode code points and bounds both text fields', () => {
  const rawMessage = '📅'.repeat(4000)
  expect(validateDraft({ rawMessage, nextAction: '下'.repeat(500) })).toBeUndefined()
  expect(validateDraft({ rawMessage: rawMessage + '好' })).toBeTruthy()
  expect(validateDraft({ rawMessage, nextAction: '下'.repeat(501) })).toBeTruthy()
})

it('resumes the loaded version without modifying the original message', () => {
  const rawMessage = '  跟进\n重疾险 '
  const input = resumeDraft({ draftId: 'id', version: 3, rawMessage, savedAt: '2026-12-30T00:00:00Z' })
  expect(JSON.parse(JSON.stringify(input))).toEqual({ draftId: 'id', baseVersion: 3, rawMessage })
})
