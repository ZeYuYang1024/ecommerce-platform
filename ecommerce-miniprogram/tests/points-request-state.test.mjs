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
