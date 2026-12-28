/**
 * jsdom helpers for component tests (files start with `// @vitest-environment jsdom`).
 * jsdom has no layout: the virtualized DataTable needs a viewport size and a working scrollTo.
 */
type Restore = () => void

/**
 * Gives every element a fixed client size, a tall scrollable content height and a scrollTop that scrollTo moves (with a
 * scroll event), which is all TanStack Virtual reads.
 */
export function stubLayout({ width = 800, height = 360, contentHeight = 100_000 }: { width?: number; height?: number; contentHeight?: number } = {}): Restore {
  const proto = HTMLElement.prototype as HTMLElement & { __scrollTop?: number }
  const saved = {
    clientWidth: Object.getOwnPropertyDescriptor(HTMLElement.prototype, 'clientWidth'),
    clientHeight: Object.getOwnPropertyDescriptor(HTMLElement.prototype, 'clientHeight'),
    scrollTop: Object.getOwnPropertyDescriptor(Element.prototype, 'scrollTop'),
    scrollHeight: Object.getOwnPropertyDescriptor(Element.prototype, 'scrollHeight'),
    scrollTo: proto.scrollTo,
  }
  Object.defineProperty(HTMLElement.prototype, 'clientWidth', { configurable: true, get: () => width })
  Object.defineProperty(HTMLElement.prototype, 'clientHeight', { configurable: true, get: () => height })
  Object.defineProperty(Element.prototype, 'scrollHeight', { configurable: true, get: () => contentHeight })
  Object.defineProperty(Element.prototype, 'scrollTop', {
    configurable: true,
    get(this: { __scrollTop?: number }) {
      return this.__scrollTop ?? 0
    },
    set(this: { __scrollTop?: number }, value: number) {
      this.__scrollTop = value
    },
  })
  proto.scrollTo = function scrollTo(this: HTMLElement, options?: ScrollToOptions | number, y?: number) {
    const top = typeof options === 'number' ? (y ?? 0) : (options?.top ?? this.scrollTop)
    this.scrollTop = top
    this.dispatchEvent(new Event('scroll'))
  } as typeof proto.scrollTo
  return () => {
    for (const [name, descriptor] of [
      ['clientWidth', saved.clientWidth],
      ['clientHeight', saved.clientHeight],
    ] as const) {
      if (descriptor) Object.defineProperty(HTMLElement.prototype, name, descriptor)
      else delete (HTMLElement.prototype as unknown as Record<string, unknown>)[name]
    }
    if (saved.scrollTop) Object.defineProperty(Element.prototype, 'scrollTop', saved.scrollTop)
    if (saved.scrollHeight) Object.defineProperty(Element.prototype, 'scrollHeight', saved.scrollHeight)
    proto.scrollTo = saved.scrollTo
  }
}

/** matchMedia for prefers-reduced-motion (jsdom has none). */
export function stubReducedMotion(reduce: boolean): Restore {
  const saved = window.matchMedia
  window.matchMedia = ((query: string) => ({
    matches: reduce && query.includes('prefers-reduced-motion: reduce'),
    media: query,
    onchange: null,
    addEventListener: () => undefined,
    removeEventListener: () => undefined,
    addListener: () => undefined,
    removeListener: () => undefined,
    dispatchEvent: () => false,
  })) as typeof window.matchMedia
  return () => {
    window.matchMedia = saved
  }
}

/** The text a screen reader gets from the visually hidden parts of an element. */
export function srText(element: Element): string {
  return Array.from(element.querySelectorAll('.sr-only'))
    .map((node) => node.textContent ?? '')
    .join(' ')
    .trim()
}
