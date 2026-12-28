import { basename, extname } from 'node:path'
import type { Locator, Page } from '@playwright/test'
import type { FilePart, MizanApi } from './api'

const MIME_TYPES: Readonly<Record<string, string>> = {
  '.csv': 'text/csv',
  '.xlsx': 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
  '.sta': 'text/plain',
  '.mt940': 'text/plain',
  '.txt': 'text/plain',
  '.json': 'application/json',
  '.pdf': 'application/pdf',
}

/** A MIME type from the file name, for uploads where the server sniffs content anyway. */
export function mimeTypeOf(fileName: string): string {
  return MIME_TYPES[extname(fileName).toLowerCase()] ?? 'application/octet-stream'
}

/**
 * A sample file of the seed story, downloaded from `GET /api/demo/files/{name}` (SPEC 6.3) into memory, ready for
 * `uploadFile` or `api.upload`. The name is kept exactly as the story uses it, so dedupe and business keys behave as
 * in the demo.
 */
export async function demoFile(mz: MizanApi, name: string): Promise<FilePart> {
  const file = await mz.download(`/api/demo/files/${encodeURIComponent(name)}`)
  const mimeType = file.mimeType === 'application/octet-stream' ? mimeTypeOf(name) : file.mimeType
  return { name, mimeType, buffer: file.buffer }
}

export type UploadSource = string | FilePart

/**
 * Puts files into the upload control with test id `testId`: either the `<input type="file">` itself, a container with
 * one inside (a drop zone), or a button that opens the file chooser. `file` is a path on disk or an in-memory file
 * such as `demoFile` returns.
 */
export async function uploadFile(page: Page, testId: string | RegExp, file: UploadSource | readonly UploadSource[]): Promise<void> {
  const payload = inputFiles(file)
  const target = page.getByTestId(testId)
  const input = await fileInputOf(target)
  if (input) {
    await input.setInputFiles(payload)
    return
  }
  const [chooser] = await Promise.all([page.waitForEvent('filechooser'), target.click()])
  await chooser.setFiles(payload)
}

type InputFiles = Parameters<Locator['setInputFiles']>[0]

/** Playwright takes either paths or in-memory payloads, not a mix of both. */
function inputFiles(file: UploadSource | readonly UploadSource[]): InputFiles {
  const files: readonly UploadSource[] = Array.isArray(file) ? file : [file as UploadSource]
  const paths = files.filter((entry): entry is string => typeof entry === 'string')
  if (paths.length === files.length) return paths
  if (paths.length > 0) throw new TypeError('uploadFile takes either paths or in-memory files, not both')
  return files.map((entry) => {
    const part = entry as FilePart
    return { name: part.name, mimeType: part.mimeType, buffer: part.buffer }
  })
}

async function fileInputOf(target: Locator): Promise<Locator | undefined> {
  const isInput = await target.evaluate((element) => element instanceof HTMLInputElement && element.type === 'file')
  if (isInput) return target
  const inner = target.locator('input[type="file"]')
  return (await inner.count()) > 0 ? inner.first() : undefined
}

/** File name of a path or in-memory file, for messages. */
export function fileNameOf(source: UploadSource): string {
  return typeof source === 'string' ? basename(source) : source.name
}
