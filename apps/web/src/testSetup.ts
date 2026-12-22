// Run before every test file (vite.config.ts).
//
// jsdom answers media queries since version 31.1, always with "no": less motion is not asked
// for, so everything that slides or fades away would do so in the tests, and a panel just
// closed would still be there when the test looks. Here a page cannot ask, and nothing
// moves (music/motion.ts); a test about motion, or about a phone's width, puts an answer of
// its own in (`vi.stubGlobal('matchMedia', …)`).
if (typeof window !== 'undefined') Reflect.deleteProperty(window, 'matchMedia')

export {}
