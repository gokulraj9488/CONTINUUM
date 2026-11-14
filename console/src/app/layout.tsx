import type { Metadata } from "next";
import type { ReactNode } from "react";
import "./globals.css";
import { NotifyProvider } from "@/components/notify";

export const metadata: Metadata = {
  title: "CONTINUUM Operator Console",
  description: "Investigations, approvals and independent verification",
};

export default function RootLayout({ children }: { children: ReactNode }) {
  return (
    <html lang="en">
      <body>
        <NotifyProvider>{children}</NotifyProvider>
      </body>
    </html>
  );
}
