"use client";

import { Button, Card } from "@/components/ui";

/** A page whose data could not be loaded, for example while the API is slow or restarting. */
export default function ErrorPage() {
  return (
    <div className="flex min-h-screen items-center justify-center bg-slate-50 px-4 py-10" data-testid="page-error">
      <Card className="w-full max-w-md p-6 sm:p-8">
        <h1 className="text-xl font-semibold text-slate-900">This page could not be loaded</h1>
        <p role="alert" className="mt-2 text-sm text-slate-600">
          CONTINUUM did not answer properly. This does not sign you out. Wait a moment and try again.
        </p>
        <Button variant="primary" className="mt-6" onClick={() => window.location.reload()} data-testid="page-error-retry">
          Try again
        </Button>
      </Card>
    </div>
  );
}
