import * as t from '@babel/types';
import { sourceBinding } from './pattern-syntax.mjs';

// These helpers inspect syntax/binding provenance only. No subject expression is evaluated.
export function staticKey(node, computed) {
  return !computed && t.isIdentifier(node) ? node.name : t.isStringLiteral(node) ? node.value : undefined;
}
export function objectUseUncertain(binding, commonjsExport = () => false) {
  if (!binding.constant) return true;
  return binding.referencePaths.some(ref => {
    let use = ref, parent = use.parentPath;
    if (parent.isJSXMemberExpression() && use.key === 'object') return false;
    if (parent.isExportDefaultDeclaration() || parent.isExportSpecifier()) return false;
    if (parent.isAssignmentExpression({ operator: '=' }) && use.key === 'right' &&
        parent.parentPath.isExpressionStatement() && parent.parentPath.parentPath.isProgram() &&
        t.isMemberExpression(parent.node.left) && !parent.node.left.computed &&
        t.isIdentifier(parent.node.left.object, { name: 'module' }) &&
        t.isIdentifier(parent.node.left.property, { name: 'exports' }) && !sourceBinding(parent, 'module') && commonjsExport(parent)) return false;
    if (parent.isMemberExpression() && use.key === 'object') {
      while (parent?.isMemberExpression() && use.key === 'object') { use = parent; parent = use.parentPath; }
      return parent?.isAssignmentExpression() && use.key === 'left' || parent?.isUpdateExpression() || parent?.isUnaryExpression({ operator: 'delete' });
    }
    // A standalone read does not escape an object; passing/returning/storing it does.
    return !parent.isExpressionStatement();
  });
}
export function commonjsReceiverEscapes(paths) {
  return paths.some(path => {
    const n = path.node;
    if (!path.isIdentifier() || !['module', 'exports'].includes(n.name) || sourceBinding(path, n.name) || !path.isReferencedIdentifier()) return false;
    let use = path, parent = use.parentPath;
    if (!parent.isMemberExpression() || use.key !== 'object') return true;
    if (n.name === 'module') {
      if (staticKey(parent.node.property, parent.node.computed) !== 'exports') return true;
      use = parent; parent = use.parentPath;
      if (parent.isAssignmentExpression() && use.key === 'left' || parent.isUnaryExpression({ operator: 'delete' }) || parent.isUpdateExpression()) return false;
      if (!parent.isMemberExpression() || use.key !== 'object') return true;
    }
    // Ordinary direct reads/writes are handled by the ordered CommonJS operation stream.
    use = parent; parent = use.parentPath;
    return parent.isCallExpression() && use.key !== 'callee' || parent.isVariableDeclarator() || parent.isReturnStatement();
  });
}
