const fs=require("node:fs"), vm=require("node:vm"), assert=require("node:assert/strict");
const code=fs.readFileSync("web/status.js","utf8");
async function check(stale,conclusion,expected){
  const nodes={};
  function element(){return {children:[],append(...items){this.children.push(...items)}}}
  const meta=JSON.parse(fs.readFileSync("feed/latest.json"));
  meta.updated_at_utc=new Date(Date.now()-(stale?86400000:0)).toISOString();
  const responses=[
    ["/commits?",[{sha:"a".repeat(40)}]],
    ["/contents/",[{name:"clash-latest.yaml",size:100}]],
    ["/runs?",{workflow_runs:[{id:meta.run_id,conclusion}]}],
    ["latest.json",meta],
    ["latest-quality-report.md",fs.readFileSync("feed/latest-quality-report.md","utf8")]
  ];
  vm.runInNewContext(code,{
    document:{getElementById:id=>nodes[id]??=element(),createElement:element},
    fetch:async url=>{
      const [,body]=responses.find(([key])=>url.includes(key));
      return {ok:true,json:async()=>body,text:async()=>body};
    }
  });
  await new Promise(setImmediate);
  assert.equal(nodes.metrics.children.length,5);
  assert.equal(nodes.links.children.length,expected);
}
Promise.all([check(false,"success",1),check(true,"success",0),check(false,"failure",0)])
  .then(()=>console.log("Fresh, stale and failed publication checks passed"));
