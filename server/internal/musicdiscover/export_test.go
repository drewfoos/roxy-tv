package musicdiscover

import "context"

// Tidy runs the daily tidying now (tests).
func Tidy(s *Service, ctx context.Context) { s.tidy(ctx) }
