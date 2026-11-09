import * as t from '@babel/types';
const literal=n=>t.isStringLiteral(n)?n.value:undefined;
const member=(n,name)=>t.isMemberExpression(n)&&!n.computed&&t.isIdentifier(n.property,{name});
function imported(path,receiver,moduleName) {
  if(!t.isIdentifier(receiver))return;
  const b=path.scope.getBinding(receiver.name);
  if(!b?.constant||!b.path.isVariableDeclarator())return;
  const init=b.path.node.init;
  if(t.isCallExpression(init)&&t.isIdentifier(init.callee,{name:'require'})&&!b.path.scope.getBinding('require')&&literal(init.arguments[0])===moduleName)return b;
}
function prototypeConstructor(fn) {
  const parent=fn?.parentPath;
  if(!parent?.isAssignmentExpression()||!t.isMemberExpression(parent.node.left))return;
  const object=parent.node.left.object;
  if(member(object,'prototype')&&t.isIdentifier(object.object))return parent.scope.getBinding(object.object.name);
}

/** Finite summaries from the existing parse; no evaluator and no second graph traversal service. */
export function couplingSummaries(paths,source,unit) {
  const out=[],summary=(node,rule,data)=>out.push({node,rule,data});
  for(const p of paths) {
    const n=p.node;
    if(p.isCallExpression()&&member(n.callee,'model')) {
      let receiver=imported(p,n.callee.object,'mongoose'),registry='mongoose-default';const name=literal(n.arguments[0]);
      if(!receiver&&t.isIdentifier(n.callee.object)) {
        const connection=p.scope.getBinding(n.callee.object.name),init=connection?.path.isVariableDeclarator()?connection.path.node.init:undefined;
        if(connection?.constant&&t.isCallExpression(init)&&member(init.callee,'createConnection')&&imported(connection.path,init.callee.object,'mongoose')){receiver=connection;registry='connection:'+unit.file_id+':'+connection.identifier.start;}
      }
      if(receiver) {
        const schemaArg=n.arguments[1],schemaBinding=t.isIdentifier(schemaArg)?p.scope.getBinding(schemaArg.name):undefined;
        const init=schemaBinding?.path.isVariableDeclarator()?schemaBinding.path.node.init:schemaArg;
        const schemaVerified=t.isNewExpression(init)&&member(init.callee,'Schema')&&!!imported(schemaBinding?.path??p,init.callee.object,'mongoose');
        summary(n,'mongoose-model-r3-v1',{role:n.arguments.length>=2?'MODEL_PROVIDER':'MODEL_LOOKUP',name:name??'<dynamic>',registry,receiver_binding_start:receiver.identifier.start,schema_verified:schemaVerified,proof:'Source-bound Mongoose receiver; activation/order and shared package instance remain conditional',arity:n.arguments.length});
      }
    }
    if(p.isObjectProperty()&&!n.computed&&['ref','refPath'].includes(n.key.name??n.key.value)) {
      const schema=p.findParent(q=>q.isNewExpression()&&member(q.node.callee,'Schema')&&imported(q,q.node.callee.object,'mongoose'));
      if(schema)summary(n,'mongoose-model-r3-v1',{role:'MODEL_SCHEMA_REF',name:literal(n.value)??'<dynamic>',registry:'mongoose-default',dynamic_ref_path:(n.key.name??n.key.value)==='refPath',proof:'Property under new Schema on imported default Mongoose binding'});
    }
  }
  const decorations=[];
  for(const p of paths)if(p.isCallExpression()&&t.isIdentifier(p.node.callee)) {
    const b=imported(p,p.node.callee,'decent-injection'),args=p.node.arguments;
    if(b&&literal(args[0])&&t.isIdentifier(args[1])) {const alias=p.scope.getBinding(args[1].name);if(alias?.constant&&alias.path.isVariableDeclarator()&&t.isThisExpression(alias.path.node.init))decorations.push({scope:literal(args[0]),alias,p,node:p.node});}
  }
  const providers=new Map();
  for(const p of paths)if(p.isAssignmentExpression()&&t.isMemberExpression(p.node.left)&&t.isIdentifier(p.node.left.object)&&!p.node.left.computed&&literal(p.node.right)!==undefined) {
    const b=p.scope.getBinding(p.node.left.object.name),key=p.node.left.property.name;
    if(!b||!['service','scope','feature'].includes(key))continue;
    const data=providers.get(b)??{};data[key]=literal(p.node.right);data[key+'Node']=p.node;providers.set(b,data);
  }
  for(const [b,data] of providers)if(data.service&&data.scope) {
    const exported=paths.some(p=>p.isAssignmentExpression()&&member(p.node.left,'exports')&&t.isIdentifier(p.node.left.object,{name:'module'})&&!p.scope.getBinding('module')&&t.isIdentifier(p.node.right)&&p.scope.getBinding(p.node.right.name)===b);
    if(exported)summary(data.serviceNode,'named-di-r3-v1',{role:'DI_PROVIDER',name:data.service,registry:data.scope,feature:data.feature??'<unknown>',binding_start:b.identifier.start,proof:'Exported binding with literal service/scope; requires source-evidenced discovery and registration'});
  }
  for(const p of paths)if(p.isCallExpression()&&member(p.node.callee,'require')&&t.isIdentifier(p.node.callee.object)) {
    const alias=p.scope.getBinding(p.node.callee.object.name),name=literal(p.node.arguments[0]);if(!name||!alias)continue;
    const owner=prototypeConstructor(alias.path.getFunctionParent());
    const related=decorations.find(d=>d.alias===alias)||decorations.find(d=>owner&&prototypeConstructor(d.p.getFunctionParent())===owner&&alias.constant&&alias.path.isVariableDeclarator()&&t.isThisExpression(alias.path.node.init));
    if(related)summary(p.node,'named-di-r3-v1',{role:'DI_LOOKUP',name,registry:related.scope,proof:'This alias in same source prototype decorated by imported scope factory; initialization and tenant activation unknown',decoration_start:related.node.start});
  }
  for(const p of paths)if(p.isCallExpression()&&member(p.node.callee,'register')&&t.isIdentifier(p.node.callee.object)) {
    const alias=p.scope.getBinding(p.node.callee.object.name),owner=alias&&prototypeConstructor(alias.path.getFunctionParent());
    const related=decorations.find(d=>d.alias===alias)||decorations.find(d=>owner&&prototypeConstructor(d.p.getFunctionParent())===owner&&alias?.constant&&alias.path.isVariableDeclarator()&&t.isThisExpression(alias.path.node.init));
    const provider=t.isIdentifier(p.node.arguments[1])?p.scope.getBinding(p.node.arguments[1].name):undefined,initializer=provider?.path.isVariableDeclarator()?provider.path.node.init:undefined;
    const load=t.isAssignmentExpression(initializer)?initializer.right:initializer;
    if(related&&t.isCallExpression(load)&&t.isIdentifier(load.callee,{name:'require'})&&!provider.path.scope.getBinding('require'))summary(p.node,'named-di-r3-v1',{role:'DI_REGISTRATION',registry:related.scope,proof:'Decorated source receiver registers a source-loaded provider; feature and dependency order remain conditional'});
  }
  for(const p of paths)if(p.isCallExpression()&&member(p.node.callee,'push')) {
    const receiver=p.node.callee.object;
    if(!t.isMemberExpression(receiver)||!receiver.computed||!member(receiver.object,'services')||!t.isIdentifier(receiver.property)||!t.isIdentifier(p.node.arguments[0]))continue;
    const serviceName=p.scope.getBinding(receiver.property.name),manifest=p.scope.getBinding(p.node.arguments[0].name);
    if(!serviceName?.path.isVariableDeclarator()||!manifest?.path.isVariableDeclarator())continue;
    const nameInit=serviceName.path.node.init,obj=manifest.path.node.init;
    if(!t.isLogicalExpression(nameInit)||!member(nameInit.left,'service')||!t.isObjectExpression(obj))continue;
    const pathProperty=obj.properties.find(x=>t.isObjectProperty(x)&&t.isIdentifier(x.key,{name:'path'}));
    const serviceReceiver=nameInit.left.object,serviceBinding=t.isIdentifier(serviceReceiver)?serviceName.path.scope.getBinding(serviceReceiver.name):undefined;
    const scopeDefaults=paths.filter(q=>q.isAssignmentExpression()&&member(q.node.left,'scope')&&t.isIdentifier(q.node.left.object)&&q.scope.getBinding(q.node.left.object.name)===serviceBinding&&literal(q.node.right));
    const defaults=[...new Set(scopeDefaults.map(q=>literal(q.node.right)))];
    if(pathProperty&&defaults.length===1)summary(p.getFunctionParent().node,'named-di-r3-v1',{role:'DI_DISCOVERY',registry:defaults[0],proof:'Source discovery preserves provider lists keyed by service.service or basename; source default scope and provider path are retained; directory/feature inventory partial'});
  }
  for(const p of paths)if(p.isCallExpression()&&t.isIdentifier(p.node.callee,{name:'globSync'})) {
    const b=p.scope.getBinding('globSync');
    if(b?.path.isVariableDeclarator()&&t.isCallExpression(b.path.node.init)&&literal(b.path.node.init.arguments[0])==='glob'&&!b.path.scope.getBinding('require')) {
      const arg=p.node.arguments[0];let pattern=literal(arg);
      if(!pattern&&t.isIdentifier(arg)){const pb=p.scope.getBinding(arg.name);if(pb?.constant&&pb.path.isVariableDeclarator())pattern=literal(pb.path.node.init);}
      summary(p.node,'finite-route-chain-r3-v1',{role:'COMPUTED_MODULE_LOAD',pattern:pattern??'<dynamic>',proof:'Imported glob declaration; unexecuted subject code; partial source inventory'});
    }
  }
  for(const p of paths)if(p.isCallExpression()&&member(p.node.callee,'route')&&t.isTemplateLiteral(p.node.arguments[0]))summary(p.node,'finite-route-chain-r3-v1',{role:'CONVENTION_ROUTE',pattern:source.slice(p.node.arguments[0].start,p.node.arguments[0].end),proof:'Written computed route surface; controller/factory chain and receiver not fully qualified'});
  return out;
}
