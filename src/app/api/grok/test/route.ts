const signedOut = {
  phase: "signed_out" as const,
  userCode: null,
  verificationUri: null,
  verificationUriComplete: null,
  expiresAt: null,
  intervalMs: 5000,
  lastTest: null,
}

export async function GET() {
  return Response.json(signedOut)
}
