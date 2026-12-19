package model

// ProbeRevision is the revision of what the prober (internal/probe) reads of a file and
// the library keeps: each source records the revision that read it (media_sources
// .probe_version). Raise it when the probe reads something new that is stored (a column
// of media_streams or media_sources), and every file read by an older prober, or by an
// older build since, is read again in the background (cmd/roxy, reprobeOlder): no
// forced scan for the owner to remember.
//
//	1: the picture as it is shown (display_width/height), Dolby Vision with nothing under
//	   it (dv_only), a video's field order (migrations 0065, 0066).
//	2: a video's display rate (display_fps, variable_rate; migration 0071).
//	3: a file cut short (media_sources.incomplete, playable_ms; migration 0071).
const ProbeRevision = 3
