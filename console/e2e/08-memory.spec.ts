import { expect, test } from "@playwright/test";
import { backend, signIn } from "./helpers";

/**
 * Organisational memory through the console, against the real backend: from a finding to the facts
 * it rests on, each fact's provenance, and the same entity as the system knew it at an earlier time.
 * Nothing is mocked; the facts are those the synthetic connectors and people recorded.
 */

type Finding = { findingId: string; rootEntityId: string; createdAt: string };

test("a finding's subject opens in memory with its facts, their provenance and a point-in-time view", async ({ page }) => {
  await signIn(page, "analyst");
  const findings = await backend<Finding[]>("analyst", "GET", "/api/v1/intelligence/findings?limit=200");
  expect(findings.status).toBe(200);
  const f = findings.body[0];

  // The finding page explains why the finding exists and links its entities to memory.
  await page.goto(`/findings/${f.findingId}`);
  await expect(page.getByTestId("finding-title")).toBeVisible();
  await expect(page.getByTestId("finding-affected").getByTestId("entity-link").first()).toBeVisible();

  // The memory index lists the subjects of findings; the subject opens on its own page.
  await page.goto("/memory");
  await expect(page.getByTestId("memory-subjects")).toBeVisible();
  await page.goto(`/memory/${f.rootEntityId}`);
  const facts = page.getByTestId("memory-facts");
  await expect(facts).toBeVisible();
  await expect(facts.getByTestId("memory-fact").first()).toBeVisible();

  // Opening a fact shows where it came from, as the backend recorded it.
  await facts.getByTestId("memory-fact").first().click();
  await expect(page.getByTestId("fact-provenance")).toContainText("Basis");

  // As the system knew it one minute before the finding: a real KNEW_AT query, answered by the backend.
  const before = new Date(new Date(f.createdAt).getTime() - 60_000);
  const local = await page.evaluate((iso) => {
    const d = new Date(iso);
    const p = (n: number) => String(n).padStart(2, "0");
    return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}T${p(d.getHours())}:${p(d.getMinutes())}`;
  }, before.toISOString());
  await page.getByTestId("pit-mode").selectOption("KNEW_AT");
  await page.getByTestId("pit-at").fill(local);
  await page.getByTestId("pit-apply").click();
  await expect(page.getByText(/Facts as known at/)).toBeVisible();
});

test("an auditor can read memory; a person of another tenant cannot", async ({ page }) => {
  const findings = await backend<Finding[]>("auditor", "GET", "/api/v1/intelligence/findings?limit=1");
  expect(findings.status).toBe(200);
  const id = findings.body[0].rootEntityId;
  const other = await backend("other", "GET", `/api/v1/memory/entities/${id}/facts`);
  expect([403, 404]).toContain(other.status);
  await signIn(page, "auditor");
  await page.goto(`/memory/${id}`);
  await expect(page.getByTestId("memory-facts")).toBeVisible();
});
