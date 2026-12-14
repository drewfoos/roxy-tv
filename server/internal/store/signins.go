package store

// What the sign-in remembers of a token (auth.Service: the device, its user, the profile
// a request names) must be forgotten the moment anything it was read from changes: a
// sign-out, a password change, an account disabled or deleted, a role changed, a profile
// removed, an API key deleted. The store counts those changes. A remembered answer is
// good only for the count it was read at, so the request that follows a change reads the
// database again, whatever the remembering's own time limit says.
//
// EVERY function that writes users, devices, profiles or api_keys calls signInsChanged,
// after its write (a deferred call does). A test reads the store's source and fails on
// one that does not (TestEveryWriteToASignInTableIsCounted). The one exception is
// TouchDevice, which writes only when and from where a device was last seen.

// SignInGeneration is the count of changes to what a sign-in is read from. It only
// grows, and starts over with the server (so does everything remembered).
func (s *Store) SignInGeneration() uint64 { return s.signIns.Load() }

// signInsChanged says that a user, a device, a profile or an API key was written.
func (s *Store) signInsChanged() { s.signIns.Add(1) }
