'use strict';

// Delete only branches whose exact current tip is already integrated into the
// default branch, including squash/rebase merges recorded by GitHub.
const permanent = ['main','master','experimental','main-adb','main-shizuku','experimental-adb','experimental-shizuku'];
const skipped = new Set([404,409,422]);

async function cleanup({github, context, core, dry}) {
  const {owner, repo} = context.repo;
  const common = {owner, repo, per_page:100};
  const rest = github.rest;
  const {data: repository} = await rest.repos.get({owner,repo});
  const base = repository.default_branch;
  // Do not run destructive maintenance from a non-default branch or PR.
  if (context.ref !== 'refs/heads/' + base || !['push','schedule','workflow_dispatch'].includes(context.eventName)) {
    core.info('Cleanup skipped outside the trusted default branch.');
    return [];
  }
  const keep = new Set([base,...permanent]);
  const openPRs = () => github.paginate(rest.pulls.list, {...common,state:'open'});
  const runs = (branch) => github.paginate(rest.actions.listWorkflowRunsForRepo, {...common,...(branch?{branch}:{})});
  const active = run => run.status !== 'completed';
  const references = (prs, branch) => prs.some(p=>p.head.ref===branch || p.base.ref===branch);
  for (const p of await openPRs()) {keep.add(p.head.ref);keep.add(p.base.ref);}
  for (const r of await runs()) if(active(r)) keep.add(r.head_branch);
  const branches = await github.paginate(rest.repos.listBranches, common);
  const intoBase = async sha => {
    const {data} = await rest.repos.compareCommitsWithBasehead({owner,repo,basehead:base+'...'+sha});
    return data.ahead_by === 0;
  };
  const integrated = async b => {
    if (await intoBase(b.commit.sha)) return true;
    const closed = await github.paginate(rest.pulls.list, {...common,state:'closed',base,head:owner+':'+b.name});
    // Exact same-repository head and a merged result that is still in base.
    // A closed, unmerged PR, a fork, or a branch advanced after merge is not proof.
    for (const p of closed) {
      if (!p.merged_at || !p.merge_commit_sha || p.base.ref !== base ||
          p.head.repo?.full_name?.toLowerCase() !== (owner+'/'+repo).toLowerCase() ||
          p.head.ref !== b.name || p.head.sha !== b.commit.sha) continue;
      if (await intoBase(p.merge_commit_sha)) return true;
    }
    return false;
  };
  const removed = [];
  for (const b of branches) {
    if (keep.has(b.name) || b.protected) continue;
    try {
      if (!(await integrated(b))) continue;
      // Recheck live protection, references, active builds and exact tip
      // immediately before deletion. GitHub's delete-ref API has no CAS.
      if (references(await openPRs(), b.name) || (await runs(b.name)).some(active)) continue;
      const {data:fresh} = await rest.repos.getBranch({owner,repo,branch:b.name});
      if (fresh.protected || fresh.commit.sha !== b.commit.sha) continue;
      if (!dry) await rest.git.deleteRef({owner,repo,ref:'heads/'+b.name});
      removed.push(b.name);
      core.info((dry?'Would delete ':'Deleted ')+b.name);
    } catch(e) {
      if (!skipped.has(e.status)) throw e;
      core.warning(b.name+' skipped: '+e.status);
    }
  }
  core.info((dry?'DRY RUN candidates: ':'Deleted branches: ')+removed.length);
  return removed;
}
module.exports = {cleanup};
