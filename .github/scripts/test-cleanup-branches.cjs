'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const {cleanup} = require('./cleanup-branches.cjs');
const branch = (name,sha=name,prot=false) => ({name,commit:{sha},protected:prot});
const merged = (name,sha=name,merge='merge-'+name,overrides={}) => ({
  merged_at:'2026-12-29T00:00:00Z',merge_commit_sha:merge,
  head:{ref:name,sha,repo:{full_name:'N2K02/Test'}},base:{ref:'main'},...overrides
});
function fixture({branches=[],ancestors=[],closed=[],open=[],active=[],lateOpen=[],lateActive=[],fresh={},event='push',ref='refs/heads/main',dry=false,fail}={}) {
  let openCalls=0;
  const deleted=[], warns=[], info=[];
  const wrap = data=>({data});
  const github={rest:{
    repos:{
      get:async()=>wrap({default_branch:'main'}),
      listBranches:async()=>branches,
      getBranch:async({branch:name})=>wrap(fresh[name]??branches.find(b=>b.name===name)),
      compareCommitsWithBasehead:async({basehead})=>wrap({ahead_by:ancestors.includes(basehead.split('...')[1])?0:1})
    },
    pulls:{list:async({state,head})=>state==='open'?(openCalls++?open.concat(lateOpen):open):closed.filter(p=>head==='N2K02:'+p.head.ref)},
    actions:{listWorkflowRunsForRepo:async({branch})=>branch?lateActive.filter(r=>r.head_branch===branch):active},
    git:{deleteRef:async({ref})=>{if(fail)throw {status:fail};deleted.push(ref);}}
  },paginate:(fn,args)=>fn(args)};
  const context={repo:{owner:'N2K02',repo:'Test'},eventName:event,ref};
  const core={info:m=>info.push(m),warning:m=>warns.push(m)};
  return {execute:()=>cleanup({github,context,core,dry}),deleted,warns,info};
}
test('only integrated branch; permanent default, experimental, protected, open PR and running branch survive',async()=>{
  const f=fixture({branches:[branch('main'),branch('experimental'),branch('protected','p',true),branch('open'),branch('active'),branch('merged'),branch('unmerged')],ancestors:['main','experimental','p','open','active','merged'],open:[{head:{ref:'open'},base:{ref:'main'}}],active:[{status:'in_progress',head_branch:'active'}]});
  assert.deepEqual(await f.execute(),['merged']);assert.deepEqual(f.deleted,['heads/merged']);
});
test('squash merge exact recorded tip and merge commit in main',async()=>{
  const f=fixture({branches:[branch('squashed')],closed:[merged('squashed')],ancestors:['merge-squashed']});
  assert.deepEqual(await f.execute(),['squashed']);
});
test('never delete changed, fork, closed-unmerged or merge result outside main',async()=>{
  const f=fixture({branches:[branch('advanced','new'),branch('fork'),branch('closed'),branch('not-in-main')],
  closed:[merged('advanced','old'),merged('fork','fork','merge-fork',{head:{ref:'fork',sha:'fork',repo:{full_name:'Other/Test'}}}),merged('closed','closed','merge-closed',{merged_at:null}),merged('not-in-main')],ancestors:['merge-advanced','merge-fork','merge-closed']});
  assert.deepEqual(await f.execute(),[]);assert.deepEqual(f.deleted,[]);
});
test('late PR, running job, moved tip, new protection are rechecked',async()=>{
  const f=fixture({branches:['late-pr','late-run','moved','protected-now'].map(n=>branch(n)),ancestors:['late-pr','late-run','moved','protected-now'],lateOpen:[{head:{ref:'late-pr'},base:{ref:'main'}}],lateActive:[{status:'queued',head_branch:'late-run'}],fresh:{moved:branch('moved','new'), 'protected-now':branch('protected-now','protected-now',true)}});
  assert.deepEqual(await f.execute(),[]);
});
test('dry run reports candidates without delete',async()=>{
  const f=fixture({branches:[branch('merged')],ancestors:['merged'],dry:true});
  assert.deepEqual(await f.execute(),['merged']);assert.deepEqual(f.deleted,[]);assert.match(f.info.at(-1),/DRY RUN/);
});
test('PR or non-main dispatch cannot delete',async()=>{
  for (const [event,ref] of [['pull_request','refs/heads/main'],['workflow_dispatch','refs/heads/experimental']]) {
    const f=fixture({branches:[branch('merged')],ancestors:['merged'],event,ref});
    assert.deepEqual(await f.execute(),[]);assert.deepEqual(f.deleted,[]);
  }
});
test('scheduled and manual main runs can clean',async()=>{
  for (const event of ['schedule','workflow_dispatch']) {
    const f=fixture({branches:[branch('merged')],ancestors:['merged'],event});
    assert.deepEqual(await f.execute(),['merged']);
  }
});
test('raced removal and API errors fail safely',async()=>{
  const f=fixture({branches:[branch('merged')],ancestors:['merged'],fail:422});
  assert.deepEqual(await f.execute(),[]);assert.equal(f.warns.length,1);
  const blocked=fixture({branches:[branch('merged')],ancestors:['merged'],fail:403});
  await assert.rejects(blocked.execute(),{status:403});
});
