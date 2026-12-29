// Only protected environments get a channel-specific random staging key.
// Never upload a signed APK or private image as a plaintext Actions artifact.
import { createCipheriv, createDecipheriv, createHash, createPublicKey, createPrivateKey,
  publicEncrypt, privateDecrypt, randomBytes } from 'node:crypto'
import { appendFileSync, lstatSync, readFileSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'

const env = process.env
const hash = bytes => createHash('sha256').update(bytes).digest('hex')

function stage() {
  const [action, lane] = process.argv.slice(2)
  if (!['ecs', 'android'].includes(lane) ||
      !['seal', 'open'].includes(action) || env.GITHUB_REF !== 'refs/heads/main' ||
      env.GITHUB_REPOSITORY !== 'red060324/kirastream' || !/^[0-9a-f]{40}$/.test(env.GITHUB_SHA) ||
      !/^[1-9]\d*$/.test(env.GITHUB_RUN_ID) || !/^[1-9]\d*$/.test(env.GITHUB_RUN_ATTEMPT)) {
    throw new Error('invalid input')
  }
  const identity = action === 'seal'
    ? createPublicKey(env.DELIVERY_STAGE_PUBLIC_KEY)
    : createPrivateKey(env.DELIVERY_STAGE_KEY)
  if (identity.asymmetricKeyType !== 'rsa' || identity.asymmetricKeyDetails.modulusLength !== 3072) {
    throw new Error('invalid staging identity')
  }
  const options = { key: identity, oaepHash: 'sha256' }
  const context = Buffer.from(JSON.stringify([
    lane, env.GITHUB_REPOSITORY, env.GITHUB_SHA, env.GITHUB_RUN_ID, env.GITHUB_RUN_ATTEMPT
  ]))
  const plain = join(env.RUNNER_TEMP, lane === 'ecs' ? 'image.tar' : 'release.apk')
  const locked = join(env.RUNNER_TEMP, lane + '.sealed')
  const file = action === 'seal' ? plain : locked
  const stat = lstatSync(file)
  if (!stat.isFile() || stat.size < 1 || stat.size > 512 * 1024 ** 2) throw new Error('invalid artifact')
  const bytes = readFileSync(file)
  if (action === 'seal') {
    const key = randomBytes(32)
    const envelope = publicEncrypt(options, key)
    const iv = randomBytes(12)
    const seal = createCipheriv('aes-256-gcm', key, iv)
    seal.setAAD(context)
    const data = Buffer.concat([envelope, iv, seal.update(bytes), seal.final(), seal.getAuthTag()])
    writeFileSync(locked, data, { flag: 'wx', mode: 0o600 })
    appendFileSync(env.GITHUB_OUTPUT, 'sealed=' + hash(data) + '\nplain=' + hash(bytes) + '\n')
    return
  }
  if (bytes.length <= 412 || hash(bytes) !== env.SEALED_SHA) throw new Error('sealed artifact changed')
  const key = privateDecrypt(options, bytes.subarray(0, 384))
  const open = createDecipheriv('aes-256-gcm', key, bytes.subarray(384, 396))
  open.setAAD(context)
  open.setAuthTag(bytes.subarray(-16))
  const recovered = Buffer.concat([open.update(bytes.subarray(396, -16)), open.final()])
  if (hash(recovered) !== env.PLAIN_SHA) throw new Error('candidate changed')
  writeFileSync(plain, recovered, { flag: 'wx', mode: 0o600 })
}

try { stage() } catch {
  process.stderr.write('Protected staging failed. Verify original build, attempt and environment.\n')
  process.exitCode = 1
}
