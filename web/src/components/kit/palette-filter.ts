/**
 * Matching for the command palette. Every typed word has to start a word of the item's label or keywords
 * (or, failing that, appear inside one). cmdk's default fuzzy score lets scattered letters match, so typing
 * "hana" also matched "Reset demo" through "fresh sandbox start over"; and since cmdk keeps groups in
 * declaration order, that item came first and Enter opened the reset dialog instead of switching persona.
 *
 * Scores: a match on the label's first word ranks highest, then later label words, then keywords,
 * then substrings. 0 hides the item.
 */
const WORD_BREAK = /[\s\-_.:/·,]+/u

export function paletteFilter(value: string, search: string, keywords: readonly string[] = []): number {
  const terms = words(search)
  if (terms.length === 0) return 1
  const labelWords = words(value)
  const keywordWords = keywords.flatMap(words)
  let score = 1
  for (const term of terms) {
    score *= termScore(term, labelWords, keywordWords)
    if (score === 0) return 0
  }
  return score
}

function termScore(term: string, labelWords: readonly string[], keywordWords: readonly string[]): number {
  const labelIndex = labelWords.findIndex((word) => word.startsWith(term))
  if (labelIndex === 0) return 1
  if (labelIndex > 0) return 0.9
  if (keywordWords.some((word) => word.startsWith(term))) return 0.6
  if (labelWords.some((word) => word.includes(term))) return 0.4
  if (keywordWords.some((word) => word.includes(term))) return 0.2
  return 0
}

/** Lower-cased words without diacritics (Latin accents and Arabic harakat alike). */
function words(text: string): string[] {
  return text
    .normalize('NFKD')
    .replace(/\p{M}/gu, '')
    .toLowerCase()
    .split(WORD_BREAK)
    .filter(Boolean)
}
