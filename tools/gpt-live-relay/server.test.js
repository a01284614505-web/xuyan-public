'use strict';
const assert = require('node:assert/strict');
const { test } = require('node:test');
const { WebSocket, WebSocketServer } = require('ws');
const { createRelay, normalizeStart, normalizeCommand, verify } = require('./server');
const { once } = require('node:events');
const TOKEN = 'test-only-relay-authorization-123';
test('reject raw API credential and unsafe commands, use fixed client delegation and exact PCM', () => {
  assert.throws(() => createRelay({ apiKey:'demo', relayToken:'sk-wrong-token-that-must-reject' }));
  const start = normalizeStart({type:'session.start', session:{model:'gpt-live-1.2', delegation:{type:'responses'}, instructions:'hidden', audio:{}}});
  assert.equal(start.session.delegation.type, 'client');
  assert.equal(start.session.audio.format.rate, 24000);
  assert.equal(start.session.model, 'gpt-live-1.2');
  assert.throws(() => normalizeStart({type:'session.start', session:{model:'gpt-realtime'}}));
  assert.throws(() => normalizeCommand({type:'response.create'},new Set()));
  assert.throws(() => normalizeCommand({type:'session.input_audio.append',audio:Buffer.alloc(1921).toString('base64')},new Set()));
  const ok = Buffer.alloc(1920).toString('base64');
  assert.equal(normalizeCommand({type:'session.input_audio.append',audio:ok},new Set()).audio,ok);
  assert.equal(verify({headers:{authorization:'Bearer '+TOKEN}},TOKEN),true);
  assert.equal(verify({headers:{authorization:'Bearer invalid'}},TOKEN),false);
});
test('mock upstream: authenticated call audio, close and final usage; unauthorized never opens upstream', async () => {
  const mock = new WebSocketServer({port:0,host:'127.0.0.1'});
  await once(mock,'listening');
  let connectionCount=0;
  let gotAudio=false;
  let gotClose=false;
  mock.on('connection',ws=>{
    connectionCount++;
    ws.on('message',raw=>{
      const event=JSON.parse(raw.toString());
      if(event.type==='session.start') {
        assert.equal(event.session.model,'gpt-live-1.2');
        assert.equal(event.session.delegation.type,'client');
        ws.send(JSON.stringify({type:'session.started',session:{model:'gpt-live-1.2',delegation:{type:'client'},audio:{format:{type:'audio/pcm',rate:24000},output:{voice:'marin'}}}}));
      }
      if(event.type==='session.input_audio.append') {
        gotAudio=true;
        ws.send(JSON.stringify({type:'session.output_audio.delta',delta:event.audio}));
      }
      if(event.type==='session.close') {
        gotClose=true;
        ws.send(JSON.stringify({type:'session.closed',usage:{seconds:3}}));
      }
    });
  });
  const server=createRelay({apiKey:'test-not-a-real-key',relayToken:TOKEN,upstreamFactory:()=>new WebSocket('ws://127.0.0.1:'+mock.address().port)});
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
  const url='ws://127.0.0.1:'+server.address().port+'/v1/live/sessions';
  try {
    const rejected=new WebSocket(url,{headers:{Authorization:'Bearer wrong'}});
    await once(rejected,'error');
    assert.equal(connectionCount,0);
    const client=new WebSocket(url,{headers:{Authorization:'Bearer '+TOKEN}});
    await once(client,'open');
    const excess=new WebSocket(url,{headers:{Authorization:'Bearer '+TOKEN}});
    const rejectedExcess=await once(excess,'error');
    assert.match(rejectedExcess[0].message,/429/);
    assert.equal(connectionCount,0);
    let p=once(client,'message');
    client.send(JSON.stringify({type:'session.start',session:{model:'gpt-live-1.2'}}));
    assert.equal(JSON.parse((await p)[0]).type,'session.started');
    p=once(client,'message');
    client.send(JSON.stringify({type:'session.input_audio.append',audio:Buffer.alloc(1920).toString('base64')}));
    assert.equal(JSON.parse((await p)[0]).type,'session.output_audio.delta');
    assert.equal(gotAudio,true);
    p=once(client,'message');
    const closed=once(client,'close');
    client.send(JSON.stringify({type:'session.close'}));
    assert.deepEqual(JSON.parse((await p)[0]).usage,{seconds:3});
    assert.equal(gotClose,true);
    await closed;
  } finally {
    for(const ws of mock.clients) ws.terminate();
    mock.close();
    server.close();
  }
});

test('downstream disconnect closes already-started upstream session', async () => {
  const mock = new WebSocketServer({port:0,host:'127.0.0.1'});
  await once(mock,'listening');
  let observed;
  const closeSeen=new Promise(resolve=>{ observed=resolve; });
  mock.on('connection',ws=>ws.on('message',raw=>{
    const event=JSON.parse(raw.toString());
    if(event.type==='session.start') {
      ws.send(JSON.stringify({type:'session.started',session:{model:'gpt-live-1.2',delegation:{type:'client'},audio:{format:{type:'audio/pcm',rate:24000},output:{voice:'marin'}}}}));
    }
    if(event.type==='session.close') {
      observed(true);
      ws.send(JSON.stringify({type:'session.closed',usage:{seconds:1}}));
    }
  }));
  const server=createRelay({apiKey:'test',relayToken:TOKEN,upstreamFactory:()=>new WebSocket('ws://127.0.0.1:'+mock.address().port)});
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
  try {
    const url='ws://127.0.0.1:'+server.address().port+'/v1/live/sessions';
    const client=new WebSocket(url,{headers:{Authorization:'Bearer '+TOKEN}});
    await once(client,'open');
    const start=once(client,'message');
    client.send(JSON.stringify({type:'session.start',session:{model:'gpt-live-1.2'}}));
    await start;
    client.terminate();
    let timer;
    try {
      assert.equal(await Promise.race([closeSeen, new Promise(resolve=>{timer=setTimeout(()=>resolve(false),2000);})]),true);
    } finally { clearTimeout(timer); }
  } finally {
    for(const ws of mock.clients) ws.terminate();
    mock.close();
    server.close();
  }
});
