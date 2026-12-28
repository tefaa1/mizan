import { infiniteQueryOptions, type InfiniteData, type QueryKey, queryOptions } from '@tanstack/react-query'
import { type ApiOptions, apiGet, asCursorPage, asPage, type CursorPage, type PageResponse, type QueryParams } from '@/lib/api'

/**
 * TanStack Query helpers over the API client. Features keep their query keys in their own `api.ts`
 * (`['ledger', 'journals', filters]`) and build options with these, so every list behaves the same way.
 *
 *   const journals = useInfiniteQuery(cursorQuery(['ledger', 'journals', filters], '/api/journals', { query: filters }))
 *   <DataTable rows={flattenPages(journals.data)} hasMore={journals.hasNextPage} onLoadMore={journals.fetchNextPage} />
 */

/** One GET as query options (the AbortSignal of the query is passed through). */
export function apiQuery<T>(queryKey: QueryKey, path: string, options?: ApiOptions) {
  return queryOptions({
    queryKey,
    queryFn: ({ signal }) => apiGet<T>(path, { ...options, signal }),
  })
}

/** Keyset pagination (`{items, nextCursor}`): the cursor goes in the `cursor` query parameter. */
export function cursorQuery<T>(queryKey: QueryKey, path: string, options: ApiOptions & { cursorParam?: string } = {}) {
  const { cursorParam = 'cursor', query, ...rest } = options
  return infiniteQueryOptions({
    queryKey,
    initialPageParam: null as string | null,
    queryFn: async ({ pageParam, signal }) => {
      const params: QueryParams = { ...query, [cursorParam]: pageParam ?? undefined }
      return asCursorPage(await apiGet<CursorPage<T> | PageResponse<T> | T[]>(path, { ...rest, query: params, signal }))
    },
    getNextPageParam: (last: CursorPage<T>) => last.nextCursor ?? undefined,
  })
}

/** Offset pages (`PageResponse`, 0-based `page`, `size`) loaded one after another, for "Load more" lists. */
export function pagedQuery<T>(queryKey: QueryKey, path: string, options: ApiOptions & { size?: number } = {}) {
  const { size = 50, query, ...rest } = options
  return infiniteQueryOptions({
    queryKey,
    initialPageParam: 0,
    queryFn: async ({ pageParam, signal }) =>
      asPage(await apiGet<PageResponse<T> | T[]>(path, { ...rest, query: { ...query, page: pageParam, size }, signal })),
    getNextPageParam: (last: PageResponse<T>) => ((last.page + 1) * last.size < last.total ? last.page + 1 : undefined),
  })
}

/** All rows of an infinite query, in order. */
export function flattenPages<T>(data: InfiniteData<{ items: T[] }, unknown> | undefined): T[] {
  return data ? data.pages.flatMap((page) => page.items) : []
}

/** Total of a `PageResponse` infinite query (the last page knows it), or undefined for cursor pages. */
export function pagedTotal(data: InfiniteData<PageResponse<unknown>, unknown> | undefined): number | undefined {
  return data?.pages.at(-1)?.total
}
