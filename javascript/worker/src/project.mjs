import { jsxRole } from './jsx-syntax.mjs';
import traverse from '@babel/traverse';
import * as t from '@babel/types';
import { observe } from './observe.mjs';
import { couplingSummaries } from './coupling.mjs';
import { projectOccurrences } from './occurrences.mjs';
import { targetMode, arraySlots, sourceBinding } from './pattern-syntax.mjs';
import { functionInterior, strictAt, parameterRoot, directEvalCandidate, environmentRules } from './execution-syntax.mjs';

export const req = ['JSR-OWN-001', 'JSR-BND-001', 'JSR-RES-001'];
export const local = handle => { if(!handle)throw new Error('MISSING_LOCAL_HANDLE');return { local_ref: handle }; };
export const host = id => ({ host_ref: id });
export const span = n => ({ local_span: { start_utf16: n.start, end_utf16: n.end } });
export const textValue = text => {
  for(let i=0;i<text.length;i++) {
    const unit=text.charCodeAt(i);
    if(unit>=0xd800&&unit<=0xdbff) {
      const next=text.charCodeAt(++i);
      if(!(next>=0xdc00&&next<=0xdfff))return {representation:'UTF16_CODE_UNITS',code_units:Array.from({length:text.length},(_,j)=>text.charCodeAt(j))};
    } else if(unit>=0xdc00&&unit<=0xdfff)return {representation:'UTF16_CODE_UNITS',code_units:Array.from({length:text.length},(_,j)=>text.charCodeAt(j))};
  }
  return {representation:'SCALAR_TEXT',text};
};
export const keyOf = (n, computed, source) => n ? {
  kind: computed ? 'COMPUTED' : (t.isIdentifier(n)||t.isJSXIdentifier(n)) ? 'IDENTIFIER' : t.isStringLiteral(n) ? 'STRING' : t.isNumericLiteral(n) ? 'NUMBER' : 'PRIVATE',
  span: span(n), exact_source_slice: source.slice(n.start, n.end),
  ...((!computed && (t.isIdentifier(n)||t.isJSXIdentifier(n)) || t.isStringLiteral(n)) ? { static_value: textValue(n.name ?? n.value) } : {})
} : { kind: 'NONE' };

