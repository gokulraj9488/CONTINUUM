import { createElement } from "react";
import { renderToString } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { ForgotPassword, MfaStep, ProductLogin, Register, ResetPassword } from "../src/components/product/auth-forms";

/** The server-rendered page arrives before its scripts: until they run, no form may accept a native submit. */
describe("sign-in forms before the page's scripts are ready", () => {
  const forms = {
    login: createElement(ProductLogin, { selfSignup: false }),
    mfa: createElement(MfaStep, { stage: "mfa" }),
    forgot: createElement(ForgotPassword),
    reset: createElement(ResetPassword, { token: "t" }),
    register: createElement(Register),
  };
  for (const [name, element] of Object.entries(forms)) {
    it(`${name} is disabled`, () => {
      expect(renderToString(element)).toMatch(/<form><fieldset disabled=""/);
    });
  }
});
