import { expect, it } from 'vitest'
import { actions, sizeLabel, stage, validateFile, type Version } from './knowledge'

const draft: Version = {
  documentId: 'example', version: 2, filename: '说明书.txt', mediaType: 'text/plain', sizeBytes: 100,
  sha256: 'a'.repeat(64), uploadedAt: '2027-01-01T08:00:00Z', state: 'PARSED', vectorState: 'VECTORIZED',
  searchState: 'READY', releaseState: 'DRAFT', canManage: true, canReview: false, canDownload: false,
}

it('rejects empty, oversized, unsupported and overlong files', () => {
  for (const file of [
    { name: '说明书.txt', size: 0 }, { name: 'a.pdf', size: 10485761 },
    { name: 'a.pdf.exe', size: 123 }, { name: 'x'.repeat(180) + '.docx', size: 20 },
  ]) expect(validateFile(file)).toBeTruthy()
  for (const ext of ['PDF', 'docx', 'txt']) {
    expect(validateFile({ name: '产品说明书.' + ext, size: 10485760 })).toBeUndefined()
  }
  expect(sizeLabel(10485760)).toBe('10.0 MiB')
})

it('requires both indexes and the latest draft before submission', () => {
  for (const searchState of ['PENDING', 'INDEXING', 'FAILED', 'PURGING', 'PURGED']) {
    expect(actions({ ...draft, searchState }, true)).toEqual([])
    expect(stage({ ...draft, searchState })).not.toBe('待提交')
  }
  expect(actions(draft, false)).toEqual([])
  expect(actions(draft, true)).toEqual(['SUBMIT'])
  expect(stage(draft)).toBe('待提交')
})

it('keeps the current version withdrawable while a draft is pending', () => {
  const current = { ...draft, version: 1, releaseState: 'PUBLISHED' }
  expect(actions(current, false)).toEqual(['WITHDRAW'])
  expect(actions({ ...current, canManage: false }, false)).toEqual([])
  expect(stage({ ...draft, publishedVersion: 1 } as Version)).toBe('待提交')
})

it('offers review only for assigned reviewers and publication only for managers', () => {
  const submitted = { ...draft, releaseState: 'SUBMITTED' }
  expect(actions(submitted, true)).toEqual([])
  expect(actions({ ...submitted, canManage: false, canReview: true }, true)).toEqual(['APPROVE', 'REJECT'])
  const approved = { ...draft, releaseState: 'APPROVED' }
  expect(actions(approved, true)).toEqual(['PUBLISH'])
  expect(actions({ ...approved, canManage: false }, true)).toEqual([])
})

it('does not present inactive releases as available after cleanup', () => {
  for (const releaseState of ['REJECTED', 'REPLACED', 'WITHDRAWN', 'EXPIRED']) {
    const row = { ...draft, searchState: 'PURGED', releaseState }
    expect(stage(row)).not.toBe('已发布')
    expect(actions(row, true)).toEqual([])
  }
})
