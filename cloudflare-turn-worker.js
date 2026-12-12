// Watch Party — Cloudflare Calls TURN Credential Worker (1 TB/month FREE)
// Setup (2 minutes, 100% Free):
// 1. Go to https://dash.cloudflare.com -> Realtime -> TURN -> Create TURN Key
//    Copy your TURN Token ID and API Token.
// 2. Go to Workers & Pages -> Create Worker -> paste this code -> Deploy.
// 3. In Worker Settings -> Variables & Secrets -> add two encrypted Secrets:
//      CF_TURN_KEY_ID    = <your TURN Token ID>
//      CF_TURN_API_TOKEN = <your TURN API Token>
// 4. Copy your Worker URL (e.g. https://watchparty-turn.<subdomain>.workers.dev)
//    and paste it into Watch Party -> Admin Dashboard -> Controls -> Cloudflare TURN Endpoint!

export default {
  async fetch(request, env) {
    if (request.method === 'OPTIONS') {
      return new Response(null, { status: 204 });
    }
    const keyId = env.CF_TURN_KEY_ID;
    const token = env.CF_TURN_API_TOKEN;
    if (!keyId || !token) {
      return Response.json(
        { error: 'Missing CF_TURN_KEY_ID or CF_TURN_API_TOKEN secret' },
        { status: 500 },
      );
    }

    const resp = await fetch(
      `https://rtc.live.cloudflare.com/v1/turn/keys/${keyId}/credentials/generate-ice-servers`,
      {
        method: 'POST',
        headers: {
          Authorization: `Bearer ${token}`,
          'Content-Type': 'application/json',
        },
        body: JSON.stringify({ ttl: 86400 }),
      },
    );

    const body = await resp.text();
    return new Response(body, {
      status: resp.status,
      headers: {
        'Content-Type': 'application/json',
        'Cache-Control': 'no-store',
      },
    });
  },
};
