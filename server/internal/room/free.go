package room

// Free is how many bytes the disk of dir has free for this user; known is false when it
// cannot be told (a folder that is not there, a system that does not say).
func Free(dir string) (free int64, known bool) { return freeIn(dir) }
