export const PIPED_API_BASES = [
  'https://api.piped.private.coffee',
  'https://api.piped.projectsegfau.lt',
];

let preferredPipedBase = PIPED_API_BASES[0];

export function getPreferredPipedBase(): string {
  return preferredPipedBase;
}

export async function fetchPipedFromBase<T>(base: string, path: string, timeoutMs = 9000): Promise<T> {
  const res = await fetch(`${base}${path}`, { signal: AbortSignal.timeout(timeoutMs) });
  if (!res.ok) throw new Error(`Piped request failed: ${res.status}`);
  return (await res.json()) as T;
}

export function racePipedJson<T>(
  path: string,
  timeoutMs = 9000,
  hedgeDelayMs = 1200
): Promise<{ data: T; base: string }> {
  const ordered = [
    preferredPipedBase,
    ...PIPED_API_BASES.filter((b) => b !== preferredPipedBase),
  ];
  return new Promise<{ data: T; base: string }>((resolve, reject) => {
    let finished = false;
    let failedCount = 0;
    let startedCount = 0;
    let hedgeTimer: number | undefined;
    const controllers: AbortController[] = [];

    const cleanupTimers = () => {
      if (hedgeTimer !== undefined) {
        window.clearTimeout(hedgeTimer);
        hedgeTimer = undefined;
      }
    };

    const startAt = (i: number) => {
      if (finished || i >= ordered.length || i < startedCount) return;
      startedCount = i + 1;
      const base = ordered[i];
      const controller = new AbortController();
      controllers[i] = controller;
      const reqTimer = window.setTimeout(() => controller.abort(), timeoutMs);
      fetch(`${base}${path}`, { signal: controller.signal })
        .then(async (res) => {
          if (!res.ok) throw new Error(`Piped request failed: ${res.status}`);
          return (await res.json()) as T;
        })
        .then((data) => {
          window.clearTimeout(reqTimer);
          if (finished) return;
          finished = true;
          cleanupTimers();
          preferredPipedBase = base;
          controllers.forEach((c, j) => {
            if (j !== i && c) c.abort();
          });
          resolve({ data, base });
        })
        .catch(() => {
          window.clearTimeout(reqTimer);
          if (finished) return;
          failedCount += 1;
          if (failedCount >= ordered.length) {
            cleanupTimers();
            reject(new Error('All Piped instances are unavailable'));
          } else if (startedCount < ordered.length) {
            cleanupTimers();
            startAt(startedCount);
          }
        });
    };

    startAt(0);
    if (ordered.length > 1) {
      hedgeTimer = window.setTimeout(() => {
        hedgeTimer = undefined;
        startAt(1);
      }, hedgeDelayMs);
    }
  });
}
