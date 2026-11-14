"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import { api, ApiError } from "@/lib/api";
import { useNotify } from "@/components/notify";

type Loaded<T> = { key: string | null; run: string | null; data?: T; error?: ApiError };

/**
 * Loads something asynchronously for a key. While a reload is in flight the previous data stays
 * visible (no flicker); switching to a different key never shows the old key's data.
 */
export function useLoader<T>(key: string | null, load: (signal: AbortSignal) => Promise<T>) {
  const [tick, setTick] = useState(0);
  const [state, setState] = useState<Loaded<T>>({ key: null, run: null });
  const loadRef = useRef(load);
  useEffect(() => {
    loadRef.current = load;
  });
  const run = key === null ? null : `${key}#${tick}`;

  useEffect(() => {
    if (key === null) return;
    const ac = new AbortController();
    const mine = `${key}#${tick}`;
    loadRef
      .current(ac.signal)
      .then((data) => setState({ key, run: mine, data }))
      .catch((e) => {
        if (ac.signal.aborted) return;
        setState({ key, run: mine, error: e instanceof ApiError ? e : new ApiError(0, { code: "UNEXPECTED", detail: String(e) }) });
      });
    return () => ac.abort();
  }, [key, tick]);

  const sameKey = state.key === key && key !== null;
  const settled = state.run === run;
  return {
    data: sameKey ? state.data : undefined,
    error: settled ? state.error : undefined,
    loading: key !== null && !settled,
    reload: useCallback(() => setTick((t) => t + 1), []),
  };
}

/** Loads one API resource (`path` starts after /api/v1), or nothing while `path` is null. */
export function useApi<T>(path: string | null) {
  return useLoader<T>(path, (signal) => api<T>(path as string, { signal }));
}

/** Runs a state-changing call, keeps the refusal visible in the form and in a notice. */
export function useMutation() {
  const notify = useNotify();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<ApiError | null>(null);

  const run = useCallback(
    async <R,>(fn: () => Promise<R>, success?: string): Promise<R | undefined> => {
      setBusy(true);
      setError(null);
      try {
        const r = await fn();
        if (success) notify.success(success);
        return r;
      } catch (e) {
        const err = e instanceof ApiError ? e : new ApiError(0, { code: "UNEXPECTED", detail: String(e) });
        setError(err);
        notify.error(err);
        return undefined;
      } finally {
        setBusy(false);
      }
    },
    [notify],
  );

  return { run, busy, error, clear: () => setError(null) };
}
