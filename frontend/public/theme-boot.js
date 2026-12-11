// Sets <html data-theme> before the first paint (wave UXa review, UX6-8). A classic external script in index.html's
// head, so it blocks rendering and the strict CSP allows it. Vite bundles every module script into the deferred
// entry, which runs too late. Keep the key, the values and the attribute equal to src/ui/theme.ts, which takes over
// when the app starts.
;(function () {
  var choice = null
  try {
    choice = window.localStorage.getItem('skeptic.theme')
  } catch {
    // Storage unavailable: System
  }
  if (choice !== 'light' && choice !== 'dark') {
    try {
      choice = window.matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light'
    } catch {
      choice = 'light'
    }
  }
  document.documentElement.setAttribute('data-theme', choice)
})()
