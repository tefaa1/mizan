import { useEffect } from 'react'

const APP_NAME = 'Mizan'

/** Sets `<title>` to "<page> · Mizan" while the component is mounted. */
export function useDocumentTitle(title: string | undefined): void {
  useEffect(() => {
    if (!title) return
    const previous = document.title
    document.title = `${title} · ${APP_NAME}`
    return () => {
      document.title = previous
    }
  }, [title])
}
