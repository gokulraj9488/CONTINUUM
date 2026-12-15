import { api } from "@/lib/api";

/** Media types CONTINUUM keeps for evidence (FR-M-11); the backend checks each against the bytes. */
export const RETAINED_TYPES: Record<string, string> = {
  "application/pdf": "pdf",
  "image/png": "png",
  "image/jpeg": "jpg",
  "text/plain": "txt",
  "text/csv": "csv",
  "application/json": "json",
};

/** The backend's default limit for one item (4 MiB). */
export const MAX_RETAINED_BYTES = 4 * 1024 * 1024;

/** A file as base64, without the data-URL prefix. */
export function fileToBase64(file: File): Promise<string> {
  return new Promise((resolve, reject) => {
    const r = new FileReader();
    r.onerror = () => reject(r.error ?? new Error("The file could not be read"));
    r.onload = () => {
      const s = String(r.result);
      resolve(s.slice(s.indexOf(",") + 1));
    };
    r.readAsDataURL(file);
  });
}

type ContentView = { evidenceId: string; title?: string; contentType: string; sizeBytes: number; sha256: string; hashVerified: boolean; contentBase64: string };

/**
 * Downloads retained evidence. The backend re-verifies the bytes against their recorded SHA-256
 * before returning them and audits the read; altered, erased or reference-only evidence is refused
 * (the error is thrown to the caller). Returns the digest the backend verified.
 */
export async function downloadEvidenceContent(evidenceId: string): Promise<string> {
  const doc = await api<ContentView>(`/memory/evidence/${evidenceId}/content`);
  const raw = atob(doc.contentBase64);
  const bytes = new Uint8Array(raw.length);
  for (let i = 0; i < raw.length; i++) bytes[i] = raw.charCodeAt(i);
  const url = URL.createObjectURL(new Blob([bytes], { type: doc.contentType }));
  const base = (doc.title ?? "evidence").replace(/[^A-Za-z0-9 ._-]+/g, "").trim().slice(0, 80) || "evidence";
  const a = document.createElement("a");
  a.href = url;
  a.download = `${base}.${RETAINED_TYPES[doc.contentType] ?? "bin"}`;
  a.click();
  URL.revokeObjectURL(url);
  return doc.sha256;
}
