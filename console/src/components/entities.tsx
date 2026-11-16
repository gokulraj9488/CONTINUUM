"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { Building2, KeyRound, Lock, User } from "lucide-react";
import { api } from "@/lib/api";
import { shortId } from "@/lib/format";
import type { EntityFacts } from "@/lib/types";

export type Resolved = { label: string; type?: string; restricted?: boolean };

// One lookup per entity for the life of the page. Reading an entity's facts needs the memory read
// permission; people without it simply see a short identifier, which is what the backend allows.
const cache = new Map<string, Promise<Resolved>>();

function resolve(id: string): Promise<Resolved> {
  let p = cache.get(id);
  if (!p) {
    p = api<EntityFacts>(`/memory/entities/${id}/facts`)
      .then((f) => {
        const pick = (pred: string) => f.entries.find((e) => e.predicate === pred)?.effective;
        // A person's or account's name, or what governance records are known by (names, titles,
        // identifiers). These are the entity's own recorded attributes, read with the person's rights.
        const name = pick("display_name") ?? pick("account_identifier") ?? pick("name") ?? pick("title") ?? pick("identifier");
        const type = f.entries[0]?.effective?.subjectType;
        const text = name ? (JSON.parse(name.valueJson) as string) : undefined;
        return { label: text ?? `${type ?? "Entity"} ${shortId(id)}`, type };
      })
      .catch(() => ({ label: `Entity ${shortId(id)}`, restricted: true }));
    cache.set(id, p);
  }
  return p;
}

/** Names and kinds of several entities, as far as the signed-in person is allowed to read them. */
export function useEntities(ids: string[]): Record<string, Resolved> {
  const [map, setMap] = useState<Record<string, Resolved>>({});
  const key = ids.join(",");
  useEffect(() => {
    let live = true;
    for (const id of key.split(",").filter(Boolean)) {
      void resolve(id).then((r) => live && setMap((m) => (m[id] ? m : { ...m, [id]: r })));
    }
    return () => {
      live = false;
    };
  }, [key]);
  return map;
}

/** An entity's name that opens its page in organisational memory (not for use inside another link). */
export function EntityLink({ id }: { id: string }) {
  return (
    <Link href={`/memory/${id}`} className="text-indigo-700 hover:underline" data-testid="entity-link" onClick={(e) => e.stopPropagation()}>
      <EntityLabel id={id} />
    </Link>
  );
}

export function EntityLabel({ id }: { id: string }) {
  const r = useEntities([id])[id];
  const Icon = r?.restricted ? Lock : r?.type?.includes("ACCOUNT") ? KeyRound : r?.type === "PERSON" ? User : Building2;
  return (
    <span
      title={r?.restricted ? `${id}: your role cannot read this record` : id}
      data-testid="entity"
      className="inline-flex items-center gap-1.5"
    >
      <Icon className="h-3.5 w-3.5 text-slate-400" />
      {r ? r.label : <span className="text-slate-400">…</span>}
    </span>
  );
}
