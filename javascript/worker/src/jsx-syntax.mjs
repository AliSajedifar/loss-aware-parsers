// Authored tag names only. Attribute names and JSX text are never lexical reads.
export function jsxRole(path) {
  const parent=path.parentPath;
  if((parent?.isJSXOpeningElement()||parent?.isJSXClosingElement())&&path.key==='name') {
    return path.isJSXIdentifier()&&/^[a-z]|-/.test(path.node.name)?'JSX_INTRINSIC':'JSX_COMPONENT';
  }
  if(parent?.isJSXMemberExpression()&&path.key==='object')return path.isJSXIdentifier()?'IDENTIFIER':'MEMBER';
  return undefined;
}
