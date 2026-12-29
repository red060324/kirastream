// Runs only in delivery-control. Never forward this installation token as a job output.
import { sign } from 'node:crypto'

const repo = 'red060324/kirastream'
const apiRoot = 'https://api.github.com/'
const env = process.env
const b64 = value => Buffer.from(JSON.stringify(value)).toString('base64url')

async function request(path, token, method = 'GET', body) {
  const response = await fetch(apiRoot + path, {
    method,
    headers: {
      'User-Agent': 'KiraStream-delivery-control',
      'Authorization': 'Bearer ' + token,
      'Accept': 'application/vnd.github+json',
      'Content-Type': 'application/json'
    },
    body: body && JSON.stringify(body),
    redirect: 'error',
    signal: AbortSignal.timeout(12000)
  })
  if (!response.ok) throw new Error('unverified')
  return response.status === 204 ? null : await response.json()
}

async function readControl() {
  const issuer = env.DELIVERY_APP_ID
  if (env.GITHUB_REPOSITORY !== repo || env.GITHUB_REF !== 'refs/heads/main' ||
      !/^[1-9]\d*$/.test(issuer) || !env.DELIVERY_APP_KEY) throw new Error('control')
  const now = Math.floor(Date.now() / 1000)
  const input = b64({ alg: 'RS256', typ: 'JWT' }) + '.' + b64({ iss: issuer, iat: now - 60, exp: now + 180 })
  const jwt = input + '.' + sign('RSA-SHA256', Buffer.from(input), env.DELIVERY_APP_KEY).toString('base64url')
  const installation = await request('repos/' + repo + '/installation', jwt)
  if (!Number.isSafeInteger(installation.id) || String(installation.app_id) !== issuer) throw new Error('app')
  const grant = await request('app/installations/' + installation.id + '/access_tokens', jwt, 'POST',
    { repositories: [repo.split('/')[1]], permissions: { variables: 'read' } })
  if (!grant.token) throw new Error('token')
  let result
  try {
    if (grant.permissions?.variables !== 'read' ||
        Object.entries(grant.permissions).some(([name, level]) =>
          !['metadata', 'variables'].includes(name) || level !== 'read') ||
        grant.repositories?.length !== 1 || grant.repositories[0].full_name !== repo) throw new Error('scope')
    const page = await request('repos/' + repo + '/actions/variables?per_page=100', grant.token)
    if (page.total_count !== page.variables.length || page.total_count > 100) throw new Error('truncated')
    result = Object.create(null)
    for (const entry of page.variables) {
      if (typeof entry.value !== 'string' || typeof entry.name !== 'string') throw new Error('variable')
      if (!/^(ECS_HOST_KEY|KIRASTREAM_API_URL|DELIVERY_(MODE|QUEUE_MODE|QUEUE_ANCHOR|APP_ID|SIGNERS|STOPPED|REPLACEMENT|MANUAL_ECS|BOOTSTRAP))$/.test(entry.name)) continue
      if (Object.hasOwn(result, entry.name)) throw new Error('ambiguous')
      result[entry.name] = entry.value
    }
  } finally {
    await request('installation/token', grant.token, 'DELETE')
  }
  // Private pipe to the invoking trusted verifier. No unfiltered API data or secrets.
  process.stdout.write(JSON.stringify(result))
}

readControl().catch(() => { process.exitCode = 1 })
