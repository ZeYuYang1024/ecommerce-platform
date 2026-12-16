import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import test from 'node:test'
import { runInNewContext } from 'node:vm'
import { createPointsRequestState, runPointsPageRequest, beginPointsRefresh } from '../utils/pointsRequestState.js'

function deferred() {
  let resolve
  const promise = new Promise(done => { resolve = done })
  return { promise, resolve }
}

const state = createPointsRequestState()
const oldRequest = deferred()
const newRequest = deferred()
let call = 0
const applied = []
const request = () => (++call === 1 ? oldRequest.promise : newRequest.promise)
const oldLoad = runPointsPageRequest(state, request, () => true, result => applied.push(result))
beginPointsRefresh(state)
const newLoad = runPointsPageRequest(state, request, () => true, result => applied.push(result))
oldRequest.resolve('old')
await oldLoad
if (!state.loading) throw new Error('old request changed newer request loading state')
newRequest.resolve('new')
await newLoad
if (state.loading || applied.length !== 1 || applied[0] !== 'new') throw new Error('latest request failed to settle')
console.log('points request race regression passed')

const source = await readFile(new URL('../pages/user/points.vue', import.meta.url), 'utf8')
const setup = source.match(/<script setup>([\s\S]+?)<\/script>/)[1].replace(/^import .+$/gm, '')

function createPointsPage(responses) {
  const auth = { token: 'first', isLogin: true }
  const queries = []
  let show, loadMore
  const state = runInNewContext(`${setup}\n;({ records, page, total, loading, loadError })`, {
    createPointsRequestState, beginPointsRefresh,
    ref: value => ({ value }),
    useAuthStore: () => auth,
    onShow(callback) { show = callback },
    onReachBottom(callback) { loadMore = callback },
    async request({ url }) {
      queries.push(Number(new URL(url, 'https://example.test').searchParams.get('page')))
      return responses.shift()
    }
  })
  return { ...state, auth, show, loadMore, queries }
}

const transactions = count => Array.from({ length: count }, (_, i) => ({ id: count - i }))
const success = (records, total) => ({ code: 200, data: { records, total } })

test('points pagination rebuilds the loaded range after a new transaction shifts page two', async () => {
  const updated = transactions(22)
  const page = createPointsPage([
    success(transactions(21).slice(0, 20), 21),
    success(updated.slice(20), 22),
    success(updated.slice(0, 20), 22),
    success(updated.slice(20), 22)
  ])
  await page.show()
  await page.loadMore()
  await page.loadMore()
  assert.deepEqual(Array.from(page.records.value), updated)
  assert.equal(page.total.value, 22)
  assert.equal(page.page.value, 2)
  assert.deepEqual(page.queries, [1, 2, 1, 2])
})

test('points pagination retries from the start after a second shift without publishing partial rows', async () => {
  const first = transactions(21).slice(0, 20)
  const updated = transactions(22).slice(0, 21)
  const overlap = success([{ id: '2' }], 21)
  const page = createPointsPage([
    success(first, 21), overlap, success(updated.slice(0, 20), 21), success([], 20),
    success(updated.slice(0, 20), 21), success(updated.slice(20), 21)
  ])
  await page.show()
  await page.loadMore()
  assert.deepEqual(page.queries, [1, 2, 1, 2])
  assert.ok(page.loadError.value)
  assert.deepEqual(Array.from(page.records.value), first)
  assert.equal(page.page.value, 1)
  assert.equal(page.total.value, 21)
  await page.loadMore()
  assert.deepEqual(page.queries, [1, 2, 1, 2, 1, 2])
  assert.equal(page.loadError.value, '')
  assert.deepEqual(Array.from(page.records.value), updated)
})

test('an old points rebuild cannot continue or unlock a new account refresh', async () => {
  const old = deferred()
  const fresh = deferred()
  const page = createPointsPage([
    success(transactions(21).slice(0, 20), 21), success([], 20), old.promise, fresh.promise
  ])
  await page.show()
  const rebuilding = page.loadMore()
  await new Promise(resolve => setImmediate(resolve))
  page.auth.token = 'second'
  const refreshing = page.show()
  old.resolve(success(transactions(22).slice(0, 20), 22))
  await rebuilding
  assert.equal(page.loading.value, true)
  assert.equal(page.records.value.length, 0)
  fresh.resolve(success([{ id: 99 }], 1))
  await refreshing
  assert.deepEqual(page.queries, [1, 2, 1, 1])
  assert.equal(page.records.value[0].id, 99)
  assert.equal(page.loading.value, false)
})
