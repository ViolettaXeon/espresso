import {test} from 'node:test'
import assert from 'node:assert/strict'
import {createHash} from 'node:crypto'
import {current, replace} from './android-release.mjs'

const apk = 'Espresso-midnightly-159-android.apk'
const zip = {id: 2, name: 'Espresso-midnightly-159-win-x64.zip', digest: 'original'}
const original = {id: 906435995, name: apk, state: 'uploaded', label: null, size: 5}
const bytes = Buffer.from('new apk')

function mock(failure) {
  let id = 10
  const release = {id: 1, name: '1.28', tag_name: 'midnightly-159', draft: false,
    assets: [{...original}, {...zip}]}
  async function api(path, method = 'GET', body) {
    if (method === 'GET') return structuredClone(release)
    if (method === 'POST') {
      const asset = {id: id++, name: path.split('name=')[1], state: 'uploaded', size: body.length,
        digest: failure === 'hash' ? 'bad' : 'sha256:' + createHash('sha256').update(body).digest('hex')}
      release.assets.push(asset)
      return {...asset}
    }
    const asset = release.assets.find(a => a.id === Number(path.split('/').pop()))
    assert.notEqual(asset.id, zip.id)
    if (method === 'DELETE') release.assets.splice(release.assets.indexOf(asset), 1)
    else {
      const promote = asset.id !== original.id && body.name === apk
      if (promote && failure === 'rename') throw Error('rename')
      assert(!release.assets.some(a => a.name === body.name))
      Object.assign(asset, body)
      if (promote && failure === 'timeout') throw Error('timeout after rename')
    }
  }
  return {api, release}
}

test('two builds advance Android only, stale builds cannot overwrite', async () => {
  const {api, release} = mock()
  for (const code of [160, 161]) {
    await replace(api, bytes, code)
    assert.equal(current(release).build, code)
    assert.equal(current(release).asset.label, 'Espresso Android 1.' + (code - 131) + '.0')
    assert.equal(release.assets.length, 2)
    assert.deepEqual(release.assets.find(a => a.id === zip.id), zip)
    await assert.rejects(replace(api, bytes, code), /Stale build/)
  }
})

for (const failure of ['hash', 'rename', 'timeout']) {
  test('restore original after ' + failure, async () => {
    const {api, release} = mock(failure)
    await assert.rejects(replace(api, bytes, 160))
    assert.deepEqual(release.assets, [original, zip])
  })
}
