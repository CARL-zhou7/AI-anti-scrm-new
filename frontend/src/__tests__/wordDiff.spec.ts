import { expect, it } from 'vitest'
import { wordDiff, condenseSegments } from '../utils/wordDiff'

it('highlights only the corrected date even in a long otherwise unchanged case', () => {
  const prefix = '合成案例经过。'.repeat(600)
  const suffix = '其余经过保持不变。'.repeat(600)
  const diff = wordDiff(prefix + '12月1日' + suffix, prefix + '12月2日' + suffix)
  expect(diff.filter(segment => segment.type === 'del').map(segment => segment.text).join('')).toBe('1')
  expect(diff.filter(segment => segment.type === 'ins').map(segment => segment.text).join('')).toBe('2')
  const condensed = condenseSegments(diff)
  expect(condensed.map(segment => segment.text).join('').length).toBeLessThan(60)
  expect(condensed.map(segment => segment.text).join('')).toContain('…')
})

it('keeps additions, deletions and unchanged text intact', () => {
  expect(wordDiff(null, '新增依据。')).toEqual([{ type: 'ins', text: '新增依据。' }])
  expect(wordDiff('删除表述。', '')).toEqual([{ type: 'del', text: '删除表述。' }])
  expect(wordDiff('内容未变。', '内容未变。')).toEqual([{ type: 'same', text: '内容未变。' }])
})

it('keeps both distant changes while condensing the unchanged middle', () => {
  const middle = '普通经过。'.repeat(60)
  const diff = wordDiff('甲' + middle + '乙', '丙' + middle + '丁')
  const condensed = condenseSegments(diff, 5)
  expect(condensed.filter(segment => segment.type === 'ins').map(segment => segment.text)).toEqual(['丙', '丁'])
  expect(condensed.map(segment => segment.text).join('').length).toBeLessThan(25)
})
