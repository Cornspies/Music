import { Channel, invoke } from "@tauri-apps/api/core"
import type { Track } from "@/lib/types"
import { useAuthStore } from "@/stores/auth"
import { apiUrl, isDesktop, resetLocalCovers, setLocalCover } from "@/lib/desktop"

const OFFLINE_CACHE = "music-offline-v1"

const audioKey = (id: string) => `/offline/audio/${id}`
const coverKey = (id: string) => `/offline/cover/${id}`
const metaKey = (id: string) => `/offline/meta/${id}`

export function offlineSupported(): boolean {
  if (isDesktop) return true
  return typeof window !== "undefined" && "caches" in window
}

function newestFirst(tracks: Track[]): Track[] {
  return tracks.sort((a, b) => (b.updatedAt ?? "").localeCompare(a.updatedAt ?? ""))
}

async function listOnDisk(): Promise<Track[]> {
  const metas = await invoke<string[]>("offline_list").catch(() => [] as string[])
  const tracks = metas.flatMap((meta) => {
    try {
      return [JSON.parse(meta) as Track]
    } catch {
      return []
    }
  })
  resetLocalCovers(tracks.filter((t) => t.hasCover).map((t) => t.id))
  void fetchMissingThumbs()
  return newestFirst(tracks)
}

const LOCAL_THUMB_SIZE = 256
let thumbsChecked = false

async function fetchMissingThumbs(): Promise<void> {
  const token = useAuthStore.getState().token
  if (thumbsChecked || !token) return
  thumbsChecked = true
  const ids = await invoke<string[]>("offline_missing_thumbs").catch(() => [] as string[])
  for (const id of ids) {
    try {
      await invoke("offline_thumb", {
        id,
        url: apiUrl(`/api/tracks/${id}/cover?size=${LOCAL_THUMB_SIZE}`),
        auth: `Bearer ${token}`,
      })
    } catch (err) {
      if (typeof err === "string" && err.startsWith("Download failed")) continue
      thumbsChecked = false
      return
    }
  }
}

async function downloadToDisk(track: Track, meta: string, onProgress?: DownloadProgress, signal?: AbortSignal): Promise<void> {
  const token = useAuthStore.getState().token
  if (!token) throw new Error("Not signed in.")
  const progress = new Channel<{ loaded: number; total: number }>()
  progress.onmessage = ({ loaded, total }) => onProgress?.(loaded, total)
  const cancel = () => {
    invoke("offline_cancel", { id: track.id }).catch(() => {})
  }
  signal?.addEventListener("abort", cancel)
  try {
    await invoke("offline_download", {
      id: track.id,
      url: apiUrl(`/api/tracks/${track.id}/stream?version=compatible`),
      coverUrl: track.hasCover ? apiUrl(`/api/tracks/${track.id}/cover`) : null,
      thumbUrl: track.hasCover ? apiUrl(`/api/tracks/${track.id}/cover?size=${LOCAL_THUMB_SIZE}`) : null,
      auth: `Bearer ${token}`,
      meta,
      progress,
    })
  } catch (err) {
    if (signal?.aborted) throw new DOMException("Download cancelled", "AbortError")
    throw new Error(typeof err === "string" ? err : "Download failed")
  } finally {
    signal?.removeEventListener("abort", cancel)
  }
  if (track.hasCover) setLocalCover(track.id, true)
}

function storesCompatibleCopy(track: Track): boolean {
  if (isDesktop) return true
  if (!track.hasCompatible || typeof document === "undefined") return false
  return document.createElement("audio").canPlayType(track.mimeType) === ""
}

export function offlineAudioChanged(saved: Track, fresh: Track): boolean {
  if (saved.fileSize !== fresh.fileSize || saved.mimeType !== fresh.mimeType) return true
  if (!storesCompatibleCopy(saved) && !storesCompatibleCopy(fresh)) return false
  return saved.compatibleFileSize !== fresh.compatibleFileSize
}

async function openCache(): Promise<Cache | null> {
  if (!offlineSupported()) return null
  try {
    return await caches.open(OFFLINE_CACHE)
  } catch {
    return null
  }
}

export async function listOfflineTracks(): Promise<Track[]> {
  if (isDesktop) return listOnDisk()
  const cache = await openCache()
  if (!cache) return []
  const keys = await cache.keys()
  const tracks: Track[] = []
  for (const req of keys) {
    const path = new URL(req.url).pathname
    if (!path.startsWith("/offline/meta/")) continue
    const res = await cache.match(req)
    if (!res) continue
    try {
      tracks.push((await res.json()) as Track)
    } catch {}
  }
  return newestFirst(tracks)
}

