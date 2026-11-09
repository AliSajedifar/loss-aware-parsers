import { jsxRole } from './jsx-syntax.mjs';
import traverse from '@babel/traverse';
import * as types from '@babel/types';
import { targetMode, arraySlots, sourceBinding } from './pattern-syntax.mjs';
import { functionInterior, parameterRoot, environmentRules, directEvalCandidate, strictAt } from './execution-syntax.mjs';

/** Independent obligation walk. Its only inputs are source/AST/profile, never mapper output. */
export function observe(ast,text,unit) {
  const out=[],sourceScopes=new Map(),sourceOwners=new Map(),visited=[],bindingSet=new Set();
  let count=0;
  const address=(kind,start,end,parent=[])=>[...parent,{native_kind:kind,start_utf16:start,end_utf16:end,role_ordinal:0}];
  const root=address('PROGRAM',0,text.length);
  const initializerOwners=new Map(),parameters=new Map(),envs=new Map(),parameterExecutions=new Map(),scopeParents=new Map();
  const parentScope=(child,parent)=>scopeParents.set(JSON.stringify(child),parent);
  sourceScopes.set(ast.program,{body:root,parameters:root,execution:root});sourceOwners.set(ast.program,root);
  function emit(family,node,owner,basis='INDEPENDENT_SOURCE_TRAVERSAL',rule,ordinal=0) {
    out.push({observation_handle:'o'+count++,family,observation_basis:basis,anchor:{local_span:{start_utf16:node.start,end_utf16:node.end}},owner_address:owner,role_ordinal:ordinal,requirement_refs:['JSR-COV-001'],...(rule?{implicit_rule_id:rule}:{})});
  }
  emit('JS.ENTITY',{start:0,end:text.length},[]);
  function scope(path) {
    let branch=path;
    for(let cursor=path;cursor;branch=cursor,cursor=cursor.parentPath) {
      const found=sourceScopes.get(cursor.node);
      if(found){if(cursor.isFunction()&&!functionInterior(cursor,branch===cursor?undefined:branch)||cursor.isSwitchStatement()&&branch?.key==='discriminant')continue;return cursor.isFunction()&&branch?.listKey==='params'?found.parameters:found.body;}
    }
    return root;
  }
  function execution(path){let branch=path;for(let p=path;p;branch=p,p=p.parentPath){if(functionInterior(p,branch===p?undefined:branch))return sourceOwners.get(p.node);if(initializerOwners.has(p.node))return initializerOwners.get(p.node);}return root;}
  function ent(node,kind,parent,decl=true) {
    emit('JS.ENTITY',node,parent);if(decl)emit('JS.DECLARATION',node,parent);
    return address(kind,node.start,node.end,parent);
  }
  function init(node,parent,outer,receiver=false,parameterExec) {
    const owner=ent(node,'INITIALIZER',parent),body=ent(node,'SCOPE',owner,false);initializerOwners.set(node,owner);sourceScopes.set(node,{body,execution:owner,lookup:parameterExec?outer:body});
    parentScope(body,outer);
    if(receiver)envs.set(JSON.stringify(owner),{owner,node,scope:body,names:['this','super']});
    if(parameterExec)parameterExecutions.set(JSON.stringify(owner),parameterExec);
    return owner;
  }
  envs.set(JSON.stringify(root),{owner:root,node:{start:0,end:text.length},scope:root,names:unit.syntax_profile.goal==='COMMONJS'?['this','arguments']:['this']});
  traverse(ast,{enter(path){
    visited.push(path);for(const binding of Object.values(path.scope.bindings))bindingSet.add(binding);
    if(path.isProgram())return;
    const node=path.node,outer=initializerOwners.has(node)?sourceScopes.get(node).body:scope(path.parentPath);
    if(path.isFunction()) {
      const method=path.isObjectMethod()||path.isClassMethod()||path.isClassPrivateMethod();
      const parent=path.isObjectMethod()?sourceOwners.get(path.parentPath.node):method?sourceOwners.get(path.parentPath.parentPath.node):outer;
      const fn=ent(node,'EXECUTABLE',parent);sourceOwners.set(node,fn);
      const nameScope=path.isFunctionExpression()&&node.id?ent(node.id,'SCOPE',fn,false):undefined;
      const params=ent(node,'SCOPE',fn,false),body=ent(node.body,'SCOPE',fn,false);
      if(nameScope)parentScope(nameScope,outer);parentScope(params,nameScope??outer);parentScope(body,params);
      sourceScopes.set(node,{body,parameters:params,nameScope,execution:fn});
      for(const param of node.params)parameters.set(param,{owner:ent(param,'PARAMETER',fn),execution:fn});
      if(!path.isArrowFunctionExpression())envs.set(JSON.stringify(fn),{owner:fn,node,scope:params,names:method?['this','arguments','super']:['this','arguments']});
    } else if(path.isClass()) {
      const cls=ent(node,'CLASS',outer);sourceOwners.set(node,cls);const cs=ent(node.body,'SCOPE',cls,false);sourceScopes.set(node,{body:cs,execution:initializerOwners.get(node)??execution(path.parentPath)});parentScope(cs,outer);
    } else if(path.isClassProperty()||path.isClassPrivateProperty()) {
      const holder=sourceOwners.get(path.parentPath.parentPath.node),field=ent(node,'FIELD',holder);sourceOwners.set(node,field);
      if(node.value)init(node.value,field,outer,true);
    } else if(path.isStaticBlock())sourceOwners.set(node,init(node,sourceOwners.get(path.parentPath.parentPath.node),outer,true));
    else if(path.isAssignmentPattern()&&parameterRoot(path)){const param=parameters.get(parameterRoot(path));init(node.right,param.owner,scope(path),false,param.execution);}
    else if(path.isWithStatement()&&!types.isBlockStatement(node.body)){const body=ent(node.body,'SCOPE',outer,false);sourceScopes.set(node.body,{body,execution:execution(path.parentPath)});parentScope(body,outer);}
    else if(path.isObjectExpression())sourceOwners.set(node,ent(node,'OBJECT',outer));
    else if(path.isBlockStatement()&&!path.parentPath.isFunction()||path.isCatchClause()||path.isSwitchStatement()||path.isForStatement()||path.isForInStatement()||path.isForOfStatement()) {
      const block=ent(node,'SCOPE',outer,false);sourceScopes.set(node,{body:block,execution:execution(path.parentPath)});
      parentScope(block,outer);
    }
  }});
  function bindingScope(b) {const s=sourceScopes.get(b.scope.path.node);return s?(b.kind==='param'?s.parameters:b.kind==='local'&&s.nameScope?s.nameScope:s.body):scope(b.scope.path);}
  for(const env of envs.values())for(const name of env.names)emit('JS.BINDING',env.node,env.scope,'LANGUAGE_RULE',environmentRules[name].rule,environmentRules[name].ordinal);
  function environment(path,name) {
    let branch=path;
    for(let p=path;p;branch=p,p=p.parentPath) {
      let owner;
      if(functionInterior(p,branch===p?undefined:branch)&&!p.isArrowFunctionExpression())owner=sourceOwners.get(p.node);
      else if(initializerOwners.has(p.node)&&envs.has(JSON.stringify(initializerOwners.get(p.node))))owner=initializerOwners.get(p.node);
      if(owner){const env=envs.get(JSON.stringify(owner));return env.names.includes(name)?env:undefined;}
    }
    const env=envs.get(JSON.stringify(root));return env.names.includes(name)?env:undefined;
  }
  // Independently constructed lexical parents distinguish defaults from bodies.
  const evalScopes=new Set(visited.filter(p=>directEvalCandidate(p,sourceBinding)&&!strictAt(p,unit.syntax_profile.goal==='MODULE')).map(p=>JSON.stringify(scope(p))));
  function dynamic(path,b) {
    let branch=path;
    for(let p=path;p;branch=p,p=p.parentPath)if(p.isWithStatement()&&branch.key==='body') {const n=b?.scope.path.node;if(!n||n.start<p.node.body.start||n.end>p.node.body.end)return true;}
    const declared=b?JSON.stringify(bindingScope(b)):undefined;
    for(let s=scope(path);s;s=scopeParents.get(JSON.stringify(s))) {
      const key=JSON.stringify(s);if(key===declared)return false;if(evalScopes.has(key))return true;
    }
    return false;
  }
  for(const b of bindingSet) {
    const owner=bindingScope(b);
    emit('JS.BINDING',b.identifier,owner,'LANGUAGE_RULE','LEXICAL_BINDING_R3');
    emit('JS.DECLARATION',b.identifier,owner);emit('JS.PATTERN',b.identifier,owner);
  }
  for(const path of visited) if(path.isIdentifier()&&path.parentPath&&targetMode(path)==='DECLARE') {
    const binding=sourceBinding(path,path.node.name);
    if(binding&&binding.identifier!==path.node) {
      emit('JS.DECLARATION',path.node,bindingScope(binding));emit('JS.PATTERN',path.node,bindingScope(binding));
    }
  }
  const captureKeys=new Set();
  function referenceScope(path) {const found=scope(path);for(const s of sourceScopes.values())if(s.body===found&&s.lookup)return s.lookup;return found;}
  for(const p of visited) {
    const n=p.node,jsx=jsxRole(p),owner=scope(p),actualExec=execution(p),exec=parameterExecutions.get(JSON.stringify(actualExec))??actualExec;
    if(jsx||p.isIdentifier()&&(targetMode(p)==='ASSIGN'||targetMode(p)!=='DECLARE'&&p.isReferencedIdentifier())||p.isMemberExpression()||p.isOptionalMemberExpression()||p.isThisExpression()||p.isSuper()) {
      emit('JS.REFERENCE',n,referenceScope(p));
      const b=(p.isIdentifier()||jsx&&p.isJSXIdentifier()&&jsx!=='JSX_INTRINSIC')?sourceBinding(p,n.name):undefined,name=p.isThisExpression()?'this':p.isSuper()?'super':p.isIdentifier({name:'arguments'})&&!b?'arguments':undefined,env=name?environment(p,name):undefined;
      if((b||env)&&exec.at(-1).native_kind==='EXECUTABLE'&&!((p.isIdentifier()||jsx)&&dynamic(p,b))) {
        const target=b?sourceScopes.get(b.scope.path.node)?.execution??root:env.owner;
        const key=JSON.stringify(exec)+'|'+(b?b.identifier.start+'|'+JSON.stringify(bindingScope(b)):JSON.stringify(env.owner)+'|'+name);
        if(JSON.stringify(target)!==JSON.stringify(exec)&&!captureKeys.has(key)) {captureKeys.add(key);emit('JS.CAPTURE',n,exec,'LANGUAGE_RULE','LEXICAL_CAPTURE_R3');}
      }
    }
    if(p.isCallExpression()||p.isOptionalCallExpression()||p.isNewExpression()||p.isTaggedTemplateExpression()||p.isImportExpression())emit('JS.INVOCATION',n,actualExec);
    if(p.isImportDeclaration()||p.isImportExpression()||p.isExportNamedDeclaration()||p.isExportDefaultDeclaration()||p.isExportAllDeclaration()||p.isCallExpression()&&types.isIdentifier(n.callee,{name:'require'})&&!sourceBinding(p,'require')||p.isAssignmentExpression()&&types.isMemberExpression(n.left)&&(
      types.isIdentifier(n.left.object,{name:'module'})&&!sourceBinding(p,'module')||
      types.isIdentifier(n.left.object,{name:'exports'})&&!sourceBinding(p,'exports')||
      types.isMemberExpression(n.left.object)&&types.isIdentifier(n.left.object.object,{name:'module'})&&!n.left.object.computed&&types.isIdentifier(n.left.object.property,{name:'exports'})&&!sourceBinding(p,'module')))emit('JS.MODULE',n,owner);
    // A written removal or update is an independent module-surface obligation, even without an assignment.
    if((p.isUnaryExpression({operator:'delete'})||p.isUpdateExpression())&&types.isMemberExpression(n.argument)&&(
      types.isIdentifier(n.argument.object,{name:'module'})&&!sourceBinding(p,'module')||
      types.isIdentifier(n.argument.object,{name:'exports'})&&!sourceBinding(p,'exports')||
      types.isMemberExpression(n.argument.object)&&types.isIdentifier(n.argument.object.object,{name:'module'})&&!n.argument.object.computed&&types.isIdentifier(n.argument.object.property,{name:'exports'})&&!sourceBinding(p,'module')))emit('JS.MODULE',n,owner);
    if(p.isClass()&&n.superClass)emit('JS.STRUCTURAL',n.superClass,sourceOwners.get(n));
    if(p.isObjectExpression()||p.isClass())for(const member of p.isClass()?n.body.body:n.properties)if(!types.isStaticBlock(member))emit('JS.PROPERTY',member,sourceOwners.get(n));
    if(p.isJSXOpeningElement())for(const attribute of n.attributes)emit('JS.PROPERTY',attribute,owner);
    if(p.isAssignmentExpression()&&types.isMemberExpression(n.left))emit('JS.PROPERTY',n,actualExec);
    if(['StringLiteral','NumericLiteral','BooleanLiteral','NullLiteral','BigIntLiteral','RegExpLiteral','TemplateElement'].includes(n.type))emit('JS.LITERAL',n,owner);
    if(p.isObjectPattern()||p.isArrayPattern()||p.isAssignmentPattern()||p.isRestElement()||(p.isIdentifier()||p.isMemberExpression())&&targetMode(p)==='ASSIGN')emit('JS.PATTERN',n,(p.isIdentifier()||p.isMemberExpression())?referenceScope(p):owner);
    if(p.isArrayExpression()||p.isArrayPattern()) {
      emit('JS.ARRAY_ELEMENT',n,owner,'LANGUAGE_RULE','ARRAY_ELEMENTS_SEQUENCE_R5',1);
      for(const {anchor} of arraySlots(n,text))emit('JS.ARRAY_ELEMENT',anchor,owner);
    }
  }
  for(const comment of ast.comments??[])emit('JS.COMMENT',comment,root);
  if(ast.program.interpreter)emit('JS.COMMENT',ast.program.interpreter,root);
  return out;
}
