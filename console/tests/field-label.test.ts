import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { Field, Input, Select, Textarea } from "@/components/ui";

/** WCAG 1.3.1 / 4.1.2: every labelled field's label must name its control, also when the caller gave no id. */
function render(child: ReturnType<typeof createElement>, props: { hint?: string; htmlFor?: string } = {}) {
  const fieldProps = { label: "Format", ...props } as Parameters<typeof Field>[0];
  return renderToStaticMarkup(createElement(Field, fieldProps, child));
}

function labelFor(html: string) {
  return html.match(/<label for="([^"]+)"/)?.[1];
}

describe("Field", () => {
  it("ties the label to a select, input or textarea that has no id", () => {
    for (const control of [createElement(Select, null, createElement("option", null, "CSV")), createElement(Input), createElement(Textarea)]) {
      const html = render(control);
      const id = labelFor(html);
      expect(id).toBeTruthy();
      expect(html).toContain(`id="${id}"`);
      expect(html.indexOf(`id="${id}"`)).toBeGreaterThan(html.indexOf("<label"));
    }
  });

  it("keeps an id the caller gave, and an explicit htmlFor", () => {
    expect(labelFor(render(createElement(Input, { id: "mine" })))).toBe("mine");
    const html = render(createElement(Input, { id: "x" }), { htmlFor: "x" });
    expect(labelFor(html)).toBe("x");
  });

  it("links the hint to the control", () => {
    const html = render(createElement(Input), { hint: "64 hexadecimal characters" });
    const described = html.match(/aria-describedby="([^"]+)"/)?.[1];
    expect(described).toBeTruthy();
    expect(html).toContain(`<p id="${described}"`);
  });
});
