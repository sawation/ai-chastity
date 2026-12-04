export async function POST() {
  return Response.json({
    phase: "signed_out",
    userCode: null,
    verificationUri: null,
    verificationUriComplete: null,
    expiresAt: null,
    intervalMs: 5000,
    lastTest: null,
  })
}
