/** 中文按字、拉丁按词切分，用于评议差异的词级对照展示。 */
export type DiffSegment = { type: 'same' | 'del' | 'ins'; text: string }

const MAX_TOKENS = 1500

function tokenize(value: string): string[] {
  const tokens: string[] = []
  const pattern = /[\u3400-\u9fff]|[A-Za-z0-9]+|\s+|[^\sA-Za-z0-9\u3400-\u9fff]/g
  for (const match of value.matchAll(pattern)) tokens.push(match[0])
  return tokens
}

function same(a: string, b: string): boolean {
  return a === b || (/\s/.test(a) && /\s/.test(b))
}

/**
 * 返回词级差异片段：same 为保留上下文，del 为删除，ins 为新增。
 * 超长文本退化为整段对照，避免浏览器卡顿。
 */
export function wordDiff(before: string | null | undefined, after: string | null | undefined): DiffSegment[] {
  const originalLeft = tokenize(before ?? '')
  const originalRight = tokenize(after ?? '')
  let prefix = 0, suffix = 0
  while (prefix < originalLeft.length && prefix < originalRight.length && same(originalLeft[prefix], originalRight[prefix])) prefix++
  while (suffix < originalLeft.length - prefix && suffix < originalRight.length - prefix
    && same(originalLeft[originalLeft.length - suffix - 1], originalRight[originalRight.length - suffix - 1])) suffix++
  const prefixText = originalLeft.slice(0, prefix).join('')
  const suffixText = suffix ? originalLeft.slice(-suffix).join('') : ''
  const left = originalLeft.slice(prefix, originalLeft.length - suffix)
  const right = originalRight.slice(prefix, originalRight.length - suffix)
  if (left.length + right.length > MAX_TOKENS) {
    return [
      ...(prefixText ? [{ type: 'same' as const, text: prefixText }] : []),
      ...(left.length ? [{ type: 'del' as const, text: left.join('') }] : []),
      ...(right.length ? [{ type: 'ins' as const, text: right.join('') }] : []),
      ...(suffixText ? [{ type: 'same' as const, text: suffixText }] : []),
    ]
  }
  const rows = left.length + 1, columns = right.length + 1
  const table = new Int32Array(rows * columns)
  for (let i = left.length - 1; i >= 0; i -= 1) {
    for (let j = right.length - 1; j >= 0; j -= 1) {
      table[i * columns + j] = same(left[i], right[j])
        ? table[(i + 1) * columns + j + 1] + 1
        : Math.max(table[(i + 1) * columns + j], table[i * columns + j + 1])
    }
  }
  const segments: DiffSegment[] = []
  const push = (type: DiffSegment['type'], text: string) => {
    const last = segments[segments.length - 1]
    if (last && last.type === type) last.text += text
    else segments.push({ type, text })
  }
  if (prefixText) push('same', prefixText)
  let i = 0, j = 0
  while (i < left.length && j < right.length) {
    if (same(left[i], right[j])) { push('same', left[i]); i += 1; j += 1 }
    else if (table[(i + 1) * columns + j] >= table[i * columns + j + 1]) { push('del', left[i]); i += 1 }
    else { push('ins', right[j]); j += 1 }
  }
  while (i < left.length) { push('del', left[i]); i += 1 }
  while (j < right.length) { push('ins', right[j]); j += 1 }
  if (suffixText) push('same', suffixText)
  return segments
}

/** 折叠展示：把远离变化点的长段相同文本替换成省略号，保留变化附近上下文。 */
export function condenseSegments(segments: DiffSegment[], context = 14): DiffSegment[] {
  const ranges: Array<[number, number]> = []
  let consumed = 0
  for (const segment of segments) {
    if (segment.type !== 'same') ranges.push([Math.max(0, consumed - context), consumed + segment.text.length + context])
    consumed += segment.text.length
  }
  const merged: DiffSegment[] = []
  const appendSame = (text: string) => {
    if (!text) return
    const last = merged[merged.length - 1]
    if (last?.type === 'same') {
      if (text !== '…' || !last.text.endsWith('…')) last.text += text
    } else merged.push({ type: 'same', text })
  }
  let offset = 0
  for (const segment of segments) {
    const start = offset, end = offset + segment.text.length
    offset = end
    if (segment.type !== 'same') { merged.push({ ...segment }); continue }
    let cursor = start
    for (const [from, to] of ranges) {
      const left = Math.max(start, from, cursor), right = Math.min(end, to)
      if (right <= left) continue
      if (left > cursor) appendSame('…')
      appendSame(segment.text.slice(left - start, right - start))
      cursor = right
    }
    if (cursor < end) appendSame('…')
  }
  return merged
}
