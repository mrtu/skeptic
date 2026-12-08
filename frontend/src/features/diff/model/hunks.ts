/**
 * The first line a hunk side covers. Git writes the line before the hunk as the start of an empty
 * side (`@@ -20,0 +21,2 @@`), so an empty side starts one line later.
 */
export function sideStart(start: number, count: number): number {
  return count === 0 ? start + 1 : start
}

/** The first line after a hunk side. */
export function sideEnd(start: number, count: number): number {
  return sideStart(start, count) + count
}
