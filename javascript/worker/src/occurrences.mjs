import * as t from '@babel/types';
import { arraySlots, sourceBinding } from './pattern-syntax.mjs';
import { req,local,span,textValue,keyOf } from './project.mjs';
import { staticKey, objectUseUncertain, commonjsReceiverEscapes } from './module-syntax.mjs';

export function projectOccurrences(c) {
  const {paths,source,records,entities,bindingHandles,bindingRows,referenceHandles,nearestScope,execution,initialEntity,dynamic,add,common,evidence,issue,required,na}=c;
  const sites=new Map(),writeGroups=new Map();
  const cjsAliasReassigned=paths.some(p=>p.isAssignmentExpression()&&t.isIdentifier(p.node.left)&&['exports','module'].includes(p.node.left.name)&&!sourceBinding(p,p.node.left.name));
  const cjsEscaped=commonjsReceiverEscapes(paths);
  const commonjsExport=p=>c.unit.syntax_profile.goal==='COMMONJS'&&!cjsAliasReassigned&&!cjsEscaped&&!dynamic(p,undefined);
  for(const [binding,handle] of bindingHandles)if(objectUseUncertain(binding,commonjsExport))evidence(binding.identifier,'Receiver binding is reassigned, written through, or used outside the finite nonescaping member profile; object values remain qualified','MODULE_OBJECT_USE_UNCERTAIN_R11',[local(handle)]);
  let cjsReplacementSeen=false;
  for(const path of paths) {
    const n=path.node,s=nearestScope(path),e=execution(path);
    const deletion=path.isUnaryExpression({operator:'delete'}),update=path.isUpdateExpression(),cjsMember=deletion||update?n.argument:n.left;
    const cjsReceiver=(path.isAssignmentExpression()||deletion||update)&&t.isMemberExpression(cjsMember)?cjsMember.object:undefined;
    const cjsWrite=(path.isAssignmentExpression()||deletion||update)&&t.isMemberExpression(cjsMember)&&(
      t.isIdentifier(cjsReceiver,{name:'module'})&&!sourceBinding(path,'module')||
      t.isIdentifier(cjsReceiver,{name:'exports'})&&!sourceBinding(path,'exports')||
      t.isMemberExpression(cjsReceiver)&&t.isIdentifier(cjsReceiver.object,{name:'module'})&&!cjsReceiver.computed&&t.isIdentifier(cjsReceiver.property,{name:'exports'})&&!sourceBinding(path,'module'));
    if(path.isCallExpression()||path.isOptionalCallExpression()||path.isNewExpression()||path.isTaggedTemplateExpression()||path.isImportExpression()) {
      const callee=n.callee??n.tag??n.source,args=n.arguments??(n.quasi?[n.quasi]:[n.source,...(n.options?[n.options]:[])]),b=!path.isImportExpression()&&t.isIdentifier(callee)?sourceBinding(path,callee.name):undefined;
      const h=add('INVOCATION_SITE',{...common(n),caller_id:local(e),kind:path.isNewExpression()?'NEW':path.isTaggedTemplateExpression()?'TAGGED_TEMPLATE':path.isImportExpression()?'DYNAMIC_IMPORT':'CALL',lexical_descriptor:source.slice(callee.start,callee.end),enclosing_scope_id:local(s),callee_span:span(callee),exact_callee_slice:source.slice(callee.start,callee.end),argument_form:n.quasi?'TAGGED_TEMPLATE':'ARGUMENT_LIST',...(n.quasi?{}:{argument_count:args.length}),arguments:args.map((a,ordinal)=>({kind:t.isSpreadElement(a)?'SPREAD':n.quasi?'TEMPLATE':'EXPRESSION',ordinal,span:span(a),exact_source_slice:source.slice(a.start,a.end)})),optional_chain:!!n.optional,
        declared_target:path.isImportExpression()?na(n,'DYNAMIC_IMPORT_IS_NOT_AN_EXPORTED_CALLABLE'):required('CALLABLE_DECLARATION',n,dynamic(path,b)?'DYNAMIC_ENVIRONMENT_TARGET_UNKNOWN':'CALLABLE_DECLARATION_REQUIRES_SOURCE_OR_IMPORT_ORIGIN',dynamic(path,b)?[]:b?[bindingHandles.get(b)]:[]),runtime_dispatch:{status:'UNKNOWN',candidate_completeness:'UNENUMERATED',candidates:[],diagnostic_ids:[],evidence_refs:[local(evidence(n,'Static declaration origin does not enumerate runtime dispatch'))],cause_code:'RUNTIME_DISPATCH_NOT_ENUMERATED'},...(!path.isImportExpression()&&referenceHandles.has(callee)?{callee_binding_reference_id:local(referenceHandles.get(callee))}:{})});sites.set(n,h);
      // Parentheses are syntax wrappers, not value-flow steps. Preserve an exact
      // AST-to-declaration witness; old saved records without it are not upgraded.
      let direct=callee;while(t.isParenthesizedExpression(direct))direct=direct.expression;
      if((path.isCallExpression()||path.isOptionalCallExpression())&&(t.isFunctionExpression(direct)||t.isArrowFunctionExpression(direct))&&entities.has(direct)&&!dynamic(path,b)) {
        const witness=evidence(direct,'Direct function-expression callee after parentheses only; no alias or receiver inference','DIRECT_FUNCTION_CALLEE_SYNTAX_V1',[local(h),local(entities.get(direct))]);
        records.find(r=>r.handle===h).value.declared_target.evidence_refs.push(local(witness));
      }
    }
    if(path.isClass()&&n.superClass) {
      const b=t.isIdentifier(n.superClass)?sourceBinding(path,n.superClass.name):undefined;
      const hazard=dynamic(path.get('superClass'),b),resolution=required('STRUCTURAL_TARGET',n.superClass,hazard?'DYNAMIC_ENVIRONMENT_TARGET_UNKNOWN':'LEXICAL_BASE_DOES_NOT_ESTABLISH_SUPERCLASS',b?[bindingHandles.get(b)]:[]);
      if(hazard)resolution.evidence_refs.push(local(evidence(n.superClass,'Dynamic lookup may intercept heritage; the outer declaration is candidate evidence only','DYNAMIC_HERITAGE_R8',b?[local(bindingHandles.get(b))]:[])));
      const h=add('STRUCTURAL_RELATION',{...common(n.superClass),kind:'EXTENDS',source_entity_id:local(entities.get(n)),resolution,evidence_refs:[local(evidence(n.superClass,'Written class heritage expression'))]});
      records.find(r=>r.record_kind==='TYPE_DETAIL'&&r.value.entity_id.local_ref===entities.get(n)).value.heritage_relation_id=local(h);
    }
    if(path.isImportDeclaration()||path.isImportExpression()||path.isExportNamedDeclaration()||path.isExportDefaultDeclaration()||path.isExportAllDeclaration()||path.isCallExpression()&&t.isIdentifier(n.callee,{name:'require'})&&!sourceBinding(path,'require')||cjsWrite) {
      const isImport=path.isImportDeclaration(),isDynamic=path.isImportExpression(),cjs=cjsWrite,load=path.isCallExpression(),specifier=n.source??(load?n.arguments[0]:undefined),bindings=[];
      const loaderHazard=load&&dynamic(path.get('callee'),undefined);
      const loader=load?required('LOADER_BINDING',n,loaderHazard?'DYNAMIC_ENVIRONMENT_TARGET_UNKNOWN':'COMMONJS_UNSHADOWED_REQUIRE'):na(n,'STATIC_LANGUAGE_FORM');
      const module=specifier?required('MODULE_FILE',n,loaderHazard?'DYNAMIC_ENVIRONMENT_TARGET_UNKNOWN':isDynamic&&n.options?'UNSUPPORTED_DYNAMIC_IMPORT_OPTIONS':!t.isStringLiteral(specifier)?'DYNAMIC_SPECIFIER_NOT_ENUMERATED':'HOST_RELATIVE_INVENTORY_LOOKUP'):na(n,'NO_MODULE_SPECIFIER');
      if(isDynamic&&n.options)module.evidence_refs.push(local(evidence(n.options,'Dynamic import options retained as unexecuted source; outside the qualified finite lookup profile','DYNAMIC_IMPORT_OPTIONS_R11')));
      if(loaderHazard){const ev=local(evidence(n,'Dynamic lookup may intercept require; literal inventory matches are candidates, not established dependencies','DYNAMIC_LOADER_R8'));loader.evidence_refs.push(ev);module.evidence_refs.push(ev);}
      if(isImport)for(const [ordinal,sp] of n.specifiers.entries()){const b=sourceBinding(path,sp.local.name);bindings.push({kind:t.isImportDefaultSpecifier(sp)?'DEFAULT':t.isImportNamespaceSpecifier(sp)?'NAMESPACE':'NAMED',ordinal,imported_name:sp.imported?.name??sp.imported?.value??(t.isImportDefaultSpecifier(sp)?'default':'*'),local_binding_id:local(bindingHandles.get(b)),span:span(sp)});}
      if(path.isExportNamedDeclaration()) {
        if(n.declaration)for(const identifier of Object.values(t.getBindingIdentifiers(n.declaration))){const b=sourceBinding(path,identifier.name);if(b)bindings.push({kind:'NAMED',ordinal:bindings.length,exported_name:identifier.name,local_binding_id:local(bindingHandles.get(b)),span:span(identifier)});}
        for(const sp of n.specifiers??[]){const b=!n.source&&sourceBinding(path,sp.local?.name);bindings.push({kind:t.isExportNamespaceSpecifier(sp)?'NAMESPACE':'NAMED',ordinal:bindings.length,exported_name:sp.exported.name??sp.exported.value,...(n.source?{imported_name:sp.local?.name??sp.local?.value??'*'}:b?{local_binding_id:local(bindingHandles.get(b))}:{}),span:span(sp)});}
      }
      if(path.isExportDefaultDeclaration()) {
        const identifier=n.declaration.id??(t.isIdentifier(n.declaration)?n.declaration:undefined),b=identifier&&sourceBinding(path,identifier.name),origin=entities.get(n.declaration);
        const expression=t.isIdentifier(n.declaration),captured=expression&&b?(initialEntity(b)??bindingHandles.get(b)):origin;
        bindings.push({kind:'DEFAULT',ordinal:0,exported_name:'default',...(expression&&captured?{target:required('MODULE_EXPORT',n.declaration,b.constant?'DEFAULT_EXPRESSION_VALUE_ORIGIN':'DEFAULT_EXPRESSION_VALUE_PARTIAL',[captured])}:b?{local_binding_id:local(bindingHandles.get(b))}:origin?{target:required('MODULE_EXPORT',n.declaration,'DEFAULT_SOURCE_ORIGIN',[origin])}:{}),span:span(n.declaration)});
      }
      if(cjs) {
        const replacement=t.isIdentifier(cjsReceiver,{name:'module'})&&!cjsMember.computed&&t.isIdentifier(cjsMember.property,{name:'exports'});
        const named=!t.isIdentifier(cjsReceiver,{name:'module'})?staticKey(cjsMember.property,cjsMember.computed):undefined;
        const b=t.isIdentifier(n.right)?sourceBinding(path,n.right.name):undefined,origin=b?bindingHandles.get(b):entities.get(n.right);
        const top=path.parentPath.isExpressionStatement()&&path.parentPath.parentPath.isProgram();
        const detachedExports=cjsReplacementSeen&&t.isIdentifier(cjsReceiver,{name:'exports'});
        const receiverSafe=!dynamic(path,undefined)&&!cjsAliasReassigned&&!cjsEscaped;
        const known=top&&n.operator==='='&&receiverSafe&&!detachedExports&&(replacement||named)&&origin;
        const knownDelete=deletion&&top&&named&&receiverSafe&&!detachedExports;
        if(known&&replacement&&b&&commonjsExport(path)&&!objectUseUncertain(b,commonjsExport)&&b.path.isVariableDeclarator()&&
            t.isObjectExpression(b.path.node.init)&&b.path.parentPath.isVariableDeclaration()&&
            b.path.parentPath.parentPath.isProgram()&&b.path.node.init.end<=n.start) {
          evidence(n,'Earlier top-level object initializer of an unreassigned, nonescaping binding supplies this authored CommonJS object surface; binding origin and runtime dispatch remain separate','COMMONJS_OBJECT_BINDING_VALUE_R14',[local(bindingHandles.get(b)),local(initialEntity(b))]);
        }
        bindings.push({kind:'CJS_PROPERTY',ordinal:0,exported_name:replacement?'default':named??'*',target:required('MODULE_EXPORT',n,detachedExports&&receiverSafe&&named?'CJS_DETACHED_EXPORTS':knownDelete?'CJS_DELETE_NAMED':known?(replacement?'CJS_REPLACE_SOURCE_ORIGIN':'CJS_PROPERTY_SOURCE_ORIGIN'):receiverSafe&&named?'CJS_NAMED_MUTATION_UNCERTAIN':'CJS_MUTATION_UNCERTAIN',origin&&!detachedExports?[origin]:[]),span:span(cjsMember)});
        if(replacement)cjsReplacementSeen=true;
      }
      if(load&&path.parentPath.isVariableDeclarator()&&path.parentPath.node.init===n) {
        const pattern=path.parentPath.node.id;
        if(t.isIdentifier(pattern)){const b=sourceBinding(path,pattern.name);if(b)bindings.push({kind:'DEFAULT',ordinal:0,imported_name:'default',local_binding_id:local(bindingHandles.get(b)),span:span(pattern)});}
        if(t.isObjectPattern(pattern))for(const p of pattern.properties)if(t.isObjectProperty(p)&&!p.computed&&t.isIdentifier(p.value)){const b=sourceBinding(path,p.value.name);if(b)bindings.push({kind:'NAMED',ordinal:bindings.length,imported_name:p.key.name??p.key.value,local_binding_id:local(bindingHandles.get(b)),span:span(p)});}
      }
      const h=add('MODULE_OCCURRENCE',{...common(n),owner_id:local(s),enclosing_scope_id:local(s),kind:isImport?'IMPORT_STATIC':isDynamic?'IMPORT_DYNAMIC':load?'REQUIRE_CALL':cjs?'COMMONJS_EXPORT_WRITE':path.isExportAllDeclaration()?'EXPORT_STAR':specifier?'EXPORT_FROM':'EXPORT_LOCAL',specifier_kind:specifier?t.isStringLiteral(specifier)?'LITERAL':'EXPRESSION':'NONE',bindings,loader_resolution:loader,module_resolution:module,enumeration_completeness:specifier?'UNENUMERATED':'NOT_APPLICABLE',evaluation:'NOT_EXECUTED',...(specifier?{specifier_span:span(specifier),specifier_raw:source.slice(specifier.start,specifier.end),...(t.isStringLiteral(specifier)?{specifier_value:textValue(specifier.value)}:{})}:{}),...(load||isDynamic?{base_invocation_site_id:local(sites.get(n))}:{})});
      if(isImport)for(const sp of n.specifiers)bindingRows.get(sourceBinding(path,sp.local.name)).module_occurrence_id=local(h);
    }
    if(path.isObjectExpression()||path.isClass()) {
      const holder=entities.get(n),members=path.isObjectExpression()?n.properties:n.body.body,sequence=add('ORDERED_SEQUENCE',{...common(path.isClass()?n.body:n),kind:path.isClass()?'CLASS_MEMBERS':'OBJECT_MEMBERS',member_ids:[]}),row=records.at(-1).value;
      for(const [ordinal,p] of members.entries()) {
        if(t.isStaticBlock(p)){row.member_ids.push(local(entities.get(p)));continue;}
        const h=add('PROPERTY_OCCURRENCE',{...common(p),owner_id:local(holder),enclosing_scope_id:local(s),sequence_id:local(sequence),ordinal,kind:t.isSpreadElement(p)?'SPREAD':t.isObjectMethod(p)||t.isClassMethod(p)||t.isClassPrivateMethod(p)?p.kind==='get'?'GETTER':p.kind==='set'?'SETTER':'METHOD':p.shorthand?'SHORTHAND_PROPERTY':'DATA_PROPERTY',key:keyOf(p.key,p.computed,source),...(p.value?{value_span:span(p.value)}:{}),...(entities.has(p)?{value_entity_id:local(entities.get(p))}:p.value&&entities.has(p.value)?{value_entity_id:local(entities.get(p.value))}:{})});row.member_ids.push(local(h));
      }
    }
    if(path.isAssignmentExpression()&&t.isMemberExpression(n.left)) {
      if(!writeGroups.has(e))writeGroups.set(e,[]);writeGroups.get(e).push({path,n,s});
    }
    if(t.isStringLiteral(n)||t.isNumericLiteral(n)||t.isBooleanLiteral(n)||t.isNullLiteral(n)||t.isBigIntLiteral(n)||t.isRegExpLiteral(n)||t.isTemplateElement(n)) {
      const kind=({StringLiteral:'STRING',NumericLiteral:'NUMBER',BooleanLiteral:'BOOLEAN',NullLiteral:'NULL',BigIntLiteral:'BIGINT',RegExpLiteral:'REGEXP',TemplateElement:'TEMPLATE_CHUNK'})[n.type];add('LITERAL',{...common(n),source_scope_ref:local(s),kind,value_representation:'SOURCE_SYNTAX',...(t.isStringLiteral(n)?{string_value:textValue(n.value)}:{})});
    }
    if(path.isArrayExpression()||path.isArrayPattern()) {
      const sequence=add('ORDERED_SEQUENCE',{...common(n),source_scope_ref:local(s),kind:'ARRAY_ELEMENTS',member_ids:[]}),row=records.at(-1).value;
      for(const {element,ordinal,anchor} of arraySlots(n,source)) {
        const h=add('ARRAY_ELEMENT',{...common(anchor),sequence_id:local(sequence),ordinal,kind:!element?'ELISION':t.isSpreadElement(element)||t.isRestElement(element)?'SPREAD':'EXPRESSION',...(element&&entities.has(element)?{value_entity_id:local(entities.get(element))}:{})});
        row.member_ids.push(local(h));
      }
    }
    if(path.isJSXOpeningElement()) {
      const sequence=add('ORDERED_SEQUENCE',{...common(n),kind:'OBJECT_MEMBERS',member_ids:[]}),row=records.at(-1).value;
      for(const [ordinal,a] of n.attributes.entries()) {
        const spread=t.isJSXSpreadAttribute(a),value=spread?a.argument:a.value;
        const h=add('PROPERTY_OCCURRENCE',{...common(a),owner_id:local(s),enclosing_scope_id:local(s),sequence_id:local(sequence),ordinal,kind:spread?'SPREAD':'DATA_PROPERTY',key:spread?{kind:'NONE'}:{kind:'IDENTIFIER',span:span(a.name),exact_source_slice:source.slice(a.name.start,a.name.end),static_value:textValue(source.slice(a.name.start,a.name.end))},...(value?{value_span:span(value)}:{})});
        row.member_ids.push(local(h));evidence(a,'Authored JSX attribute/spread; no runtime property assignment or render invocation is asserted','JSX_ATTRIBUTE_R12',[local(h)]);
      }
    }
  }
  for(const [exec,writes] of writeGroups) {
    writes.sort((a,b)=>a.n.start-b.n.start);
    const sequence=add('ORDERED_SEQUENCE',{...common({start:writes[0].n.start,end:Math.max(...writes.map(w=>w.n.end))}),kind:'MEMBER_WRITES',member_ids:[]}),row=records.at(-1).value;
    for(const [{n,s},ordinal] of writes.map((w,i)=>[w,i])) {
      const h=add('PROPERTY_OCCURRENCE',{...common(n),owner_id:local(exec),enclosing_scope_id:local(s),sequence_id:local(sequence),ordinal,kind:t.isMemberExpression(n.left.object)&&!n.left.object.computed&&t.isIdentifier(n.left.object.property,{name:'prototype'})?'PROTOTYPE_WRITE':'MEMBER_WRITE',key:keyOf(n.left.property,n.left.computed,source),value_span:span(n.right),receiver_span:span(n.left.object),receiver_resolution:required('LEXICAL_BINDING',n.left.object,'WRITTEN_RECEIVER_DOES_NOT_ESTABLISH_RUNTIME_OBJECT'),...(entities.has(n.right)?{value_entity_id:local(entities.get(n.right))}:{})});row.member_ids.push(local(h));
      evidence(n,'Member assignment operator '+n.operator+'; lexical source order only, no runtime order or receiver equality','MEMBER_WRITE_OPERATOR_R7',[local(h)]);
    }
  }
  return sites;
}

