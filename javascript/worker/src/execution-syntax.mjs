/** Small source-context rules; Babel remains the lexical declaration binder. */
export function functionInterior(path, branch) {
  return path.isFunction() && (!branch || branch.key === 'body' || branch.listKey === 'params');
}

export function strictAt(path, module) {
  if (module) return true;
  for (let p=path;p;p=p.parentPath) {
    if (p.isClass()) return true;
    const directives=p.isProgram()?p.node.directives:p.isFunction()?p.node.body.directives:undefined;
    if (directives?.some(d=>d.value.value==='use strict')) return true;
  }
  return false;
}

// The expression is a possible direct eval only when syntax and local binding
// evidence permit it. Intrinsic identity and actual execution remain unknown.
export function directEvalCandidate(path, binding) {
  if(!path.isCallExpression()||path.node.optional)return false;
  let callee=path.node.callee;while(callee.type==='ParenthesizedExpression')callee=callee.expression;
  if(callee.type!=='Identifier'||callee.name!=='eval')return false;
  const b=binding(path,'eval');
  const value=b?.path.isVariableDeclarator()?b.path.node.init:b?.path.node;
  // An unchanged authored function is a different intrinsic identity. A parameter
  // or other unknown value named eval does not establish that exclusion.
  return !(b?.constant&&value&&['FunctionDeclaration','FunctionExpression','ArrowFunctionExpression'].includes(value.type));
}

export function parameterRoot(path) {
  let branch=path;
  for(let p=path.parentPath;p;branch=p,p=p.parentPath) {
    if(p.isFunction()) return branch.listKey==='params'?branch.node:undefined;
  }
}

export const environmentRules = {
  this: {rule:'THIS_ENVIRONMENT_R7',ordinal:10,capture:'LEXICAL_THIS'},
  arguments: {rule:'ARGUMENTS_ENVIRONMENT_R7',ordinal:11,capture:'LEXICAL_ARGUMENTS'},
  super: {rule:'SUPER_HOME_ENVIRONMENT_R7',ordinal:12,capture:'LEXICAL_SUPER'}
};
