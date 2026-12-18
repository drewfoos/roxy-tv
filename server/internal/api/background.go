package api

import "context"

// life is the server's own context: it ends when the server stops. Work a request starts
// and that outlives its answer (a scan, a refresh, a sweep) runs on it under safe.Work,
// so a stopping server tells it and waits for it before closing the database. It ran on
// context.Background(), and went on writing into a database being closed.
func (s *Server) life() context.Context {
	if s.base != nil {
		return s.base
	}
	return context.Background()
}
