/** Grammar/coordinate helpers only: no mapper records, handles or expected facts. */
export function sourceBinding(path,name) {
  // Let Babel apply its parameter/body and local-name rules first. Only replace
  // a farther/missing result with the catch binding skipped in its own pattern.
  const native=path.scope.getBinding(name);
  let branch=path;
  for(let p=path;p;branch=p,p=p.parentPath)if(p.isCatchClause()&&branch.key==='param') {
    for(let scope=path.scope;scope&&scope!==p.scope;scope=scope.parent) {
      if(scope===native?.scope)return native;
      // Native implicit arguments stop lookup even without an authored binding.
      if(name==='arguments'&&scope.path.isFunction()&&!scope.path.isArrowFunctionExpression()&&!scope.getOwnBinding(name))return native;
    }
    return p.scope.getOwnBinding(name)??native;
  }
  return native;
}

export function targetMode(path) {
  let p=path;
  for(;;) {
    const q=p.parentPath;
    if(!q)return undefined;
    if(q.isAssignmentPattern()&&p.key==='left'||q.isRestElement()&&p.key==='argument'||q.isArrayPattern()||q.isParenthesizedExpression()) {p=q;continue;}
    if(q.isObjectProperty()&&p.key==='value'&&q.parentPath.isObjectPattern()){p=q.parentPath;continue;}
    if(q.isObjectPattern()&&p.isRestElement()){p=q;continue;}
    if(q.isVariableDeclarator()&&p.key==='id'||q.isFunction()&&(p.listKey==='params'||p.key==='id')||q.isClass()&&p.key==='id'||q.isCatchClause()&&p.key==='param')return 'DECLARE';
    if(q.isAssignmentExpression()&&p.key==='left'||(q.isForInStatement()||q.isForOfStatement())&&p.key==='left')return 'ASSIGN';
    return undefined;
  }
}

/** A hole owns the comma that terminates its empty slot, never a trailing comma.
 * AST element boundaries skip strings/nested expressions; only trivia is scanned
 * between those accepted boundaries. Commas inside comments are never delimiters.
 */
export function arraySlots(node,source) {
  function trivia(at) {
    for(;;) {
      if(/\s/u.test(source[at]??'')&&at<node.end){at++;continue;}
      if(source.startsWith('//',at)){at+=2;while(at<node.end&&!/[\r\n\u2028\u2029]/u.test(source[at]))at++;continue;}
      if(source.startsWith('/*',at)){const end=source.indexOf('*/',at+2);if(end<0)throw new Error('ARRAY_COMMENT_BOUNDARY');at=end+2;continue;}
      return at;
    }
  }
  let cursor=node.start+1;
  return node.elements.map((element,ordinal)=>{
    cursor=trivia(cursor);
    if(!element) {
      if(source[cursor]!==',')throw new Error('ARRAY_ELISION_DELIMITER');
      const anchor={start:cursor,end:cursor+1};cursor++;return {element,ordinal,anchor};
    }
    const anchor=element;cursor=trivia(element.end);
    if(source[cursor]===',')cursor++;
    else if(ordinal+1<node.elements.length)throw new Error('ARRAY_ELEMENT_SEPARATOR');
    return {element,ordinal,anchor};
  });
}
