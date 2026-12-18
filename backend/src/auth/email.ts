import type { Env } from "../types.js";

export interface SendCodeResult {
  delivered: boolean;
  devCode?: string;
}

export async function sendLoginCodeEmail(env: Env, email: string, code: string): Promise<SendCodeResult> {
  if (env.RESEND_API_KEY) {
    const from = env.EMAIL_FROM ?? "Worldrunner <login@worldrunner.app>";
    const response = await fetch("https://api.resend.com/emails", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${env.RESEND_API_KEY}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({
        from,
        to: [email],
        subject: `Your Worldrunner sign-in code: ${code}`,
        text: `Use this 6-digit code to sign in to Worldrunner:\n\n${code}\n\nThis code expires in 15 minutes.`,
      }),
    });
    if (!response.ok) {
      throw new Error(`Email delivery failed (${response.status})`);
    }
    return { delivered: true };
  }

  if (env.DEV_AUTH_ECHO === "true") {
    return { delivered: false, devCode: code };
  }

  throw new Error("No email provider configured (set RESEND_API_KEY or DEV_AUTH_ECHO=true for local testing).");
}
