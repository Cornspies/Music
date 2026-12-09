"use client"

import type { Track } from "@/lib/types"
import { TrackRow } from "@/components/music/TrackRow"

interface TrackListProps {
  tracks: Track[]
  limit?: number
}

export function TrackList({
  tracks,
  limit,
}: TrackListProps) {
  if (tracks.length === 0) {
    return (
      <div className="flex flex-col items-center justify-center gap-2 rounded-xl border border-dashed border-zinc-800 px-6 py-12 text-center" />
    )
  }

  const visible = limit ? tracks.slice(0, limit) : tracks

  return (
    <div role="list" aria-label="Tracks" className="flex flex-col">
      {visible.map((track, i) => (
        <TrackRow
          key={`${track.id}-${i}`}
          track={track}
          index={i}
          contextQueue={tracks}
        />
      ))}
    </div>
  )
}
