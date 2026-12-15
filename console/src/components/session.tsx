"use client";

import { createContext, useContext } from "react";
import type { ReactNode } from "react";
import type { SessionInfo } from "@/lib/types";
import { shortId } from "@/lib/format";

const Ctx = createContext<SessionInfo | null>(null);

export function SessionProvider({ value, children }: { value: SessionInfo; children: ReactNode }) {
  return <Ctx.Provider value={value}>{children}</Ctx.Provider>;
}

export function useSession(): SessionInfo {
  const s = useContext(Ctx);
  if (!s) throw new Error("useSession outside SessionProvider");
  return s;
}

/** A person's name where the console knows it; otherwise a short identifier. Display only. */
export function useActorName() {
  const s = useSession();
  return (id?: string | null): string => {
    if (!id) return "—";
    if (s.directory[id]) return s.directory[id];
    return `Person ${shortId(id)}`;
  };
}

export function Person({ id }: { id?: string | null }) {
  const name = useActorName();
  const s = useSession();
  return (
    <span title={id ?? undefined} data-testid="person">
      {name(id)}
      {id && id === s.actorId ? <span className="ml-1 text-xs text-slate-500">(you)</span> : null}
    </span>
  );
}
