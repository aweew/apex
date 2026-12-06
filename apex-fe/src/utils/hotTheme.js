/**
 * 主线题材展示：优先 hotThemeItems（含涨幅），兼容旧 hotThemes 字符串列表
 */

/**
 * 结果型情绪板（与后端 MainlineBoardRules 对齐，前端兜底过滤）
 */
export function isOutcomeBoard(name) {
  if (!name || !String(name).trim()) return true
  const n = String(name).trim()
  if (n.startsWith('昨日')) return true
  if ((n.startsWith('最近') || n.startsWith('近期'))
      && (n.includes('板') || n.includes('涨停') || n.includes('振幅'))) {
    return true
  }
  if (n.startsWith('今日')
      && (n.includes('涨停') || n.includes('连板') || n.includes('首板')
          || n.includes('打板') || n.includes('跌停') || n.includes('振幅')
          || n.includes('多板') || n.includes('炸板') || n.includes('一字'))) {
    return true
  }
  const keywords = [
    '昨日连板', '昨日涨停', '昨日高振幅', '最近多板', '近期多板',
    '含一字', '炸板', '连板天梯', '涨停天梯', '多板', '高振幅', '振幅',
    '曾涨停', '曾连板', '空间板', '卡位板', '弱转强', '反包',
    '一字板', '连板', '涨停', '首板', '打板', '跌停',
  ]
  return keywords.some((k) => n.includes(k))
}

export function isConceptBoard(name, boardType = 'CONCEPT') {
  if (boardType !== 'CONCEPT' || isOutcomeBoard(name)) return false
  const n = String(name).trim()
  const styleKeywords = [
    '风格', 'ST股', '重仓', '成份', '成分', '新高', '新低', '低价股', '高价股',
    '百元股', '超跌股', '热股', '密集调研', '摘帽', '融资融券', '沪股通', '深股通',
    '北向资金', '机构持股', '社保持股', '养老金', 'QFII', 'MSCI', '富时罗素',
    '破净股', '高股息', '绩优股', '蓝筹股', '大盘股', '中盘股', '小盘股',
    '预增', '预亏', '高送转', '股权激励', 'AH股',
  ]
  return !styleKeywords.some((keyword) => n.includes(keyword))
}

/**
 * @param {number|string|null|undefined} pctChg
 * @returns {{ sign: string, abs: string, text: string, dir: ''|'up'|'down' }|null}
 */
export function formatHotThemePct(pctChg) {
  if (pctChg == null || pctChg === '') return null
  const n = Number(pctChg)
  if (Number.isNaN(n)) return null
  const abs = Math.abs(n).toFixed(2)
  const sign = n > 0 ? '+' : n < 0 ? '\u2212' : ''
  const dir = n > 0 ? 'up' : n < 0 ? 'down' : ''
  return {
    sign,
    abs,
    text: `${sign}${abs}%`,
    dir,
  }
}

export function formatHotThemeLabel(item) {
  if (item == null) return ''
  if (typeof item === 'string') return item
  const name = item.name || ''
  const pct = formatHotThemePct(item.pctChg)
  if (!pct) return name
  return `${name} ${pct.text}`
}

/**
 * @param {{ hotThemeItems?: Array, hotThemes?: string[] }|null|undefined} source
 * @returns {{ code: string, name: string, boardType: string, pctChg: number|null, sign: string, abs: string, pctText: string, pctDir: string, label: string, key: string, pctChg5d: number|null, status: string, statusLabel: string, limitUpCount: number|null, leader: object|null, limitUpStocks: object[], myStocks: object[] }[]}
 */
export function normalizeHotThemes(source) {
  const items = source?.hotThemeItems
  if (Array.isArray(items) && items.length) {
    return items
      .filter((it) => it && isConceptBoard(it.name, it.boardType || 'CONCEPT'))
      .map((it) => {
        const pct = formatHotThemePct(it.pctChg)
        return {
          code: String(it.code || ''),
          name: it.name,
          boardType: it.boardType || 'CONCEPT',
          pctChg: it.pctChg == null || it.pctChg === '' ? null : Number(it.pctChg),
          sign: pct?.sign || '',
          abs: pct?.abs || '',
          pctText: pct?.text || '',
          pctDir: pct?.dir || '',
          label: formatHotThemeLabel(it),
          key: it.name,
          pctChg5d: it.pctChg5d == null || it.pctChg5d === '' ? null : Number(it.pctChg5d),
          status: it.status || '',
          statusLabel: it.statusLabel || '',
          limitUpCount: it.limitUpCount == null ? null : Number(it.limitUpCount),
          leader: it.leader || null,
          limitUpStocks: Array.isArray(it.limitUpStocks) ? it.limitUpStocks : [],
          myStocks: Array.isArray(it.myStocks) ? it.myStocks : [],
        }
      })
  }
  const names = source?.hotThemes || []
  return names
    .filter((name) => isConceptBoard(name))
    .map((name) => ({
      code: '',
      name,
      boardType: 'CONCEPT',
      pctChg: null,
      sign: '',
      abs: '',
      pctText: '',
      pctDir: '',
      label: String(name),
      key: String(name),
      pctChg5d: null,
      status: '',
      statusLabel: '',
      limitUpCount: null,
      leader: null,
      limitUpStocks: [],
      myStocks: [],
    }))
}
