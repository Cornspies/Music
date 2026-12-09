import { albumArtistOf, artistKey, splitArtists } from "@/lib/format"
import type { Album, Artist, SearchResults, Track } from "@/lib/types"

const SECTION_LIMIT = 25

const byText = (a: string, b: string) => {
  const x = a.toLowerCase()
  const y = b.toLowerCase()
  return x < y ? -1 : x > y ? 1 : 0
}

export function searchDownloads(query: string, tracks: Track[]): SearchResults {
  const q = query.trim().toLowerCase()
  if (!q) return { tracks: [], tracksTotal: 0, albums: [], artists: [], playlists: [] }
  const hit = (s: string | undefined) => (s ?? "").toLowerCase().includes(q)

  const found = tracks
    .filter((t) => hit(t.title) || hit(t.artist) || hit(t.album) || hit(t.genre))
    .sort((a, b) => b.plays - a.plays || -byText(a.createdAt, b.createdAt))

  const groups = new Map<string, Track[]>()
  for (const t of tracks) {
    const key = JSON.stringify([t.album || "Unknown Album", albumArtistOf(t)])
    const list = groups.get(key)
    if (list) list.push(t)
    else groups.set(key, [t])
  }
  const albums: Album[] = []
  for (const list of groups.values()) {
    const name = list[0].album || "Unknown Album"
    const artist = albumArtistOf(list[0])
    if (!hit(name) && !hit(artist) && !list.some((t) => hit(t.artist))) continue
    const cover = list.filter((t) => t.hasCover).sort((a, b) => byText(a.createdAt, b.createdAt))[0]
    albums.push({
      name,
      artist,
      trackCount: list.length,
      totalDuration: list.reduce((sum, t) => sum + t.duration, 0),
      hasCover: Boolean(cover),
      coverTrackId: cover?.id ?? "",
    })
  }
  albums.sort((a, b) => byText(a.name, b.name))

  const wanted = artistKey(q)
  const tallies = new Map<string, { spellings: Map<string, number>; trackCount: number; totalDuration: number }>()
  for (const t of tracks) {
    const names = splitArtists(t.artist)
    for (const name of names.length > 0 ? names : ["Unknown Artist"]) {
      const key = artistKey(name)
      if (!key.includes(wanted)) continue
      let tally = tallies.get(key)
      if (!tally) {
        tally = { spellings: new Map(), trackCount: 0, totalDuration: 0 }
        tallies.set(key, tally)
      }
      tally.trackCount++
      tally.totalDuration += t.duration
      tally.spellings.set(name, (tally.spellings.get(name) ?? 0) + 1)
    }
  }
  const artists: Artist[] = [...tallies.values()]
    .map(({ spellings, trackCount, totalDuration }) => ({
      name: [...spellings].reduce((best, next) => (next[1] > best[1] ? next : best))[0],
      trackCount,
      totalDuration,
    }))
    .sort((a, b) => byText(a.name, b.name))

  return {
    tracks: found,
    tracksTotal: found.length,
    albums: albums.slice(0, SECTION_LIMIT),
    artists: artists.slice(0, SECTION_LIMIT),
    playlists: [],
  }
}
