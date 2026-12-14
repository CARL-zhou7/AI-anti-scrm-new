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
  const left = tokenize(before ?? '')
  const right = tokenize(after ?? '')
  if (left.length + right.length > MAX_TOKENS) {
    return [
      ...(before ? [{ type: 'del' as const, text: before }] : []),
      ...(after ? [{ type: 'ins' as const, text: after }] : []),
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
  let i = 0, j = 0
  while (i < left.length && j < right.length) {
    if (same(left[i], right[j])) { push('same', left[i]); i += 1; j += 1 }
    else if (table[(i + 1) * columns + j] >= table[i * columns + j + 1]) { push('del', left[i]); i += 1 }
    else { push('ins', right[j]); j += 1 }
  }
  while (i < left.length) { push('del', left[i]); i += 1 }
  while (j < right.length) { push('ins', right[j]); j += 1 }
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
  let offset = 0
  for (const segment of segments) {
    const start = offset, end = offset + segment.text.length
    offset = end
    if (segment.type !== 'same') { merged.push({ ...segment }); continue }
    if (ranges.some(([from, to]) => end > from && start < to)) {
      merged.push({ ...segment })
      continue
    }
    const last = merged[merged.length - 1]
    if (last && last.type === 'same' && last.text.endsWith('…')) continue
    if (last && last.type === 'same') last.text += '…'
    else merged.push({ type: 'same', text: '…' })
  }
  return merged
}
