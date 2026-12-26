/**
 * How the server read a search when a word of it had to be read otherwise than it was
 * typed ("apothacary diarys"): said over what it found, under a head that has the words as
 * they were typed. Nothing when they were taken as they stand.
 */
export function ReadAs({ corrected, className = '' }: { corrected?: string; className?: string }) {
  if (!corrected) return null
  return (
    <p className={'readas ' + className} role="status">
      Showing results for <b>{corrected}</b>
    </p>
  )
}
