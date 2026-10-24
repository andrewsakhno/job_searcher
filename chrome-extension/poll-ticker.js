// Dedicated-worker heartbeat for sidepanel.js's MCP debug poll loop. Timers in a hidden/minimized/unfocused
// extension page get throttled by Chrome (down to once a minute after a while), which made every browser_*
// MCP call sit out its full timeout; a dedicated worker's own timers aren't throttled that way, so the
// panel polls off these ticks instead of its own setInterval.
let ticker = null;

self.onmessage = (event) => {
  clearInterval(ticker);
  ticker = setInterval(() => self.postMessage(null), event.data.intervalMs);
};
