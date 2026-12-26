// Cloudflare Access already stops anyone else before the dashboard. This checks its signature as
// well, so a dashboard that was deployed without Access in front of it shows nothing to anybody.

const fromBase64Url = (text) =>
  Uint8Array.from(atob(text.replaceAll('-', '+').replaceAll('_', '/')), (letter) => letter.charCodeAt(0));
const parsePart = (part) => JSON.parse(new TextDecoder().decode(fromBase64Url(part)));

/** True only for an unexpired Access token, made for this application and for the one allowed address. */
export async function isAllowedVisitor(request, env, now, fetchKeys = accessKeys) {
  if (!env.ACCESS_TEAM || !env.ACCESS_AUD || !env.ACCESS_EMAIL) return false;
  const issuer = `https://${env.ACCESS_TEAM}.cloudflareaccess.com`;
  try {
    const [header, payload, signature] = request.headers.get('Cf-Access-Jwt-Assertion').split('.');
    const { alg, kid } = parsePart(header);
    const jwk = (await fetchKeys(issuer)).find((key) => key.kid === kid);
    if (alg !== 'RS256' || !jwk) return false;
    const algorithm = { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' };
    const key = await crypto.subtle.importKey('jwk', jwk, algorithm, false, ['verify']);
    const signed = new TextEncoder().encode(`${header}.${payload}`);
    if (!await crypto.subtle.verify(algorithm, key, fromBase64Url(signature), signed)) return false;
    const claims = parsePart(payload);
    return claims.iss === issuer
      && [claims.aud].flat().includes(env.ACCESS_AUD)
      && claims.exp * 1000 > now
      && claims.email?.toLowerCase() === env.ACCESS_EMAIL.toLowerCase();
  } catch {
    return false;
  }
}

async function accessKeys(issuer) {
  const response = await fetch(`${issuer}/cdn-cgi/access/certs`);
  return (await response.json()).keys;
}
