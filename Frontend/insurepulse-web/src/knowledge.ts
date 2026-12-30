import type { components } from './api'

export type Version = components['schemas']['Version']
export type Library = components['schemas']['Library']
export type Action = components['schemas']['Command']['action']
export type Passage = components['schemas']['Passage']

const errors: Record<string, string> = {
  REJECTED: '已拒绝', NEEDS_REVIEW: '需人工检查', PARSE_FAILED: '解析失败',
  SUPERSEDED: '已有新版', ACCESS_REVOKED: '已撤权', SKIPPED: '已跳过', FAILED: '处理失败',
}
const releases: Record<string, string> = {
  SUBMITTED: '待复核', APPROVED: '待发布', PUBLISHED: '已发布', REPLACED: '已替代',
  WITHDRAWN: '已撤回', EXPIRED: '已过期', REJECTED: '复核未通过',
}

export function stage(row: Pick<Version, 'state' | 'vectorState' | 'searchState' | 'releaseState'>) {
  if (releases[row.releaseState]) return releases[row.releaseState]
  for (const key of [row.state, row.vectorState, row.searchState]) if (errors[key]) return errors[key]
  if (row.searchState === 'PURGING' || row.searchState === 'PURGED') return '已停用'
  if (row.state === 'PENDING_SCAN') return '等待扫描'
  if (row.state === 'SCANNING') return '安全扫描中'
  if (row.state === 'PARSING') return '解析中'
  if (row.state !== 'PARSED') return '等待处理'
  if (row.vectorState !== 'VECTORIZED') return '向量化中'
  return row.searchState === 'READY' ? '待提交' : '索引核对中'
}

export function validateFile(file: Pick<File, 'name' | 'size'>) {
  if (!file.size) return '文件为空，请重新选择。'
  if (file.size > 10 * 1024 * 1024) return '文件超过 10 MiB，请重新选择。'
  if (!/^.+\.(pdf|docx|txt)$/i.test(file.name)) return '仅支持 PDF、DOCX 或 TXT 文件。'
  if (file.name.length > 180) return '文件名过长，请缩短至 180 个字符以内。'
}

export function sizeLabel(bytes: number) {
  if (bytes < 1024) return bytes + ' B'
  if (bytes < 1024 * 1024) return (bytes / 1024).toFixed(1) + ' KiB'
  return (bytes / 1024 / 1024).toFixed(1) + ' MiB'
}

export const actionNames: Record<Action, string> = {
  SUBMIT: '提交复核', APPROVE: '复核通过', REJECT: '拒绝发布', PUBLISH: '发布版本', WITHDRAW: '撤回发布',
}

export function actions(row: Version, latest: boolean): Action[] {
  if (row.releaseState === 'PUBLISHED' && row.canManage) return ['WITHDRAW']
  if (!latest || row.searchState !== 'READY') return []
  if (row.canManage && row.releaseState === 'DRAFT') return ['SUBMIT']
  if (row.canManage && row.releaseState === 'APPROVED') return ['PUBLISH']
  if (row.canReview && row.releaseState === 'SUBMITTED') return ['APPROVE', 'REJECT']
  return []
}