export function project(ast, source, unit, emit) {
  const started=performance.now(), records=[], paths=[], entities=new Map(), scopes=new Map(), bindingHandles=new Map(), referenceHandles=new Map(), patternHandles=new Map();
  let serial=0, partial=false;
  function add(kind,value,hint) { const handle=hint??'r'+serial++; records.push({record_kind:kind,handle,value});return handle; }
  const common=n=>({file_id:host(unit.file_id),context_id:host(unit.context_id),region_id:host(unit.region_id),span:span(n),exact_source_slice:source.slice(n.start,n.end),requirement_refs:req});
  const programNode={start:0,end:source.length};
  function evidence(n,description,rule,input=[]) { return add('EVIDENCE',{kind:rule?'PROFILE_RULE':'SOURCE',description,input_ids:[host(unit.file_id),...input],diagnostic_ids:[],requirement_refs:req,span:span(n),raw_text:source.slice(n.start,n.end),...(rule?{rule_id:rule}:{})}); }
  function issue(n,reason) {
    partial=true; const ev=evidence(n,reason);
    return add('DIAGNOSTIC',{code:'JS-UNSUPPORTED-SURFACE',category:'UNSUPPORTED_CONSTRUCT',severity:'WARNING',stage:'EXTRACTION',location:span(n),parameters:{reason},related_fact_ids:[],disposition:'FILE_PARTIAL',requirement_refs:req,evidence_refs:[local(ev)],context_id:host(unit.context_id),region_id:host(unit.region_id)});
  }
  function entity(n,kind,owner,enclosing,name,hint) {
    return add('ENTITY',{...common(n),kind,...(owner?{owner_id:local(owner)}:{}),...(enclosing?{enclosing_scope_id:local(enclosing)}:{}),origin:'HANDWRITTEN',inclusion_state:'INCLUDED',name_status:name?'EXPLICIT':n.computed&&n.key&&['FIELD','EXECUTABLE'].includes(kind)?'COMPUTED':['CLASS','EXECUTABLE'].includes(kind)?'ANONYMOUS':'NOT_APPLICABLE',...(name?{name}:{})},hint);
  }
  const program=entity(programNode,'PROGRAM',undefined,undefined,undefined,'program');entities.set(ast.program,program);
  const initializers=new Map(), parameterEntities=new Map(), environments=new Map();
  scopes.set(ast.program,{body:program,parameters:program,parent:undefined,execution:program});
  function nearestScope(path) {
    let branch=path;
    for(let p=path;p;branch=p,p=p.parentPath) if(scopes.has(p.node)) {
      const s=scopes.get(p.node);
      if(p.isSwitchStatement()&&branch?.key==='discriminant')continue;
      if(p.isFunction()&&!functionInterior(p,branch===p?undefined:branch))continue;
      if(p.isFunction()) {let direct=path;while(direct&&direct.parentPath!==p)direct=direct.parentPath;return direct?.listKey==='params'?s.parameters:s.body;}
      return s.body;
    }
    return program;
  }
  function execution(path) {let branch=path;for(let p=path;p;branch=p,p=p.parentPath){if(functionInterior(p,branch===p?undefined:branch))return entities.get(p.node);if(initializers.has(p.node))return initializers.get(p.node);}return program;}
  function referenceScope(path) {
    const s=nearestScope(path),row=scopeRows.get(s),exec=records.find(r=>r.handle===row?.execution_owner_id.local_ref)?.value;
    const owner=exec?.kind==='INITIALIZER'?records.find(r=>r.handle===exec.owner_id.local_ref)?.value:undefined;
    // Parameter-default evaluation is its own caller, while lexical lookup still
    // starts in the parameter environment (the initializer declares no names).
    return row?.scope_kind==='INITIALIZER'&&owner?.kind==='PARAMETER'?row.parent_scope_id.local_ref:s;
  }
  const scopeRows=new Map();
  function scopeDetail(handle,kind,parent,exec,path) {
    const value={entity_id:local(handle),scope_kind:kind,binding_ids:[],strictness:strictAt(path,unit.syntax_profile.goal==='MODULE')||!path&&ast.program.directives.some(d=>d.value.value==='use strict')?'STRICT':'NON_STRICT',dynamic_binding_hazard:'NONE',requirement_refs:req,execution_owner_id:local(exec),...(parent?{parent_scope_id:local(parent)}:{})};
    add('SCOPE_DETAIL',value);scopeRows.set(handle,value);
  }
  scopeDetail(program,'PROGRAM',undefined,program);
  let declarationOrdinal=0;
  function declaration(n,kind,base,owner,scope,nameNode,extra={}) {
    const handle=add('DECLARATION',{...common(n),kind,base_entity_id:local(base),enclosing_scope_id:local(scope),source_order_ordinal:declarationOrdinal++,implicit:false,...(owner?{owner_id:local(owner)}:{}),...(nameNode?{name_span:span(nameNode),exact_name_slice:source.slice(nameNode.start,nameNode.end)}:{}),...extra});
    if(nameNode)add('LEXICAL_FACT',{...common(nameNode),target_id:local(base),identifier_role:kind==='BINDING_DECLARATION'?'BINDING':kind.replace('_DETAIL',''),raw_text:source.slice(nameNode.start,nameNode.end)});
    return handle;
  }
  declaration(programNode,'PROGRAM_DETAIL',program,undefined,program);
  function initializer(n,owner,parentScope,path,receiver=false,home) {
    const e=entity(n,'INITIALIZER',owner,parentScope);initializers.set(n,e);
    const s=entity(n,'SCOPE',e,parentScope);scopes.set(n,{body:s,parent:parentScope,execution:e});scopeDetail(s,'INITIALIZER',parentScope,e,path);
    declaration(n,'INITIALIZER_DETAIL',e,owner,parentScope,undefined,{initializer_span:span(n)});declaration(n,'SCOPE_DETAIL',s,e,parentScope);
    if(receiver)environments.set(e,{scope:s,anchor:e,node:n,names:['this','super'],home});
    return e;
  }
  environments.set(program,{scope:program,anchor:program,node:programNode,names:unit.syntax_profile.goal==='COMMONJS'?['this','arguments']:['this']});
  traverse(ast,{enter(path){
    paths.push(path);if(path.isProgram())return;
    const n=path.node,parentScope=initializers.has(n)?scopes.get(n).body:nearestScope(path.parentPath),exec=execution(path.parentPath);
    if(path.isFunction()) {
      const method=path.isObjectMethod()||path.isClassMethod()||path.isClassPrivateMethod();
      const holder=path.isObjectMethod()?entities.get(path.parentPath.node):method?entities.get(path.parentPath.parentPath.node):parentScope;
      const nameNode=n.id??(!n.computed?n.key:undefined),name=nameNode?source.slice(nameNode.start,nameNode.end):undefined;
      const e=entity(n,'EXECUTABLE',holder,parentScope,name);entities.set(n,e);
      let nameScope;
      if(path.isFunctionExpression()&&n.id){nameScope=entity(n.id,'SCOPE',e,parentScope);scopeDetail(nameScope,'FUNCTION_NAME',parentScope,e,path);declaration(n.id,'SCOPE_DETAIL',nameScope,e,parentScope);}
      const parameters=entity(n,'SCOPE',e,nameScope??parentScope),body=entity(n.body,'SCOPE',e,parameters);
      scopes.set(n,{parameters,body,nameScope,parent:parentScope,execution:e});scopeDetail(parameters,'FUNCTION_PARAMETERS',nameScope??parentScope,e,path);scopeDetail(body,'FUNCTION_BODY',parameters,e,path);
      declaration(n,'SCOPE_DETAIL',parameters,e,nameScope??parentScope);declaration(n.body,'SCOPE_DETAIL',body,e,parameters);
      const parameterIds=[];
      for(const p of n.params) {const pe=entity(p,'PARAMETER',e,parameters,t.isIdentifier(p)?p.name:undefined);parameterEntities.set(p,pe);parameterIds.push(local(pe));declaration(p,'PARAMETER_DETAIL',pe,e,parameters,t.isIdentifier(p)?p:undefined);}
      const kind=path.isArrowFunctionExpression()?'ARROW_FUNCTION':method?n.kind==='constructor'?'CONSTRUCTOR':n.kind==='get'?'GETTER':n.kind==='set'?'SETTER':'METHOD':path.isFunctionDeclaration()?'FUNCTION_DECLARATION':'FUNCTION_EXPRESSION';
      add('EXECUTABLE_DETAIL',{entity_id:local(e),owner_id:local(holder),executable_kind:kind,parameter_ids:parameterIds,async_flag:!!n.async,generator:!!n.generator,has_rest_parameter:n.params.some(p=>t.isRestElement(p)),this_binding:path.isArrowFunctionExpression()?'LEXICAL':kind==='CONSTRUCTOR'?'CLASS_CONSTRUCTOR':'ORDINARY_FUNCTION',origin:'HANDWRITTEN',implicit:false,requirement_refs:req,
        signature_span:span({start:n.start,end:n.body.start}),exact_signature_slice:source.slice(n.start,n.body.start),declaration_span:span(n),body_span:span(n.body),exact_source_slice:source.slice(n.start,n.end),
        ...(method&&kind!=='CONSTRUCTOR'?{home_object_id:local(holder),home_object_kind:path.isObjectMethod()?'OBJECT_LITERAL':n.static?'CLASS_CONSTRUCTOR':'CLASS_PROTOTYPE',key:keyOf(n.key,n.computed,source)}:{}),...(path.isClassMethod()||path.isClassPrivateMethod()?{static:!!n.static}:{})});
      declaration(n,'EXECUTABLE_DETAIL',e,holder,parentScope,nameNode);
      if(!path.isArrowFunctionExpression())environments.set(e,{scope:parameters,anchor:e,node:n,names:method?['this','arguments','super']:['this','arguments'],home:method?holder:undefined});
    } else if(path.isClass()) {
      const e=entity(n,'CLASS',parentScope,parentScope,n.id?.name);entities.set(n,e);
      const classExec=initializers.get(n)??exec;
      const cs=entity(n.body,'SCOPE',e,parentScope);scopes.set(n,{body:cs,parent:parentScope,execution:classExec});scopeDetail(cs,'CLASS',parentScope,classExec,path);
      add('TYPE_DETAIL',{entity_id:local(e),declaration_kind:path.isClassDeclaration()?'CLASS_DECLARATION':'CLASS_EXPRESSION',name_status:n.id?'EXPLICIT':'ANONYMOUS',requirement_refs:req});
      declaration(n,'CLASS_DETAIL',e,parentScope,parentScope,n.id);declaration(n.body,'SCOPE_DETAIL',cs,e,parentScope);
    } else if(path.isClassProperty()||path.isClassPrivateProperty()) {
      const holder=entities.get(path.parentPath.parentPath.node),field=entity(n,'FIELD',holder,parentScope,!n.computed?source.slice(n.key.start,n.key.end):undefined);entities.set(n,field);
      const init=n.value?initializer(n.value,field,parentScope,path,true,holder):undefined;
      add('FIELD_DETAIL',{entity_id:local(field),owner_id:local(holder),source_order_ordinal:path.key,static:!!n.static,private:t.isPrivateName(n.key),key:keyOf(n.key,n.computed,source),declaration_span:span(n),exact_source_slice:source.slice(n.start,n.end),origin:'HANDWRITTEN',requirement_refs:req,...(init?{initializer_id:local(init)}:{})});
      declaration(n,'FIELD_DETAIL',field,holder,parentScope,n.key,{...(n.value?{initializer_span:span(n.value)}:{})});
    } else if(path.isStaticBlock()) {
      const holder=entities.get(path.parentPath.parentPath.node);entities.set(n,initializer(n,holder,parentScope,path,true,holder));
    } else if(path.isAssignmentPattern()&&parameterRoot(path)) {
      initializer(n.right,parameterEntities.get(parameterRoot(path)),nearestScope(path),path);
    } else if(path.isWithStatement()&&!t.isBlockStatement(n.body)) {
      const s=entity(n.body,'SCOPE',parentScope,parentScope);scopes.set(n.body,{body:s,parent:parentScope,execution:exec});scopeDetail(s,'BLOCK',parentScope,exec,path);declaration(n.body,'SCOPE_DETAIL',s,parentScope,parentScope);
    } else if(path.isObjectExpression()) {
      const e=entity(n,'OBJECT',parentScope,parentScope);entities.set(n,e);declaration(n,'OBJECT_DETAIL',e,parentScope,parentScope);
    } else if(path.isBlockStatement()&&!path.parentPath.isFunction()||path.isCatchClause()||path.isSwitchStatement()||path.isForStatement()||path.isForInStatement()||path.isForOfStatement()) {
      const e=entity(n,'SCOPE',parentScope,parentScope);scopes.set(n,{body:e,parent:parentScope,execution:exec});scopeDetail(e,path.isCatchClause()?'CATCH':path.isBlockStatement()||path.isSwitchStatement()?'BLOCK':'LOOP',parentScope,exec,path);declaration(n,'SCOPE_DETAIL',e,parentScope,parentScope);
    }
  }});
  const allBindings=new Set();for(const p of paths)for(const b of Object.values(p.scope.bindings))allBindings.add(b);
  function bindingScope(b) {const s=scopes.get(b.scope.path.node);return s?(b.kind==='param'?s.parameters:b.kind==='local'&&s.nameScope?s.nameScope:s.body):nearestScope(b.scope.path);}
  function initialEntity(b) {if(b.path.isFunction()||b.path.isClass())return entities.get(b.path.node);if(b.path.isVariableDeclarator()&&t.isIdentifier(b.path.node.id))return entities.get(b.path.node.init);}
  for(const b of [...allBindings].sort((a,b)=>a.identifier.start-b.identifier.start)) {
    const n=b.identifier,s=bindingScope(b),h=entity(n,'BINDING',s,s,n.name);bindingHandles.set(b,h);scopeRows.get(s)?.binding_ids.push(local(h));
  }
  const bindingRows=new Map();
  for(const b of allBindings) {
    const h=bindingHandles.get(b),s=bindingScope(b),n=b.identifier;
    const pattern=add('PATTERN',{...common(n),kind:'IDENTIFIER',mode:'DECLARE',members:[],binding_id:local(h)});patternHandles.set(n,pattern);
    const decl=declaration(n,'BINDING_DECLARATION',h,s,s,n,{binding_id:local(h),pattern_id:local(pattern)});
    const kind=b.path.isClass()?(b.kind==='local'?'CLASS_NAME':'CLASS'):({param:'PARAMETER',module:'IMPORT',hoisted:'FUNCTION',const:'CONST',let:'LET',var:'VAR',local:'FUNCTION_NAME'})[b.kind]??'HOST';
    const value={entity_id:local(h),scope_id:local(s),identifier:n.name,binding_kind:kind,declaration_ids:[local(decl)],mutability:kind==='IMPORT'?'IMPORT_LIVE':kind==='CONST'?'IMMUTABLE':'MUTABLE',initialization:({PARAMETER:'PARAMETER_ORDERED',IMPORT:'IMPORT_LINKED',FUNCTION:'HOISTED_FUNCTION',VAR:'HOISTED_UNDEFINED',CONST:'LEXICAL_TDZ',LET:'LEXICAL_TDZ'})[kind]??'UNKNOWN',requirement_refs:req,...(initialEntity(b)?{initial_value_entity_id:local(initialEntity(b))}:{})};add('BINDING_DETAIL',value);bindingRows.set(b,value);
  }
  for(const path of paths) if(path.isIdentifier()&&path.parentPath&&targetMode(path)==='DECLARE') {
    const b=sourceBinding(path,path.node.name);
    if(b&&b.identifier!==path.node&&!patternHandles.has(path.node)) {
      const n=path.node,h=bindingHandles.get(b),s=bindingScope(b);
      if(!h)continue;
      const pattern=add('PATTERN',{...common(n),kind:'IDENTIFIER',mode:'DECLARE',members:[],binding_id:local(h)});patternHandles.set(n,pattern);
      const declarationId=declaration(n,'BINDING_DECLARATION',h,s,s,n,{binding_id:local(h),pattern_id:local(pattern)});
      bindingRows.get(b).declaration_ids.push(local(declarationId));
    }
  }
  function required(question,n,reason,hints=[]) {return {work_state:'HOST_REQUIRED',question_kind:question,reason_code:reason,evidence_refs:[local(evidence(n,reason))],local_hints:hints.map(h=>({reference_kind:'LOCAL',stable_id:local(h)}))};}
  function localResolution(target,n,descriptor) {return {work_state:'LOCAL_COMPLETE',result:{requested:true,attempted:true,status:'RESOLVED_LOCAL',target:{reference_kind:'LOCAL',stable_id:local(target),descriptor},candidates:[],diagnostic_ids:[],evidence_refs:[local(evidence(n,'Lexical binding established from source declaration'))],candidate_completeness:'COMPLETE'}};}
  function na(n,reason) {return {work_state:'LOCAL_COMPLETE',result:{requested:false,attempted:false,status:'NOT_APPLICABLE',cause_code:reason,candidates:[],diagnostic_ids:[],evidence_refs:[local(evidence(n,reason))],candidate_completeness:'NOT_APPLICABLE'}};}
  const implicitBindings=new Map();
  for(const env of environments.values())for(const name of env.names) {
    const rule=environmentRules[name].rule;
    const h=add('ENTITY',{kind:'BINDING',file_id:host(unit.file_id),context_id:host(unit.context_id),region_id:host(unit.region_id),owner_id:local(env.scope),enclosing_scope_id:local(env.scope),origin:'LANGUAGE_IMPLICIT',inclusion_state:'INCLUDED',name_status:'NOT_APPLICABLE',implicit_reason_code:rule,implicit_anchor_id:local(env.anchor),requirement_refs:req});
    add('BINDING_DETAIL',{entity_id:local(h),scope_id:local(env.scope),identifier:name,binding_kind:'LANGUAGE_IMPLICIT',declaration_ids:[],mutability:'UNKNOWN',initialization:'HOST_DEFINED',requirement_refs:req});
    scopeRows.get(env.scope).binding_ids.push(local(h));implicitBindings.set(env.anchor+'|'+name,{handle:h,scope:env.scope,env});
  }
  function environment(path,name) {
    let branch=path;
    for(let p=path;p;branch=p,p=p.parentPath) {
      if(functionInterior(p,branch===p?undefined:branch)&&!p.isArrowFunctionExpression())return implicitBindings.get(entities.get(p.node)+'|'+name);
      if(initializers.has(p.node)&&environments.has(initializers.get(p.node)))return implicitBindings.get(initializers.get(p.node)+'|'+name);
    }
    return implicitBindings.get(program+'|'+name);
  }
  function markHazard(s,hazard) {const row=scopeRows.get(s);row.dynamic_binding_hazard=row.dynamic_binding_hazard==='NONE'||row.dynamic_binding_hazard===hazard?hazard:'MULTIPLE';}
  const evalScopes=new Set();
  for(const path of paths) {
    if(path.isWithStatement()){const s=nearestScope(path.get('body'));markHazard(s,'WITH');evidence(path.node,'Object environment may intercept lookup across the with boundary','WITH_ENVIRONMENT_R7',[local(s)]);}
    if(directEvalCandidate(path,sourceBinding)) {
      const s=nearestScope(path);markHazard(s,'DIRECT_EVAL');evalScopes.add(s);
      evidence(path.node,'Potential direct eval: identifier syntax and no source-established binding; intrinsic identity, possible host shadowing, string contents and execution are unknown','DIRECT_EVAL_CANDIDATE_R7',[local(s)]);
    }
  }
  function dynamic(path,b) {
    // A lexical declaration inside the with body is found before the object environment.
    let branch=path;
    for(let p=path;p;branch=p,p=p.parentPath)if(p.isWithStatement()&&branch.key==='body') {
      const decl=b?.scope.path.node;
      if(!decl||decl.start<p.node.body.start||decl.end>p.node.body.end)return true;
    }
    for(let s=nearestScope(path);s;s=scopeRows.get(s)?.parent_scope_id?.local_ref) {
      if(b&&s===bindingScope(b))return false;
      if(evalScopes.has(s)&&scopeRows.get(s).strictness!=='STRICT')return true;
    }
    return false;
  }
  function availability(path,b) {
    if(b.kind==='param') {
      let branch=path;
      for(let p=path;p;branch=p,p=p.parentPath)if(p===b.scope.path)return branch.listKey==='params'?'ORDER_DEPENDENT':'AVAILABLE';
    }
    if(b.scope.path.isCatchClause()) {
      let branch=path;
      for(let p=path;p;branch=p,p=p.parentPath)if(p===b.scope.path&&branch.key==='param')return 'ORDER_DEPENDENT';
    }
    if(['let','const'].includes(b.kind)) {
      // Text before a declaration in a delayed body does not establish call time.
      if(execution(path)!==scopeRows.get(bindingScope(b))?.execution_owner_id.local_ref)return 'UNKNOWN';
      if(path.node.start<b.identifier.start)return 'TEMPORAL_DEAD_ZONE';
      if(b.path.isVariableDeclarator()&&t.isIdentifier(b.path.node.id)&&path.findParent(p=>p===b.path))return 'TEMPORAL_DEAD_ZONE';
      if(b.path.isVariableDeclarator()&&!t.isIdentifier(b.path.node.id)&&path.findParent(p=>p===b.path))return 'ORDER_DEPENDENT';
    }
    return 'AVAILABLE';
  }
  const captures=new Map();
  for(const path of paths) {
    const n=path.node,jsx=jsxRole(path),mode=targetMode(path),isRead=path.isIdentifier()&&(mode==='ASSIGN'||mode!=='DECLARE'&&path.isReferencedIdentifier());
    if(!jsx&&!isRead&&!path.isMemberExpression()&&!path.isOptionalMemberExpression()&&!path.isThisExpression()&&!path.isSuper())continue;
    const s=referenceScope(path),actualExecution=execution(path),executionEntity=records.find(r=>r.handle===actualExecution)?.value;
    const initOwner=executionEntity?.kind==='INITIALIZER'?records.find(r=>r.handle===executionEntity.owner_id.local_ref)?.value:undefined;
    const e=initOwner?.kind==='PARAMETER'?initOwner.owner_id.local_ref:actualExecution,name=n.name??source.slice(n.start,n.end),b=(path.isIdentifier()||jsx&&path.isJSXIdentifier()&&jsx!=='JSX_INTRINSIC')?sourceBinding(path,n.name):undefined;
    const env=path.isThisExpression()?environment(path,'this'):path.isSuper()?environment(path,'super'):path.isIdentifier({name:'arguments'})&&!b?environment(path,'arguments'):undefined;
    const bh=b?bindingHandles.get(b):env?.handle,hazard=(path.isIdentifier()||jsx)&&dynamic(path,b),targetScope=b?bindingScope(b):env?.scope;
    const parent=path.parentPath;
    let access=mode==='ASSIGN'?'WRITE':'READ';
    if(parent?.isAssignmentExpression()&&path.key==='left')access=parent.node.operator==='='?'WRITE':'READ_WRITE';
    else if(parent?.isUpdateExpression()&&path.key==='argument')access='READ_WRITE';
    else if((parent?.isCallExpression()||parent?.isOptionalCallExpression())&&path.key==='callee'||parent?.isTaggedTemplateExpression()&&path.key==='tag')access='CALL';
    else if(parent?.isNewExpression()&&path.key==='callee')access='CONSTRUCT';
    else if(parent?.isUnaryExpression()&&path.key==='argument'&&['typeof','delete'].includes(parent.node.operator))access=parent.node.operator.toUpperCase();
    let resolution=jsx==='JSX_INTRINSIC'?na(n,'JSX_INTRINSIC_TAG_NOT_LEXICAL'):bh&&!hazard?localResolution(bh,n,name):required('LEXICAL_BINDING',n,hazard?'DYNAMIC_ENVIRONMENT_TARGET_UNKNOWN':'NO_ESTABLISHED_LEXICAL_OR_RECEIVER_TARGET');
    if(hazard&&bh)resolution.evidence_refs.push(local(evidence(n,'Known lexical declaration beyond a dynamic environment; not an unconditional target','DYNAMIC_LEXICAL_EVIDENCE_R7',[local(bh)])));
    if(env)resolution.result?.evidence_refs.push(local(evidence(n,'Lexical environment only; receiver value, arguments value and super dispatch are not established',environmentRules[name].rule,[local(env.env.anchor),...(env.env.home?[local(env.env.home)]:[])])));
    if((path.isMemberExpression()||path.isOptionalMemberExpression())&&t.isPrivateName(n.property)) {
      // A class's private environment is active in its body, not its heritage.
      // Search declared private names outwards; this does not establish a brand.
      let branch=path,context;
      for(let p=path.parentPath;p;branch=p,p=p.parentPath)if(p.isClass()&&branch.key!=='superClass') {
        const declarations=p.node.body.body.filter(m=>t.isPrivateName(m.key)&&m.key.id.name===n.property.id.name);
        if(declarations.length){context={cls:p.node,declarations};break;}
      }
      resolution.evidence_refs.push(local(context
        ?evidence(n.property,'Applicable lexical private declaration context; receiver brand, value and dispatch remain unknown','PRIVATE_CLASS_CONTEXT_R7',[local(entities.get(context.cls)),...context.declarations.map(d=>local(entities.get(d)))])
        :evidence(n.property,'Applicable private declaration context is unestablished; runtime receiver remains unknown','PRIVATE_CONTEXT_UNESTABLISHED_R8')));
    }
    const h=add('REFERENCE',{...common(n),owner_id:local(s),enclosing_scope_id:local(s),reference_kind:jsx??(path.isIdentifier()?'IDENTIFIER':path.isThisExpression()?'THIS':path.isSuper()?'SUPER':t.isPrivateName(n.property)?'PRIVATE_MEMBER':'MEMBER'),access,requested_name:name,resolution,availability:hazard?'DYNAMIC_ENVIRONMENT':b?availability(path,b):env?'UNKNOWN':'UNKNOWN',...(path.isMemberExpression()||path.isOptionalMemberExpression()||path.isJSXMemberExpression()?{receiver_span:span(n.object),key:keyOf(n.property,n.computed,source)}:{})});referenceHandles.set(n,h);
    if(bh&&!hazard&&e!==program&&records.find(r=>r.handle===e)?.value.kind==='EXECUTABLE'&&scopeRows.get(targetScope)?.execution_owner_id.local_ref!==e) {
      const k=e+'|'+bh;if(!captures.has(k))captures.set(k,{exec:e,binding:bh,refs:[],scopes:new Set(),node:n,kind:env?environmentRules[name].capture:'LEXICAL_BINDING'});const c=captures.get(k);c.refs.push(local(h));let cursor=s;
      while(cursor&&cursor!==targetScope){c.scopes.add(cursor);cursor=scopeRows.get(cursor)?.parent_scope_id?.local_ref;}
    }
  }
  for(const c of captures.values())add('CAPTURE',{capturing_executable_id:local(c.exec),binding_id:local(c.binding),reference_ids:c.refs,crossed_scope_ids:[...c.scopes].map(local),capture_kind:c.kind,evidence_refs:[local(evidence(c.node,'Lexical reference crosses execution-owner boundary'))],requirement_refs:req});
  // Existing identifier patterns are reused by the structural graph and parameter detail.
  const patternPaths=new Map(paths.map(path=>[path.node,path]));
  function pattern(n,mode) {
    if(t.isParenthesizedExpression(n))return pattern(n.expression,mode);
    if(patternHandles.has(n))return patternHandles.get(n);
    const kind=({Identifier:'IDENTIFIER',ObjectPattern:'OBJECT',ArrayPattern:'ARRAY',AssignmentPattern:'ASSIGNMENT',RestElement:'REST',MemberExpression:'MEMBER_TARGET'})[n.type];
    if(!kind)throw new Error('PATTERN_FORM:'+n.type);
    const value={...common(n),kind,mode,members:[]};
    if(kind==='IDENTIFIER'||kind==='MEMBER_TARGET') {
      if(mode!=='ASSIGN'||!referenceHandles.has(n))throw new Error('PATTERN_TARGET_ROLE');
      value.reference_id=local(referenceHandles.get(n));
    } else value.source_scope_ref=local(nearestScope(patternPaths.get(n)));
    if(kind==='ASSIGNMENT'||kind==='REST')value.target_pattern_id=local(pattern(n.left??n.argument,mode));
    if(kind==='ASSIGNMENT')value.default_span=span(n.right);
    if(kind==='OBJECT')value.members=n.properties.map((p,ordinal)=>t.isRestElement(p)?{kind:'REST',ordinal,pattern_id:local(pattern(p,mode))}:{kind:'PROPERTY',ordinal,key:keyOf(p.key,p.computed,source),pattern_id:local(pattern(p.value,mode))});
    if(kind==='ARRAY')value.members=arraySlots(n,source).map(({element,ordinal})=>element?{kind:t.isRestElement(element)?'REST':'ELEMENT',ordinal,pattern_id:local(pattern(element,mode))}:{kind:'ELISION',ordinal});
    const handle=add('PATTERN',value);patternHandles.set(n,handle);return handle;
  }
  for(const path of paths) {
    const n=path.node,mode=targetMode(path);
    if(mode&&(path.isObjectPattern()||path.isArrayPattern()||path.isAssignmentPattern()||path.isRestElement()||path.isIdentifier()||path.isMemberExpression()))pattern(n,mode);
  }
  for(const r of records)if(r.record_kind==='DECLARATION'&&r.value.kind==='PARAMETER_DETAIL') {
    const pe=records.find(e=>e.handle===r.value.base_entity_id.local_ref).value;
    const n=paths.find(p=>p.listKey==='params'&&p.node.start===pe.span.local_span.start_utf16&&p.node.end===pe.span.local_span.end_utf16)?.node;
    if(!n)throw new Error('PARAMETER_SOURCE_PATTERN');
    r.value.pattern_id=local(pattern(n,'DECLARE'));
    if(t.isAssignmentPattern(n))r.value.parameter_default_span=span(n.right);
  }
  const sites=projectOccurrences({paths,source,unit,records,entities,bindingHandles,bindingRows,referenceHandles,program,nearestScope,execution,initialEntity,dynamic,add,common,evidence,issue,required,na});
  for(const c of ast.comments??[])add('COMMENT_FACT',{...common(c),raw_text:source.slice(c.start,c.end),comment_kind:c.type==='CommentLine'?'LINE':source.startsWith('/**',c.start)?'DOCUMENTATION':'BLOCK',containment_owner_id:local(program),adjacency_target_ids:[],association_status:'FILE_OWNED'});
  if(ast.program.interpreter){const c=ast.program.interpreter;add('COMMENT_FACT',{...common(c),raw_text:source.slice(c.start,c.end),comment_kind:'SHEBANG',containment_owner_id:local(program),adjacency_target_ids:[],association_status:'FILE_OWNED'});}
  // Keep the actual parse membership even for summaries without an invocation (e.g. DI providers).
  for(const summary of couplingSummaries(paths,source,unit))evidence(summary.node,JSON.stringify(summary.data),summary.rule,[host(unit.parse_unit_id),...(sites.has(summary.node)?[local(sites.get(summary.node))]:[])]);
  const projectionMs=Math.round(performance.now()-started),observationStart=performance.now();
  const observations=observe(ast,source,unit); // No records, handles or mapper owner state enter this walk.
  const observerMs=Math.round(performance.now()-observationStart);
  records.filter(r=>r.record_kind==='DECLARATION').sort((a,b)=>a.value.span.local_span.start_utf16-b.value.span.local_span.start_utf16||a.value.span.local_span.end_utf16-b.value.span.local_span.end_utf16||a.value.kind.localeCompare(b.value.kind)).forEach((r,i)=>r.value.source_order_ordinal=i);
  for(const r of records)emit(r.record_kind==='EVIDENCE'?'EVIDENCE_BATCH':r.record_kind==='DIAGNOSTIC'?'DIAGNOSTIC_BATCH':'FACT_BATCH',r);
  for(const observation of observations)emit('CANDIDATE_BATCH',observation);
  return {projection_ms:projectionMs,observer_ms:observerMs,partial};
}
