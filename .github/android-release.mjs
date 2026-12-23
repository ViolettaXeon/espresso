import assert from 'node:assert/strict'
import {createHash} from 'node:crypto'
import {readFileSync, appendFileSync} from 'node:fs'
import {pathToFileURL} from 'node:url'

const tag = 'midnightly-159'
const apk = 'Espresso-' + tag + '-android.apk'
const base = '/repos/ViolettaXeon/espresso/releases'

export function current(release) {
  assert.equal(release.tag_name, tag)
  assert.equal(release.name, '1.28')
  assert.equal(release.draft, false)
  assert(!release.immutable)
  const asset = release.assets.find(a => a.name === apk)
  assert(asset?.state === 'uploaded' && asset.size > 0, 'Missing current APK')
  const match = /^Espresso Android 1\.(\d+)\.0$/.exec(asset.label)
  // Only the original, unlabelled APK is allowed to start the counter.
  const build = match ? Number(match[1]) + 131 : asset.id === 906435995 ? 159 : NaN
  assert(Number.isSafeInteger(build) && build >= 159, 'Invalid Android version')
  return {asset, build}
}

async function request(path, method = 'GET', body) {
  const upload = Buffer.isBuffer(body)
  const host = upload ? 'https://uploads.github.com' : 'https://api.github.com'
  const response = await fetch(host + base + path, {
    method,
    headers: {
      Authorization: 'Bearer ' + process.env.GH_TOKEN,
      'Content-Type': upload ? 'application/vnd.android.package-archive' : 'application/json',
    },
    body: upload ? body : JSON.stringify(body),
    signal: AbortSignal.timeout(180000),
  })
  if (!response.ok) throw Error(method + ' ' + path + ' returned ' + response.status)
  if (response.status !== 204) return response.json()
}

export async function replace(api, bytes, number) {
  const release = await api('/tags/' + tag)
  const {asset: old, build} = current(release)
  assert.equal(number, build + 1, 'Stale build, refusing to overwrite a newer APK')
  const label = 'Espresso Android 1.' + (number - 131) + '.0'
  const digest = 'sha256:' + createHash('sha256').update(bytes).digest('hex')
  const temp = 'candidate-' + number + '-' + process.env.GITHUB_RUN_ID + '-' + process.env.GITHUB_RUN_ATTEMPT + '.tmp'
  const candidate = await api('/' + release.id + '/assets?name=' + temp, 'POST', bytes)
  const rename = (id, name, label) => api('/assets/' + id, 'PATCH', {name, label})
  const backup = 'previous-' + old.id + '.tmp'
  try {
    assert.equal(candidate.state, 'uploaded')
    assert.equal(candidate.size, bytes.length)
    assert.equal(candidate.digest, digest)
    assert.equal(current(await api('/tags/' + tag)).asset.id, old.id)
    await rename(old.id, backup, old.label)
    await rename(candidate.id, apk, label)
    const published = current(await api('/tags/' + tag))
    assert.equal(published.asset.id, candidate.id)
    assert.equal(published.asset.digest, digest)
    assert.equal(published.build, number)
  } catch (error) {
    // Inspect the actual names in case the server applied a timed-out PATCH.
    const {assets} = await api('/tags/' + tag)
    const active = assets.find(a => a.name === apk)
    if (active?.id === candidate.id) await rename(candidate.id, temp, '')
    if (assets.some(a => a.id === old.id && a.name === backup))
      await rename(old.id, apk, old.label)
    if (current(await api('/tags/' + tag)).asset.id === old.id)
      await api('/assets/' + candidate.id, 'DELETE')
    throw error
  }
  await api('/assets/' + old.id, 'DELETE')
  console.log(label, digest)
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  assert.equal(process.env.GITHUB_REPOSITORY, 'ViolettaXeon/espresso')
  assert.equal(process.env.GITHUB_REF, 'refs/heads/main')
  if (process.argv[2] === 'next') {
    const {build} = current(await request('/tags/' + tag))
    appendFileSync(process.env.GITHUB_OUTPUT, 'number=' + (build + 1) + '\n')
  } else {
    assert.equal(process.argv[2], 'publish')
    await replace(request, readFileSync('app-release.apk'), Number(process.env.ESPRESSO_BUILD))
  }
}