export async function offlineBytesUsed(): Promise<number> {
  if (isDesktop) return invoke<number>("offline_usage").catch(() => 0)
  const cache = await openCache()
  if (!cache) return 0
  let total = 0
  for (const req of await cache.keys()) {
    if (!new URL(req.url).pathname.startsWith("/offline/audio/")) continue
    const res = await cache.match(req)
    const len = res?.headers.get("Content-Length")
    if (len) total += Number(len)
  }
  return total
}

type DownloadProgress = (loaded: number, total: number) => void

// Returns the track as it is listed among the downloads, and the size of its
// audio where that is known.
export async function downloadTrackOffline(
  track: Track,
  onProgress?: DownloadProgress,
  signal?: AbortSignal
): Promise<{ stored: Track; bytes: number | null }> {
  if (isDesktop) {
    const stored = { ...track, updatedAt: new Date().toISOString() }
    await downloadToDisk(track, JSON.stringify(stored), onProgress, signal)
    return { stored, bytes: null }
  }
  const cache = await openCache()
  if (!cache) throw new Error("Offline storage isn't available in this browser.")
  const token = useAuthStore.getState().token
  if (!token) throw new Error("Not signed in.")
  const headers = { Authorization: `Bearer ${token}` }

  const probe = typeof document !== "undefined" ? document.createElement("audio") : null
  const useCompatible = Boolean(track.hasCompatible && probe && probe.canPlayType(track.mimeType) === "")
  const path = `/api/tracks/${track.id}/stream${useCompatible ? "?version=compatible" : ""}`

  const res = await fetch(apiUrl(`${path}${path.includes("?") ? "&" : "?"}offline=bypass`), { headers, signal })
  if (!res.ok || !res.body) throw new Error(`Download failed (${res.status})`)
  const contentType = res.headers.get("Content-Type") ?? (useCompatible ? "audio/mp4" : track.mimeType)
  const total = Number(res.headers.get("Content-Length") ?? 0)

  const reader = res.body.getReader()
  const chunks: BlobPart[] = []
  let loaded = 0
  for (;;) {
    const { done, value } = await reader.read()
    if (done) break
    chunks.push(value)
    loaded += value.byteLength
    onProgress?.(loaded, total)
  }
  const blob = new Blob(chunks, { type: contentType })
  await cache.put(
    audioKey(track.id),
    new Response(blob, {
      headers: { "Content-Type": contentType, "Content-Length": String(blob.size) },
    })
  )

  if (track.hasCover) {
    try {
      const cover = await fetch(apiUrl(`/api/tracks/${track.id}/cover?offline=bypass`), { headers, signal })
      if (cover.ok) {
        const b = await cover.blob()
        await cache.put(
          coverKey(track.id),
          new Response(b, { headers: { "Content-Type": b.type || "image/jpeg", "Content-Length": String(b.size) } })
        )
      }
    } catch {}
  }

  const stored = { ...track, updatedAt: new Date().toISOString() }
  await cache.put(
    metaKey(track.id),
    new Response(JSON.stringify(stored), {
      headers: { "Content-Type": "application/json" },
    })
  )
  return { stored, bytes: blob.size }
}

let metaWrites: Promise<unknown> = Promise.resolve()

function inOrder<T>(task: () => Promise<T>): Promise<T> {
  const run = metaWrites.then(task)
  metaWrites = run.catch(() => {})
  return run
}

export function updateOfflineTrack(track: Track): Promise<void> {
  if (isDesktop) return invoke<void>("offline_update", { id: track.id, meta: JSON.stringify(track) })
  return inOrder(async () => {
    const cache = await openCache()
    if (!cache || !(await cache.match(metaKey(track.id))) || !(await cache.match(audioKey(track.id)))) return
    await cache.put(
      metaKey(track.id),
      new Response(JSON.stringify(track), { headers: { "Content-Type": "application/json" } })
    )
  })
}

export function removeTrackOffline(id: string): Promise<void> {
  if (isDesktop) {
    setLocalCover(id, false)
    return invoke<void>("offline_remove", { id })
  }
  return inOrder(async () => {
    const cache = await openCache()
    if (!cache) return
    await Promise.all([cache.delete(audioKey(id)), cache.delete(coverKey(id)), cache.delete(metaKey(id))])
  })
}

export async function clearOffline(): Promise<void> {
  if (isDesktop) {
    resetLocalCovers([])
    await invoke("offline_clear").catch(() => {})
    return
  }
  if (!offlineSupported()) return
  try {
    await caches.delete(OFFLINE_CACHE)
  } catch {}
}

export async function requestPersistentStorage(): Promise<boolean> {
  if (isDesktop) return true
  try {
    if (navigator.storage?.persist) return await navigator.storage.persist()
  } catch {}
  return false
}
